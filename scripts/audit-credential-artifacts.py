#!/usr/bin/env python3
"""High-confidence credential-pattern scan; print locations/categories, never matched values.

Default: publication-candidate files (tracked plus nonignored untracked files).
--apk: also scan uncompressed package members, including DEX/native strings.
This is a narrow leak detector, not arbitrary-PII detection or security certification.
"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import zipfile


PATTERNS = {
    "private-key": rb"-----BEGIN (?:RSA |EC |OPENSSH |DSA |ENCRYPTED )?PRIVATE KEY-----",
    "jwt": rb"\beyJ[A-Za-z0-9_-]{12,}\.eyJ[A-Za-z0-9_-]{12,}\.[A-Za-z0-9_-]{16,}\b",
    "github-token": rb"\b(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{50,})\b",
    "openai-key": rb"\bsk-(?:proj-|svcacct-)?[A-Za-z0-9_-]{40,}\b",
    "provider-session-cookie": rb"\b__Secure-(?:next-auth|authjs)\.session-token(?:\.\d+)?=[A-Za-z0-9._%~-]{40,}",
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, action="append", default=[])
    args = parser.parse_args()
    findings = []
    files = 0
    members = 0
    expressions = {kind: re.compile(pattern) for kind, pattern in PATTERNS.items()}

    def scan(label, data):
        for kind, expression in expressions.items():
            for match in expression.finditer(data):
                findings.append({"path": label, "line": data.count(b"\n", 0, match.start()) + 1, "kind": kind})

    names = subprocess.check_output(["git", "ls-files", "--cached", "--others", "--exclude-standard", "-z"])
    for name in sorted(set(names.decode().split("\0")) - {""}):
        path = Path(name)
        if path.is_symlink() or not path.is_file():
            continue
        scan(name, path.read_bytes())
        files += 1
    for apk in args.apk:
        with zipfile.ZipFile(apk) as package:
            for item in package.infolist():
                if item.is_dir():
                    continue
                label = f"{apk.name}!{item.filename}"
                if item.filename.lower().endswith((".jks", ".keystore", ".p12", ".pfx")):
                    findings.append({"path": label, "kind": "packaged-keystore"})
                scan(label, package.read(item))
                members += 1
    print(json.dumps({"source_files": files, "apk_members": members, "findings": findings}, indent=2))
    return 1 if findings else 0


if __name__ == "__main__":
    raise SystemExit(main())
