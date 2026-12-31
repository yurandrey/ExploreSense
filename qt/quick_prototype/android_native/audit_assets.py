#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Verify explicitly staged Drape assets remain byte-identical and uncompressed."""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import tempfile
import warnings
import zipfile

REQUIRED = {"World.mwm", "WorldCoasts.mwm", "classificator.txt",
            "countries.txt", "categories.txt"}

def digest(stream):
    result = hashlib.sha256()
    size = 0
    for chunk in iter(lambda: stream.read(1024 * 1024), b""):
        result.update(chunk)
        size += len(chunk)
    return {"bytes": size, "sha256": result.hexdigest()}

def check_names(entries):
    if not REQUIRED <= entries.keys():
        raise ValueError(f"Missing required assets: {sorted(REQUIRED - entries.keys())}")
    for name, info in entries.items():
        p = PurePosixPath(name)
        if (not name or p.is_absolute() or p.as_posix() != name or
                ".." in p.parts or "\\" in name or name.startswith("assets/")):
            raise ValueError(f"Invalid asset path: {name}")
        if (not isinstance(info["bytes"], int) or info["bytes"] <= 0 or
                len(info["sha256"]) != 64 or
                any(c not in "0123456789abcdef" for c in info["sha256"])):
            raise ValueError(f"Invalid asset identity: {name}")

def make_manifest(root):
    root = Path(root)
    if root.is_symlink() or not root.is_dir():
        raise ValueError("Expected explicit staging directory, not a symlink")
    entries = {}
    for path in sorted(root.rglob("*")):
        if path.is_symlink():
            raise ValueError(f"Resolve staging symlink before manifest: {path}")
        if path.is_dir():
            continue
        if not path.is_file():
            raise ValueError(f"Not a regular asset: {path}")
        name = path.relative_to(root).as_posix()
        with path.open("rb") as stream:
            entries[name] = digest(stream)
    check_names(entries)
    return entries

def verify(apk, entries):
    check_names(entries)
    with zipfile.ZipFile(apk) as archive:
        by_name = {}
        for entry in archive.infolist():
            by_name.setdefault(entry.filename, []).append(entry)
        for name, expected in entries.items():
            matches = by_name.get("assets/" + name, [])
            if len(matches) != 1:
                raise ValueError(f"{name}: missing or duplicate APK entry")
            entry = matches[0]
            if (entry.compress_type != zipfile.ZIP_STORED or
                    entry.file_size != expected["bytes"] or
                    entry.compress_size != entry.file_size):
                raise ValueError(f"{name}: compressed or wrong size")
            with archive.open(entry) as stream:
                actual = digest(stream)
            if actual != expected:
                raise ValueError(f"{name}: staged bytes differ")
    print(f"Map asset audit PASS: {len(entries)} stored files, "
          f"{sum(x['bytes'] for x in entries.values())} bytes")

def selftest():
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp) / "assets"
        root.mkdir()
        for name in REQUIRED:
            (root / name).write_bytes(name.encode() * 4)
        nested = root / "resources-mdpi"
        nested.mkdir()
        (nested / "symbols.png").write_bytes(b"symbol fixture")
        entries = make_manifest(root)
        apk = Path(tmp) / "test.apk"
        def build(mode):
            with zipfile.ZipFile(apk, "w") as archive:
                for name in entries:
                    if mode == "missing" and name == "WorldCoasts.mwm":
                        continue
                    data = (root / name).read_bytes()
                    if mode == "changed" and name == "World.mwm":
                        data = b"x" * len(data)
                    archive.writestr("assets/" + name, data,
                        compress_type=zipfile.ZIP_DEFLATED
                        if mode == "compressed" else zipfile.ZIP_STORED)
                if mode == "duplicate":
                    with warnings.catch_warnings():
                        warnings.simplefilter("ignore", UserWarning)
                        archive.writestr("assets/World.mwm", b"duplicate")
        build("valid")
        verify(apk, entries)
        for mode in ("missing", "changed", "compressed", "duplicate"):
            build(mode)
            try:
                verify(apk, entries)
            except ValueError:
                pass
            else:
                raise AssertionError(f"Invalid archive passed: {mode}")
        print("Map asset audit self-test PASS")

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("mode", nargs="?", choices=("manifest", "verify"))
    parser.add_argument("input", nargs="?")
    parser.add_argument("manifest", nargs="?")
    args = parser.parse_args()
    if args.self_test:
        selftest()
        return
    if not all((args.mode, args.input, args.manifest)):
        parser.error("Specify manifest STAGED_ASSETS MANIFEST or verify APK MANIFEST")
    manifest = Path(args.manifest)
    if args.mode == "manifest":
        entries = make_manifest(args.input)
        manifest.write_text(json.dumps(entries, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    else:
        verify(args.input, json.loads(manifest.read_text(encoding="utf-8")))

if __name__ == "__main__":
    main()
