#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Stage Android runtime assets from the pinned repository, not a user workspace."""
from pathlib import Path
import shutil
import sys
import tempfile
from audit_assets import make_manifest, digest

EXTENSIONS = {".txt", ".bin", ".html", ".png", ".json", ".ttf", ".sdf",
              ".ui", ".config", ".csv", ".obj", ".xml", ".otf"}

def stage(repo, dest):
    repo = repo.resolve(strict=True)
    data = repo / "data"
    if dest.exists():
        raise ValueError(f"Staging path must be new: {dest}")
    dest.mkdir(parents=True)
    def copy(source, name):
        if any(part.startswith(".") for part in name.parts):
            return
        if name.suffix == ".mwm" and name.as_posix() not in ("World.mwm", "WorldCoasts.mwm"):
            return
        if "vulkan_shaders" in name.parts or name.suffix == ".spv":
            return
        if not source.exists():
            raise ValueError(f"Missing generated runtime asset: {source}")
        real = source.resolve(strict=True)
        if not real.is_relative_to(repo) or not real.is_file():
            raise ValueError(f"Asset not a regular repository file: {source}")
        if real.stat().st_size == 0:
            print(f"Skip empty optional asset {name}")
            return
        target = dest / name
        target.parent.mkdir(parents=True, exist_ok=True)
        if target.exists():
            with real.open("rb") as a, target.open("rb") as b:
                if digest(a) != digest(b):
                    raise ValueError(f"Conflicting staged asset: {name}")
            return
        shutil.copyfile(real, target)
    def visit(source, name, ancestors):
        if any(part.startswith(".") for part in name.parts):
            return
        if "vulkan_shaders" in name.parts:
            return
        if source.is_dir():
            real = source.resolve(strict=True)
            if not real.is_relative_to(repo) or real in ancestors:
                raise ValueError(f"Unsafe/cyclic asset directory: {source}")
            for child in sorted(source.iterdir()):
                visit(child, name / child.name, ancestors | {real})
        else:
            copy(source, name)
    # Reuse the production Android asset layout as baseline.
    roots = [repo / "android/app/src/main/assets", repo / "android/sdk/src/main/assets"]
    present = [root for root in roots if root.is_dir()]
    if not present:
        raise ValueError("No existing Android asset roots found")
    for root in present:
        if not root.resolve(strict=True).is_relative_to(repo):
            raise ValueError(f"Asset root outside repository: {root}")
        for child in sorted(root.iterdir()):
            visit(child, Path(child.name), {root.resolve()})
    for source in sorted(data.iterdir()):
        if source.is_file() and (source.suffix in EXTENSIONS or source.name in ("World.mwm","WorldCoasts.mwm")):
            copy(source, Path(source.name))
    for directory in ("fonts", "symbols", "countries-strings", "categories-strings", "strings"):
        root = data / directory
        if root.is_dir():
            visit(root, Path(directory), set())
    entries = make_manifest(dest)
    if not any(n.startswith("fonts/") and n.endswith(".ttf") for n in entries):
        raise ValueError("Missing renderer fonts")
    if not any(n.startswith("symbols/") and n.endswith("symbols.png") for n in entries):
        raise ValueError("Missing renderer symbol atlases")
    if not any(n.startswith("symbols/default/") and n.endswith(".ui") for n in entries):
        raise ValueError("Missing GUI skin")
    print(f"Staged {len(entries)} assets ({sum(x['bytes'] for x in entries.values())} bytes)")

def selftest():
    with tempfile.TemporaryDirectory() as tmp:
        base = Path(tmp)
        repo = base / "repo"
        data = repo / "data"
        assets = repo / "android/app/src/main/assets"
        assets.mkdir(parents=True)
        def put(name, payload=b"test resource"):
            path = data / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(payload)
            return path
        for name in ("World.mwm", "WorldCoasts.mwm", "classificator.txt",
                     "countries.txt", "categories.txt", "fonts/sample.ttf",
                     "symbols/mdpi/light/symbols.png", "symbols/default/walking.ui"):
            put(name, name.encode())
        (assets / "classificator.txt").symlink_to(data / "classificator.txt")
        (assets / "fonts").symlink_to(data / "fonts", target_is_directory=True)
        put("extra.mwm")
        put("vulkan_shaders/test.spv")
        dest = base / "valid"
        stage(repo, dest)
        entries = make_manifest(dest)
        assert "World.mwm" in entries and "extra.mwm" not in entries
        assert "fonts/sample.ttf" in entries and not (dest / "fonts").is_symlink()
        def reject(name):
            try:
                stage(repo, base / name)
            except ValueError:
                return
            raise AssertionError(f"Invalid staging passed: {name}")
        (assets / "classificator.txt").unlink()
        (assets / "classificator.txt").write_bytes(b"conflicting bytes")
        reject("conflict")
        (assets / "classificator.txt").unlink()
        external = base / "external.txt"
        external.write_bytes(b"outside")
        (assets / "external.txt").symlink_to(external)
        reject("outside")
        (assets / "external.txt").unlink()
        (assets / "broken.txt").symlink_to(data / "missing.txt")
        reject("broken")
        (assets / "broken.txt").unlink()
        (data / "WorldCoasts.mwm").unlink()
        reject("missing-world")
    print("Map asset staging self-test PASS")

if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        selftest()
    elif len(sys.argv) == 3:
        stage(Path(sys.argv[1]), Path(sys.argv[2]))
    else:
        raise SystemExit("Usage: stage_assets.py REPO DEST or --self-test")
