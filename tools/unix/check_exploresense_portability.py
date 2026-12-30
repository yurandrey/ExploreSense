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
for file in sorted(list((ROOT / "libs/terrain").rglob("*")) +
                   list((ROOT / "libs/instruments").rglob("*")) +
                   list((ROOT / "libs/workspace").rglob("*")) +
                   list((ROOT / "libs/portable_hash").rglob("*")) +
                   list((ROOT / "libs/exploresense_api").rglob("*"))):
    if file.suffix not in (".hpp", ".cpp", ".h", ".cc"):
        continue
    path = file.relative_to(ROOT).as_posix()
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
require("PRIVATE /fp:precise" in terrain_cmake and "UNITY_BUILD OFF" in terrain_cmake,
        "Portable terrain target must preserve MSVC IEEE semantics and separate translation units")

require("add_subdirectory(instruments)" in read("libs/CMakeLists.txt"),
        "Portable instrument target is not registered")
instrument_cmake = read("libs/instruments/CMakeLists.txt")
require("PRIVATE -fno-fast-math" in instrument_cmake and "PRIVATE /fp:precise" in instrument_cmake
        and "UNITY_BUILD OFF" in instrument_cmake, "Instrument IEEE build options lost")
for file in sorted((ROOT / "libs/instruments").glob("*")):
    if file.suffix in (".hpp", ".cpp"):
        require('#include "terrain/' not in read(file.relative_to(ROOT).as_posix()),
                "Independent instrument target depends on terrain")

require("add_subdirectory(workspace)" in read("libs/CMakeLists.txt"),
        "Portable workspace target is not registered")
for file in sorted((ROOT / "libs/workspace").glob("*")):
    if file.suffix in (".hpp", ".cpp"):
        source = read(file.relative_to(ROOT).as_posix())
        for dependency in ('#include "terrain/', '#include "instruments/', '#include "storage/', '#include "base/'):
            require(dependency not in source, f"Workspace core depends on {dependency}")

require("add_subdirectory(portable_hash)" in read("libs/CMakeLists.txt"),
        "Shared digest target is not registered")
require("exploresense_hash" in read("libs/terrain/CMakeLists.txt") and
        "exploresense_hash" in read("libs/workspace/CMakeLists.txt"),
        "Terrain and workspace must link the shared digest")
require("portable_hash::Sha256" in read("libs/terrain/terrain_sha256.cpp"),
        "Terrain no longer delegates to the shared digest")

require("add_subdirectory(exploresense_platform)" in read("libs/CMakeLists.txt"),
        "Real platform adapter target is not registered")
require("add_subdirectory(exploresense_api)" in read("libs/CMakeLists.txt"),
        "ExploreSense API target is not registered")
api_cmake = read("libs/exploresense_api/CMakeLists.txt")
require("PRIVATE -fno-fast-math" in api_cmake and "PRIVATE /fp:precise" in api_cmake,
        "ExploreSense API must preserve IEEE validation")
for header in ("platform_api.hpp", "sensor_api.hpp", "core_api.hpp", "task_api.hpp", "record_storage.hpp", "reference_network.hpp", "measurement.hpp", "source_selection.hpp", "capture_api.hpp", "capture_codec.hpp", "capture_journal.hpp", "capture_controller.hpp"):
    source = read("libs/exploresense_api/" + header)
    for dependency in ('#include "instruments/', '#include "terrain/', '#include "workspace/', '#include "map/'):
        require(dependency not in source, f"Public API leaks implementation: {header}")

geodesic = read("libs/geometry/oblate_spheroid_geodesic.cpp")
require('#include "platform/' not in geodesic and '#include "base/' not in geodesic,
        "Scalar geodesic core has acquired an engine or platform dependency")
geometry_cmake = read("libs/geometry/CMakeLists.txt")
for marker in ('oblate_spheroid_geodesic.cpp PROPERTIES COMPILE_OPTIONS "-fno-fast-math"',
               'oblate_spheroid_geodesic.cpp PROPERTIES COMPILE_OPTIONS "/fp:precise"',
               'oblate_spheroid_geodesic.cpp PROPERTIES SKIP_UNITY_BUILD_INCLUSION ON'):
    require(marker in geometry_cmake, f"Missing geodesic compile boundary: {marker}")
require("detail::LegacyDistance" in read("libs/geometry/oblate_spheroid.cpp"),
        "Legacy engine distance no longer uses the common geodesic kernel")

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
