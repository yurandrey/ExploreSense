#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Check ELF64 arm64 load segments of every packaged native library."""
import struct
import sys
import zipfile

def audit(name, data):
    if data[:6] != b"\x7fELF\x02\x01" or len(data) < 64:
        raise ValueError(f"{name}: not little-endian ELF64")
    machine = struct.unpack_from("<H", data, 18)[0]
    if machine != 183:
        raise ValueError(f"{name}: not AArch64")
    offset = struct.unpack_from("<Q", data, 32)[0]
    entsize, count = struct.unpack_from("<HH", data, 54)
    if entsize < 56 or offset + entsize * count > len(data):
        raise ValueError(f"{name}: invalid program headers")
    loads = 0
    for index in range(count):
        kind, flags, pos, vaddr, paddr, filesz, memsz, align = struct.unpack_from(
            "<IIQQQQQQ", data, offset + index * entsize
        )
        if kind == 1:
            loads += 1
            if align < 16384 or (pos - vaddr) % 16384:
                raise ValueError(f"{name}: LOAD not 16 KiB aligned")
    if not loads:
        raise ValueError(f"{name}: no load segment")

with zipfile.ZipFile(sys.argv[1]) as apk:
    libraries = [n for n in apk.namelist() if n.startswith("lib/") and n.endswith(".so")]
    if not libraries or not any("exploresense_quick_prototype" in n for n in libraries):
        raise SystemExit("Missing fixture native executable")
    for name in libraries:
        if not name.startswith("lib/arm64-v8a/"):
            raise SystemExit(f"Unexpected ABI: {name}")
        audit(name, apk.read(name))
    print(f"Audited {len(libraries)} AArch64 libraries with 16 KiB load alignment")
