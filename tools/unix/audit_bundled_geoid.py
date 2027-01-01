#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Audit exactly the real qualified geoid entry in every application APK."""
import hashlib
from pathlib import Path
import sys
import zipfile

PIN = "ed5f48396d060d756f261ffdc06b60a4d7eec8313410b7640bede748e023180f"
ASSET = "assets/geoid/egm2008-5.esg"
root, stage = map(Path, sys.argv[1:])
expected = {f"assets/geoid/{p.relative_to(stage).as_posix()}": p.read_bytes()
            for p in stage.rglob("*") if p.is_file()}
if ASSET not in expected or hashlib.sha256(expected[ASSET]).hexdigest() != PIN:
    raise SystemExit("Missing or unqualified staged geoid")
if "assets/geoid/manifest.json" not in expected:
    raise SystemExit("Missing staged provenance")
apks = sorted(root.rglob("*.apk"))
if not apks:
    raise SystemExit(f"No application APK found in {root}")
for apk in apks:
    with zipfile.ZipFile(apk) as z:
        entries = [e for e in z.infolist()
                   if not e.is_dir() and e.filename.startswith("assets/geoid/")]
        if len(entries) != len(expected) or {e.filename for e in entries} != set(expected):
            raise SystemExit(f"Incorrect or duplicated geoid assets in {apk}")
        for entry in entries:
            if entry.file_size != len(expected[entry.filename]) or z.read(entry) != expected[entry.filename]:
                raise SystemExit(f"Asset bytes differ: {apk}: {entry.filename}")
            if entry.filename == ASSET and entry.compress_type != zipfile.ZIP_STORED:
                raise SystemExit(f"Geoid must be uncompressed: {apk}")
    print(f"Verified immutable bundled geoid and sidecars: {apk}")
