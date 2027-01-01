#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Independent ZIP64 interoperability."""
import hashlib
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import zipfile


def verify(executable):
    with tempfile.TemporaryDirectory() as temp:
        path = Path(temp) / "fixture.espack"
        subprocess.run([executable, str(path)], check=True, timeout=60)
        expected = bytes(i % 251 for i in range(200003))
        with zipfile.ZipFile(path) as archive:
            assert archive.namelist() == [
                "manifest.espm", "payload/0.bin", "payload/1.bin"
            ]
            assert archive.testzip() is None
            for item in archive.infolist():
                assert item.compress_type == zipfile.ZIP_STORED
                assert item.flag_bits == 8
                assert item.extract_version == 45
                assert item.file_size == item.compress_size
                assert item.external_attr >> 16 == 0o100644
            manifest = archive.read("manifest.espm")
            assert manifest[:5] == b"ESPM1"
            assert hashlib.sha256(manifest[:-32]).digest() == manifest[-32:]
            assert archive.read("payload/0.bin") == expected
            assert archive.read("payload/1.bin") == bytes((1, 2, 3, 4))
            # Independently parse standard ZIP64 EOCD and locator.
            with path.open("rb") as stream:
                stream.seek(-98, 2)
                footer = stream.read(98)
                size = stream.tell()
            magic, record_size = struct.unpack_from("<IQ", footer)
            assert magic == 0x06064B50 and record_size == 44
            count, directory_size, directory_offset = struct.unpack_from("<QQQ", footer, 32)
            assert count == 3 and directory_offset + directory_size == size - 98
            assert struct.unpack_from("<IQ", footer, 56)[0] == 0x07064B50
            assert struct.unpack_from("<Q", footer, 64)[0] == size - 98
    print("Independent Python ZIP64 read and CRC validation passed")


if __name__ == "__main__":
    verify(sys.argv[1])
