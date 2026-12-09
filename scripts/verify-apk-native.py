#!/usr/bin/env python3
"""Audit the universal APK's 64-bit ELF LOAD alignment and RELRO trailing page."""
import argparse
import struct
import zipfile

parser = argparse.ArgumentParser()
parser.add_argument("apk")
args = parser.parse_args()
page = 16_384
seen = set()
with zipfile.ZipFile(args.apk) as apk:
    for name in apk.namelist():
        parts = name.split("/")
        if len(parts) != 3 or parts[0] != "lib" or parts[1] not in {"arm64-v8a", "x86_64"} or not name.endswith(".so"):
            continue
        raw = apk.read(name)
        assert raw[:6] == b"\x7fELF\x02\x01", (name, "expected little-endian ELF64")
        offset = struct.unpack_from("<Q", raw, 32)[0]
        size, count = struct.unpack_from("<HH", raw, 54)
        assert size >= 56 and 0 < count <= 1024 and offset + size * count <= len(raw)
        headers = [struct.unpack_from("<IIQQQQQQ", raw, offset + index * size) for index in range(count)]
        loads = [h for h in headers if h[0] == 1]
        assert loads, (name, "no LOAD segment")
        for _, _, file_offset, address, _, _, _, alignment in loads:
            assert alignment >= page and (file_offset - address) % page == 0, (name, "LOAD alignment")
        for kind, _, _, address, _, _, memory_size, _ in headers:
            if kind != 0x6474E552:
                continue
            end = address + memory_size
            rounded_end = (end + page - 1) // page * page
            # A non-aligned RELRO end is safe when its trailing page has no writable bytes.
            for _, flags, _, load_address, _, _, load_size, _ in loads:
                assert not (flags & 2 and load_address < rounded_end and load_address + load_size > end), (name, "writable bytes after RELRO in trailing page")
        seen.add(parts[1])
        print(f"{name}: LOAD and RELRO passed")
assert seen == {"arm64-v8a", "x86_64"}, "Expected both universal-APK 64-bit architectures"
