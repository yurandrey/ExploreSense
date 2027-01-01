#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Prepare candidate immutable EGM2008 assets from the exact pinned archive.
No network, no archive-path extraction, no synthetic model substitution."""
import argparse
import hashlib
import json
import math
from pathlib import Path, PurePosixPath
import tempfile
import zipfile

PIN = "408f05e0c04a9f2e17b9ea2d27123f936e9dea60128bb3411a272f8ddbe318dd"
WIDTH, HEIGHT = 4320, 2161
SAMPLES = 2 * WIDTH * HEIGHT
MAX_HEADER, MAX_ARCHIVE = 4096, 32 * 1024 * 1024
PGM_NAMES = {"geoids/egm2008-5.pgm", "egm2008-5.pgm"}
SOURCE = "https://sourceforge.net/projects/geographiclib/files/geoids-distrib/egm2008-5.zip/download"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def validate_pgm(data):
    pos = 0
    def line():
        nonlocal pos
        end = data.find(b"\n", pos, MAX_HEADER)
        if end < 0:
            raise ValueError("Truncated/oversized PGM header")
        result = data[pos:end].decode("ascii").strip()
        pos = end + 1
        return result
    if line() != "P5":
        raise ValueError("Expected binary PGM")
    meta = {}
    while True:
        item = line()
        if not item:
            continue
        if not item.startswith("#"):
            break
        parts = item[1:].split(None, 1)
        if len(parts) == 2 and parts[0] in ("Offset", "Scale"):
            if parts[0] in meta:
                raise ValueError("Duplicate geoid metadata")
            meta[parts[0]] = float(parts[1])
    if item.split() != ["4320", "2161"] or line() != "65535":
        raise ValueError("Unexpected geoid grid geometry")
    offset, scale = meta.get("Offset", math.nan), meta.get("Scale", math.nan)
    if not (math.isfinite(offset) and math.isfinite(scale) and
            -200 <= offset <= 200 and scale > 0 and offset + scale * 65535 <= 200):
        raise ValueError("Invalid PGM vertical scale")
    if len(data) - pos != SAMPLES:
        raise ValueError("Incorrect PGM raster length")
    row = 2 * WIDTH
    if data[pos:pos+row] != data[pos:pos+2] * WIDTH or data[-row:] != data[-row:-row+2] * WIDTH:
        raise ValueError("Nonconstant polar row")
    return {"width": WIDTH, "height": HEIGHT, "offset": offset, "scale": scale}


def prepare(archive, dest, pin=PIN):
    if archive.stat().st_size > MAX_ARCHIVE:
        raise ValueError("Oversized archive")
    raw = archive.read_bytes()
    if not raw or len(raw) > MAX_ARCHIVE or sha(raw) != pin:
        raise ValueError("Geoid archive SHA-256 mismatch")
    # Hash and decode the same immutable byte snapshot.
    import io
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        entries = z.infolist()
        if len(entries) > 128 or len({e.filename for e in entries}) != len(entries):
            raise ValueError("Ambiguous archive")
        grids = [e for e in entries if e.filename in PGM_NAMES and not e.is_dir()]
        if len(grids) != 1 or not SAMPLES <= grids[0].file_size <= SAMPLES + MAX_HEADER:
            raise ValueError("Missing/invalid PGM")
        pgm = z.read(grids[0])
        metadata = validate_pgm(pgm)
        sidecars = {}
        # Preserve every other regular file (bounded). Never extract its
        # original path; the manifest maps deterministic safe filenames.
        total = 0
        for e in entries:
            if e.is_dir() or e is grids[0]:
                continue
            total += e.file_size
            if e.file_size > 262144 or total > 1048576:
                raise ValueError("Unexpected large geoid sidecar")
            data = z.read(e)
            name = PurePosixPath(e.filename).name
            if not name or name in (".", "..") or "\\" in name:
                raise ValueError("Invalid sidecar name")
            key = f"{len(sidecars):03d}-{name}"
            sidecars[key] = (e.filename, data)
    esg = b"ESG1" + hashlib.sha256(pgm).digest() + pgm
    manifest = {"source": SOURCE, "archive_sha256": pin, "pgm_sha256": sha(pgm),
                "esg_sha256": sha(esg), "esg_bytes": len(esg),
                "grid": metadata, "sidecars": [
                    {"file": key, "archive_path": value[0], "sha256": sha(value[1])}
                    for key, value in sidecars.items()]}
    # Publish into a fresh directory only, never replace a previous resource.
    dest = Path(dest)
    if dest.exists():
        raise ValueError("Output already exists")
    dest.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=dest.parent) as td:
        stage = Path(td) / "geoid"
        stage.mkdir()
        (stage / "egm2008-5.esg").write_bytes(esg)
        (stage / "manifest.json").write_text(json.dumps(manifest, indent=2, sort_keys=True)+"\n", encoding="utf-8")
        (stage / "upstream").mkdir()
        for key, (_, data) in sidecars.items():
            (stage / "upstream" / key).write_bytes(data)
        stage.rename(dest)
    return manifest


def selftest():
    with tempfile.TemporaryDirectory() as td:
        root = Path(td)
        archive = root / "fixture.zip"
        pgm = b"P5\n# Offset -108\n# Scale 0.003\n4320 2161\n65535\n" + b"\x88\xb8" * (WIDTH * HEIGHT)
        with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr("geoids/egm2008-5.pgm", pgm)
            z.writestr("geoids/README.txt", b"synthetic fixture only")
        pin = sha(archive.read_bytes())
        result = prepare(archive, root/"good", pin)
        assert (root/"good"/"egm2008-5.esg").read_bytes() == b"ESG1"+hashlib.sha256(pgm).digest()+pgm
        assert result["pgm_sha256"] == sha(pgm)
        assert (root/"good"/"upstream"/"000-README.txt").is_file()
        for bad, target, digest in [(archive, root/"wrong-pin", PIN), (archive, root/"good", pin)]:
            try:
                prepare(bad, target, digest)
            except ValueError:
                pass
            else:
                raise AssertionError("Invalid preparation accepted")
        for damaged in (pgm[:-1], pgm.replace(b"4320", b"4321", 1), pgm[:-1]+b"\x00"):
            try:
                validate_pgm(damaged)
            except ValueError:
                pass
            else:
                raise AssertionError("Damaged PGM accepted")
        assert not (root/"wrong-pin").exists()
    print("Geoid preparation synthetic checks passed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path, nargs="?")
    parser.add_argument("output", type=Path, nargs="?")
    parser.add_argument("--selftest", action="store_true")
    args = parser.parse_args()
    if args.selftest:
        selftest()
    elif args.archive is not None and args.output is not None:
        print(json.dumps(prepare(args.archive, args.output), indent=2))
    else:
        parser.error("Specify archive and fresh output directory or --selftest")
