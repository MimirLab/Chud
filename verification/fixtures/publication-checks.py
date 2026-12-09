#!/usr/bin/env python3
"""Exercise publication rejection/export with invented data, never a live account."""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
import zipfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--vendor-aar', type=Path, help='Optional public RaTeX 0.1.16 AAR for hash-exception controls')
    args = parser.parse_args()
    script = Path(__file__).resolve().parents[2] / 'scripts/audit-publication.py'
    results = []
    with tempfile.TemporaryDirectory(prefix='chud-publication-test-') as temporary:
        base = Path(temporary)
        root = base / 'source'
        root.mkdir()
        subprocess.run(['git', 'init', '-q', str(root)], check=True)
        (root / '.gitignore').write_text('*.zip\n.env\n')
        (root / 'README.md').write_text('Synthetic public fixture.\n')
        (root / 'owner-packet.zip').write_bytes(b'Not for distribution')

        def invoke(extra=()):
            result = subprocess.run(['python3', str(script), '--root', str(root), *extra], capture_output=True, text=True)
            return result, json.loads(result.stdout) if result.stdout else {}

        output = base / 'source-candidate.zip'
        process, report = invoke(['--source-archive', str(output)])
        assert process.returncode == 0 and report['source_archive_created']
        with zipfile.ZipFile(output) as archive:
            assert set(archive.namelist()) == {'.gitignore', 'README.md'}
        results.append('clean export excludes ignored inputs and Git metadata')

        identity = '12345678' + '-1234-4234-8234-' + '123456789abc'
        mail = 'privacy-canary@' + 'not-a-real-domain.example'
        local_path = '/home/' + 'synthetic-owner/private.txt'
        cases = [('local-path', local_path.encode()),
                 ('utf16-path', local_path.encode('utf-16le')),
                 ('conversation-link', ('https://chatgpt.com/c/' + identity).encode()),
                 ('profile-email', json.dumps({'email': mail}).encode()),
                 ('credential', ('sk-' + 'proj-' + 'A' * 56).encode())]
        for label, canary in cases:
            (root / 'notes.txt').write_bytes(canary)
            destination = base / (label + '.zip')
            process, report = invoke(['--source-archive', str(destination)])
            assert process.returncode == 1 and report['findings'] and not destination.exists()
            assert canary.decode(errors='replace') not in process.stdout + process.stderr
            (root / 'notes.txt').unlink()
            results.append(label + ' rejected without echoing its value')

        fixture = root / 'core/src/test/Fixture.kt'
        fixture.parent.mkdir(parents=True)
        fixture.write_text(identity)
        process, report = invoke()
        assert process.returncode == 1 and any(row['kind'] == 'non-synthetic-fixture-identifier' for row in report['findings'])
        fixture.write_text('00000000-0000-4000-8000-a00000000001')
        process, report = invoke()
        assert process.returncode == 0
        results.append('fixture identities require a synthetic namespace')

        (root / '.env').write_text('Private canary only')
        subprocess.run(['git', '-C', str(root), 'add', '-f', '.env'], check=True)
        process, report = invoke()
        assert process.returncode == 1 and any(row['kind'] == 'private-or-build-input' for row in report['findings'])
        subprocess.run(['git', '-C', str(root), 'reset', '-q', '--', '.env'], check=True)
        (root / '.env').unlink()
        results.append('forced private configuration rejected')

        for name in ['release.pass', 'release.p12', 'release.pfx']:
            material = root / name
            material.write_text('Synthetic signing input only')
            process, report = invoke()
            assert process.returncode == 1 and any(row['kind'] == 'private-or-build-input' for row in report['findings'])
            material.unlink()
        results.append('signing password and PKCS12 inputs rejected')

        outside = base / 'outside.txt'
        outside.write_text('Private canary only')
        (root / 'linked').symlink_to(outside)
        process, report = invoke()
        assert process.returncode == 1 and any(row['kind'] == 'source-symlink-or-escape' for row in report['findings'])
        (root / 'linked').unlink()
        results.append('source symlink rejected')

        apk = base / 'canary.apk'
        with zipfile.ZipFile(apk, 'w') as archive:
            archive.writestr('assets/Cookies', b'Private canary only')
        process, report = invoke(['--apk', str(apk)])
        assert process.returncode == 1 and any(row['kind'] == 'packaged-private-input' for row in report['findings'])
        results.append('packaged account storage rejected')

        if args.vendor_aar:
            member = 'lib/arm64-v8a/libratex_ffi.so'
            with zipfile.ZipFile(args.vendor_aar) as archive:
                vendor = archive.read(member.replace('lib/', 'jni/', 1))
            with zipfile.ZipFile(apk, 'w') as archive:
                archive.writestr(member, vendor)
            process, report = invoke(['--apk', str(apk)])
            assert process.returncode == 0 and report['public_vendor_native_members_verified'] == 1
            results.append('exact public vendor bytes accepted')
            with zipfile.ZipFile(apk, 'w') as archive:
                archive.writestr(member, vendor + local_path.encode())
            process, report = invoke(['--apk', str(apk)])
            assert process.returncode == 1 and report['public_vendor_native_members_verified'] == 0
            results.append('altered vendor member loses its exception')
    print(json.dumps({'passed': len(results), 'controls': results, 'account_data_used': False}, indent=2))


if __name__ == '__main__':
    main()
