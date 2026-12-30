#!/usr/bin/env python3
"""Guard the first shared C++ kernel and its IEEE-safe build boundaries."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def read(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")


def require(condition: bool, message: str) -> None:
    if not condition:
        raise RuntimeError(message)


# Shared terrain algorithms must not acquire platform or presentation dependencies.
for path in (
    "libs/terrain/terrain_geometry.hpp",
    "libs/terrain/terrain_geometry.cpp",
    "libs/terrain/terrain_grid.hpp",
    "libs/terrain/terrain_grid.cpp",
    "libs/terrain/terrain_surface.hpp",
    "libs/terrain/terrain_surface.cpp",
    "libs/terrain/terrain_derivatives.hpp",
    "libs/terrain/terrain_derivatives.cpp",
    "libs/terrain/terrain_profile.hpp",
    "libs/terrain/terrain_profile.cpp",
    "libs/terrain/terrain_visibility.hpp",
    "libs/terrain/terrain_visibility.cpp",
):
    source = read(path)
    forbidden = (
        "#include <jni.h>",
        "#include <Qt",
        "#include <Q",
        '#include "platform/',
        "#include <android",
        "#include <windows.h>",
        "JNIEnv",
        "QObject",
        "android.content.",
    )
    for token in forbidden:
        require(token not in source, f"Platform dependency {token!r} leaked into {path}")

require("add_subdirectory(terrain)" in read("libs/CMakeLists.txt"),
        "Portable terrain target is not registered in the shared CMake build")
terrain_cmake = read("libs/terrain/CMakeLists.txt")
require('target_compile_options(${PROJECT_NAME} PRIVATE -fno-fast-math)' in terrain_cmake,
        "Portable terrain target must preserve IEEE NaN/finite semantics")

# The root build enables -ffast-math. These translation units execute ExploreSense
# validation paths that rely on NaN meaning 'unavailable', not a numeric zero.
expected_overrides = {
    "libs/kml/CMakeLists.txt": "set_source_files_properties(serdes.cpp serdes_gpx.cpp",
    "libs/map/CMakeLists.txt": "set_source_files_properties(bookmark_manager.cpp gps_track_collection.cpp",
    "android/sdk/src/main/cpp/CMakeLists.txt": "set_source_files_properties(app/organicmaps/sdk/TrackRecorder.cpp",
    "libs/kml/kml_tests/CMakeLists.txt": "target_compile_options(${PROJECT_NAME} PRIVATE -fno-fast-math)",
}
for path, marker in expected_overrides.items():
    source = read(path)
    require(marker in source and "-fno-fast-math" in source,
            f"Missing IEEE-safe compile option in {path}")

platforms = read("cmake/OmimPlatform.cmake")
for marker in ("PLATFORM_LINUX TRUE", "PLATFORM_MAC TRUE", "PLATFORM_WIN TRUE",
               "PLATFORM_ANDROID TRUE", "PLATFORM_IPHONE TRUE"):
    require(marker in platforms, f"Shared CMake platform selection lost {marker}")
platform_cmake = read("libs/platform/CMakeLists.txt")
for marker in ("platform_linux.cpp", "platform_win.cpp", "platform_android.cpp",
               "platform_ios.mm", "platform_qt.cpp"):
    require(marker in platform_cmake, f"Shared platform adapter lost {marker}")

runner = read("tools/check-exploresense-portable-core.sh")
require("check_exploresense_portability.py" in runner,
        "Portable-core test runner does not execute this audit")

print("ExploreSense portability boundary and IEEE build audit passed")
