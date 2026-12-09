#!/usr/bin/env python3
"""Build the pinned decode-only AVIF AAR outside the checkout. No owner inputs.

Requires the runbook's JDK21, NDK27.3, CMake3.31.6, Meson1.9.1, Ninja1.13.0,
and NASM2.16.03. Native source archives and the compile-only annotation JAR are
SHA256 checked before use. Cached outputs are checked on every invocation.
"""
import argparse
import fcntl
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import urllib.request
import zipfile

REPO = Path(__file__).resolve().parent.parent
SPEC = REPO / 'native/image'
DEFAULT_STAGE = str(Path(os.environ.get('XDG_CACHE_HOME', Path.home() / '.cache')) / 'chud/build')


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--stage', type=Path, default=Path(os.environ.get('CHUD_BUILD_ROOT', DEFAULT_STAGE)))
    parser.add_argument('--abi', action='append', help='Candidate build only; default builds every supported ABI.')
    args = parser.parse_args()
    stage = args.stage.resolve()
    root = stage / 'native-image'
    root.mkdir(parents=True, exist_ok=True)
    with (root / 'build.lock').open('w') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        build(stage, root, args.abi)


def build(stage, root, selected):
    spec = json.loads((SPEC / 'sources.json').read_text())
    abis = selected or spec['abis']
    if not abis or len(set(abis)) != len(abis) or any(a not in spec['abis'] for a in abis):
        raise SystemExit('Unsupported or repeated ABI')
    tools = Path(os.environ.get('CHUD_NATIVE_TOOLS', stage / 'native-image-tools')) / 'bin'
    ndk = Path(os.environ.get('CHUD_NDK', Path(os.environ.get('ANDROID_HOME', stage / 'sdk')) / 'ndk' / spec['ndk']))
    if not (ndk / 'source.properties').is_file() or ('Pkg.Revision = ' + spec['ndk']) not in (ndk / 'source.properties').read_text():
        raise SystemExit('Expected pinned NDK; see verification/native-decoder.md')
    env = os.environ.copy()
    env['PATH'] = str(tools) + os.pathsep + env['PATH']
    versions = {}
    for tool, expected in [('cmake', '3.31.6'), ('meson', '1.9.1'), ('ninja', '1.13.0'), ('nasm', '2.16.03')]:
        command = shutil.which(tool, path=env['PATH'])
        if command is None:
            raise SystemExit('Missing ' + tool + '; see verification/native-decoder.md')
        line = subprocess.check_output([command, '--version' if tool != 'nasm' else '-v'], text=True).splitlines()[0]
        if expected not in line:
            raise SystemExit('Unexpected tool version: ' + line)
        versions[tool] = line
    jdk = Path(os.environ['JAVA_HOME'])
    versions['javac'] = subprocess.check_output([jdk / 'bin/javac', '-version'], text=True).strip()
    if not versions['javac'].startswith('javac 21.'):
        raise SystemExit('JDK21 is required')
    android = stage / 'sdk/platforms/android-37.0/android.jar'
    if not android.is_file():
        raise SystemExit('Missing pinned Android37.0 stub JAR')
    versions['android_jar_sha256'] = digest(android)
    inputs = {str(p.relative_to(REPO)): digest(p) for p in [Path(__file__).resolve(), *sorted(SPEC.iterdir())] if p.is_file()}
    key = hashlib.sha256(json.dumps([inputs, versions, abis], sort_keys=True).encode()).hexdigest()
    artifact = root / ('avif.aar' if selected is None else 'avif-' + '-'.join(abis) + '.aar')
    receipt = artifact.with_suffix('.json')
    if artifact.is_file() and receipt.is_file():
        prior = json.loads(receipt.read_text())
        if prior.get('recipe') == key and prior.get('sha256') == digest(artifact):
            print('Pinned AVIF codec cache verified', flush=True)
            return
    work = root / key
    work.mkdir(exist_ok=True)
    downloads = root / 'downloads'
    downloads.mkdir(exist_ok=True)
    sources = {}
    for name in ['libavif', 'dav1d', 'annotations']:
        entry = spec[name]
        archive = downloads / (name + ('.jar' if name == 'annotations' else '.tar'))
        if not archive.is_file() or digest(archive) != entry['sha256']:
            temporary = archive.with_suffix('.partial')
            with urllib.request.urlopen(entry['url'], timeout=60) as source, temporary.open('wb') as target:
                count = 0
                while block := source.read(1024 * 1024):
                    count += len(block)
                    if count > 32 * 1024 * 1024:
                        raise SystemExit('Source download exceeds bound')
                    target.write(block)
            if digest(temporary) != entry['sha256']:
                temporary.unlink()
                raise SystemExit('Pinned source checksum mismatch: ' + name)
            temporary.replace(archive)
        if name == 'annotations':
            sources[name] = archive
        else:
            destination = work / name
            # Re-extract exact verified source after an interrupted/unqualified build.
            if destination.exists():
                shutil.rmtree(destination)
            destination.mkdir()
            with tarfile.open(archive) as source:
                source.extractall(destination, filter='data')
            children = list(destination.iterdir())
            if len(children) != 1 or not children[0].is_dir():
                raise SystemExit('Unexpected source archive layout')
            sources[name] = children[0]

    def run(command, cwd, log):
        with log.open('a') as output:
            result = subprocess.run([str(x) for x in command], cwd=cwd, env=env, stdout=output, stderr=subprocess.STDOUT)
        if result.returncode:
            raise SystemExit('Native build failed; inspect ' + str(log))

    run(['patch', '--batch', '--fuzz=0', '-p1', '-i', SPEC / 'limits.patch'], sources['libavif'], work / 'patch.txt')
    cc = ndk / 'toolchains/llvm/prebuilt/linux-x86_64/bin'
    triples = {'arm64-v8a': ('aarch64-linux-android', 'aarch64', 'aarch64'),
               'armeabi-v7a': ('armv7a-linux-androideabi', 'arm', 'armv7'),
               'x86': ('i686-linux-android', 'x86', 'i686'),
               'x86_64': ('x86_64-linux-android', 'x86_64', 'x86_64')}
    mapping = '-ffile-prefix-map=' + str(work) + '=/chud-native'
    libraries = {}
    for abi in abis:
        triple, family, cpu = triples[abi]
        unit = work / abi
        # Fresh source needs a fresh configuration, not a stale Meson coredata file.
        if unit.exists():
            shutil.rmtree(unit)
        unit.mkdir()
        cross = unit / 'android.ini'
        binaries = {'c': str(cc / (triple + '34-clang')), 'cpp': str(cc / (triple + '34-clang++')),
                    'ar': str(cc / 'llvm-ar'), 'strip': str(cc / 'llvm-strip'), 'nasm': shutil.which('nasm', path=env['PATH'])}
        cross.write_text('[binaries]\n' + ''.join(k + ' = ' + repr(v) + '\n' for k, v in binaries.items()) +
                         "[host_machine]\nsystem = 'android'\ncpu_family = " + repr(family) + '\ncpu = ' + repr(cpu) +
                         "\nendian = 'little'\n[properties]\nneeds_exe_wrapper = true\n[built-in options]\n" +
                         'c_args = ' + repr([mapping, '-ffunction-sections', '-fdata-sections', '-fstack-protector-strong', '-D_FORTIFY_SOURCE=2']) + '\n')
        log = unit / 'build.txt'
        install = unit / 'install'
        run(['meson', 'setup', unit / 'dav1d', sources['dav1d'], '--cross-file', cross, '--prefix', install,
             '--libdir', 'lib', '--default-library=static', '--buildtype=release', '-Db_staticpic=true',
             '-Denable_tools=false', '-Denable_tests=false', '-Dlogging=false'], unit, log)
        run(['meson', 'compile', '-C', unit / 'dav1d', '-j', '4'], unit, log)
        run(['meson', 'install', '-C', unit / 'dav1d', '--no-rebuild'], unit, log)
        run(['cmake', '-S', SPEC, '-B', unit / 'jni', '-G', 'Ninja',
             '-DCMAKE_TOOLCHAIN_FILE=' + str(ndk / 'build/cmake/android.toolchain.cmake'),
             '-DANDROID_ABI=' + abi, '-DANDROID_PLATFORM=android-34', '-DCMAKE_BUILD_TYPE=Release',
             '-DCMAKE_C_FLAGS=' + mapping, '-DCMAKE_CXX_FLAGS=' + mapping,
             '-DCHUD_DAV1D=' + str(install), '-DCHUD_LIBAVIF=' + str(sources['libavif']),
             '-DCHUD_JNI=' + str(sources['libavif'] / 'android_jni/avifandroidjni/src/main/jni/libavif_jni.cc')], unit, log)
        run(['cmake', '--build', unit / 'jni', '--target', 'avif_android', '-j', '4'], unit, log)
        library = unit / 'jni/libavif_android.so'
        run([cc / 'llvm-strip', '--strip-unneeded', library], unit, log)
        libraries['jni/' + abi + '/libavif_android.so'] = library.read_bytes()
        print(abi + ' pinned AVIF decoder built: ' + str(len(libraries['jni/' + abi + '/libavif_android.so'])) + ' bytes', flush=True)
    classes = work / 'classes'
    classes.mkdir(exist_ok=True)
    run([jdk / 'bin/javac', '--release', '8', '-classpath', str(android) + os.pathsep + str(sources['annotations']),
         '-d', classes, sources['libavif'] / 'android_jni/avifandroidjni/src/main/java/org/aomedia/avif/android/AvifDecoder.java'], work, work / 'java.txt')
    def package(path, entries):
        with zipfile.ZipFile(path, 'w', compression=zipfile.ZIP_DEFLATED) as archive:
            for name, data in sorted(entries.items()):
                info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0)); info.compress_type = zipfile.ZIP_DEFLATED
                archive.writestr(info, data)
    jar = work / 'classes.jar'
    package(jar, {str(p.relative_to(classes)): p.read_bytes() for p in classes.rglob('*.class')})
    libraries['classes.jar'] = jar.read_bytes()
    libraries['AndroidManifest.xml'] = b'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="org.aomedia.avif.android"><uses-sdk android:minSdkVersion="34"/></manifest>'
    libraries['META-INF/LICENSE'] = (sources['libavif'] / 'LICENSE').read_bytes()
    libraries['META-INF/dav1d-LICENSE'] = (sources['dav1d'] / 'COPYING').read_bytes()
    candidate = artifact.with_suffix('.partial')
    package(candidate, libraries)
    candidate.replace(artifact)
    receipt.write_text(json.dumps({'recipe': key, 'inputs': inputs, 'tools': versions, 'abis': abis,
                                  'sources': spec, 'sha256': digest(artifact), 'bytes': artifact.stat().st_size,
                                  'native_sha256': {n: hashlib.sha256(b).hexdigest() for n, b in libraries.items() if n.endswith('.so')}}, indent=2))
    print('Pinned source codec artifact: ' + str(artifact), flush=True)


if __name__ == '__main__':
    main()
