#!/usr/bin/env python3
"""Check publication inputs without printing matched private values.

This supplements credential-pattern checks and manual content/provenance review.
It cannot identify every private sentence or encoded/visual disclosure.
Source archives use Git's publication candidates, never the whole working folder.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import zipfile


PRIVATE_PATH = re.compile(rb'/(?:home|Users)/[A-Za-z0-9_.-]+/|/run/media/[A-Za-z0-9_.-]+/')
CHAT_LINK = re.compile(rb'https?://(?:www\.)?(?:chatgpt\.com|chat\.openai\.com)/(?:c/|share/(?:e/)?)'
                       rb'((?:[0-9a-f]{8}-)(?:[0-9a-f]{4}-){3}[0-9a-f]{12})', re.I)
EMAIL_FIELD = re.compile(rb'["\x27](?:email|user_email)["\x27]\s*:\s*["\x27]([^"\x27\r\n]+)', re.I)
UUID_LITERAL = re.compile(rb'\b[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\b', re.I)
PRIVATE_NAMES = {'cookies', 'cookies-journal', 'login data', 'web data', 'auth-session.json',
                 '.env', 'local.properties', 'development.env', 'userdata-qemu.img'}
PRIVATE_DIRS = {'.git', '.gradle', '.kotlin', 'node_modules', 'artifacts', 'evidence',
                'private-inputs', 'research', 'app_webview'}
PRIVATE_SUFFIXES = {'.apk', '.aab', '.zip', '.har', '.db', '.sqlite', '.sqlite3',
                    '.keystore', '.jks', '.p12', '.pfx', '.pass'}
# Exact bytes verified against the anonymous Maven Central RaTeX 0.1.16 AAR.
# Its public vendor build paths are not owner data. No other category is exempted,
# and an upgrade or changed binary requires another provenance review.
PUBLIC_VENDOR_NATIVE = {
    'lib/arm64-v8a/libratex_ffi.so': 'af665b173bbac723a09873c2e2101b9f1ce00c960232e12b5c7017cc8b743f77',
    'lib/armeabi-v7a/libratex_ffi.so': '4f5c6edc298c19e5a9c1f58a7cc923b9cd173e6035602c8e312de5a6b6c8b38c',
    'lib/x86_64/libratex_ffi.so': '53da38d0f1b627d9b9d089757a36044ff8708dc9b1c603b1d20f328d3e6c22fb',
}


def safe_label(label):
    return PRIVATE_PATH.sub(b'[private-path]/', str(label).encode()).decode(errors='replace')


def inspect_content(label, data):
    # Android/native strings are normally UTF-8; also catch simple UTF-16 literals.
    candidates = [data] + ([data.replace(b'\0', b'')] if b'\0' in data else [])
    kinds = set()
    for text in candidates:
        if PRIVATE_PATH.search(text):
            kinds.add('personal-filesystem-path')
        if any(not match.group(1).startswith(b'00000000-') for match in CHAT_LINK.finditer(text)):
            kinds.add('concrete-conversation-link')
        if any(b'@' in match.group(1) and not match.group(1).endswith((b'.test', b'.invalid'))
               for match in EMAIL_FIELD.finditer(text)):
            kinds.add('profile-email-literal')
        if ('/src/test/' in label or '/src/androidTest/' in label or label.startswith('verification/fixtures/')):
            if any(not match.group().startswith(b'00000000-') for match in UUID_LITERAL.finditer(text)):
                kinds.add('non-synthetic-fixture-identifier')
    return [{'path': safe_label(label), 'kind': kind} for kind in sorted(kinds)]


def source_candidates(root):
    names = subprocess.check_output(['git', 'ls-files', '--cached', '--others', '--exclude-standard', '-z'], cwd=root)
    return sorted(set(names.decode().split('\0')) - {''})


def private_file(name):
    path = Path(name)
    return (path.name.lower() in PRIVATE_NAMES or
            (path.name.startswith('.env.') and path.name != '.env.example') or
            path.suffix.lower() in PRIVATE_SUFFIXES or
            any(part.lower() in PRIVATE_DIRS for part in path.parts))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=Path(__file__).resolve().parent.parent)
    parser.add_argument('--apk', type=Path, action='append', default=[])
    parser.add_argument('--source-archive', type=Path)
    args = parser.parse_args()
    root = args.root.resolve()
    findings = []
    files = []
    for name in source_candidates(root):
        path = root / name
        if path.is_symlink() or not path.resolve().is_relative_to(root):
            findings.append({'path': safe_label(name), 'kind': 'source-symlink-or-escape'})
            continue
        if not path.is_file():
            continue
        if private_file(name):
            findings.append({'path': safe_label(name), 'kind': 'private-or-build-input'})
            continue
        data = path.read_bytes()
        findings.extend(inspect_content(name, data))
        files.append((name, data, bool(path.stat().st_mode & 0o111)))
    members = 0
    verified_vendor_members = 0
    for apk in args.apk:
        with zipfile.ZipFile(apk) as archive:
            for entry in archive.infolist():
                if entry.is_dir():
                    continue
                if private_file(entry.filename):
                    findings.append({'path': safe_label(apk.name + '!' + entry.filename), 'kind': 'packaged-private-input'})
                data = archive.read(entry)
                matches = inspect_content(apk.name + '!' + entry.filename, data)
                if PUBLIC_VENDOR_NATIVE.get(entry.filename) == hashlib.sha256(data).hexdigest():
                    matches = [match for match in matches if match['kind'] != 'personal-filesystem-path']
                    verified_vendor_members += 1
                findings.extend(matches)
                members += 1
    # Reuse the established credential detector; its report contains no matched values.
    command = [sys.executable, str(Path(__file__).with_name('audit-credential-artifacts.py'))]
    for apk in args.apk:
        command.extend(['--apk', str(apk.resolve())])
    credentials = subprocess.run(command, cwd=root, capture_output=True, text=True)
    if credentials.returncode not in (0, 1):
        raise SystemExit('Credential audit failed to run; no source archive created.')
    findings.extend(json.loads(credentials.stdout)['findings'])
    report = {'source_files': len(files), 'apk_members': members, 'findings': findings,
              'public_vendor_native_members_verified': verified_vendor_members,
              'scope': 'pattern and file-admission checks; manual content review remains necessary'}
    if not findings and args.source_archive:
        output = args.source_archive.resolve()
        if output.is_relative_to(root):
            raise SystemExit('Write the source candidate outside the checkout.')
        output.parent.mkdir(parents=True, exist_ok=True)
        pending = output.with_suffix(output.suffix + '.partial')
        try:
            with zipfile.ZipFile(pending, 'w', compression=zipfile.ZIP_DEFLATED) as archive:
                for name, data, executable in files:
                    info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
                    info.compress_type = zipfile.ZIP_DEFLATED
                    info.external_attr = (0o100755 if executable else 0o100644) << 16
                    archive.writestr(info, data)
            pending.replace(output)
        finally:
            pending.unlink(missing_ok=True)
        report['source_archive_created'] = True
    print(json.dumps(report, indent=2))
    return 1 if findings else 0


if __name__ == '__main__':
    raise SystemExit(main())
