#!/usr/bin/env python3
"""Regenerate Android's Vulkan shader pack with the exact configured NDK.

Build in an isolated temporary directory so a failed compile cannot leave a
partially written pack in the source assets. No network access is required.
"""
import json
import os
from pathlib import Path
import platform
import struct
import subprocess
import sys
import tempfile


def validate_pack(directory):
    pack = (directory / "shaders_pack.spv").read_bytes()
    reflection = json.loads((directory / "reflection.json").read_text(encoding="utf-8"))
    if not reflection or not pack:
        raise RuntimeError("Empty Vulkan shader pack")
    offset = 0
    for program in reflection:
        for stage in ("vs", "fs"):
            start, size = program[stage + "_off"], program[stage + "_size"]
            if start != offset or size < 20 or size % 4 or start + size > len(pack):
                raise RuntimeError("Invalid shader pack extent")
            if struct.unpack_from("<I", pack, start)[0] != 0x07230203:
                raise RuntimeError("Invalid SPIR-V header")
            offset += size
    if offset != len(pack):
        raise RuntimeError("Trailing shader pack data")


def main():
    if len(sys.argv) != 3:
        raise SystemExit("Usage: generate_exploresense_shaders.py NDK_DIRECTORY OUTPUT_DIRECTORY")
    ndk, output = (Path(arg).resolve() for arg in sys.argv[1:])
    root = Path(__file__).resolve().parents[2]
    host = {"Linux": "linux-x86_64", "Darwin": "darwin-x86_64",
            "Windows": "windows-x86_64"}.get(platform.system())
    if not host:
        raise RuntimeError("Unsupported shader compiler host")
    compiler = ndk / "shader-tools" / host / ("glslc.exe" if os.name == "nt" else "glslc")
    if not compiler.is_file():
        raise FileNotFoundError(compiler)
    shaders = root / "libs" / "shaders"
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="exploresense-shaders-", dir=output.parent) as temp:
        staging = Path(temp)
        subprocess.run([sys.executable, str(shaders / "vulkan_shaders_preprocessor.py"),
                        str(shaders / "GL"), "shader_index.txt", "shaders_lib.glsl",
                        str(staging), str(compiler), "release"], check=True)
        validate_pack(staging)
        for name in ("shaders_pack.spv", "reflection.json"):
            os.replace(staging / name, output / name)


if __name__ == "__main__":
    main()
