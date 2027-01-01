#!/usr/bin/env bash
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
compiler="${CXX:-c++}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/terrain/terrain_geometry.cpp \
  libs/terrain/terrain_grid.cpp \
  libs/terrain/terrain_surface.cpp \
  libs/terrain/terrain_derivatives.cpp \
  libs/terrain/terrain_profile.cpp \
  libs/terrain/terrain_visibility.cpp \
  libs/terrain/terrain_raster.cpp \
  libs/terrain/terrain_map_tiles.cpp \
  libs/terrain/terrain_map_contours.cpp \
  libs/terrain/terrain_contours.cpp \
  libs/terrain/terrain_contour_lines.cpp \
  libs/terrain/terrain_height_codec.cpp \
  libs/terrain/terrain_height_block.cpp \
  libs/terrain/terrain_block_file.cpp \
  libs/terrain/terrain_block_cache.cpp \
  libs/terrain/terrain_copernicus_record.cpp \
  libs/terrain/terrain_copernicus_catalog.cpp \
  libs/terrain/terrain_copernicus_surface.cpp \
  libs/terrain/terrain_coverage.cpp \
  libs/terrain/terrain_copernicus_import.cpp \
  libs/terrain/terrain_geoid.cpp \
  libs/terrain/terrain_astronomy.cpp \
  libs/terrain/terrain_sha256.cpp \
  libs/portable_hash/sha256.cpp \
  tools/tests/exploresense_terrain_geometry_test.cpp \
  -lz -o "$work/exploresense-terrain-geometry"
"$work/exploresense-terrain-geometry"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/instruments/instrument_math.cpp \
  libs/instruments/instrument_session.cpp \
  tools/tests/exploresense_instrument_test.cpp \
  -o "$work/exploresense-instruments"
"$work/exploresense-instruments"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/geometry/oblate_spheroid_geodesic.cpp \
  tools/tests/exploresense_geodesic_test.cpp \
  -o "$work/exploresense-geodesic"
"$work/exploresense-geodesic"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -Ilibs \
  libs/workspace/resource_policy.cpp \
  tools/tests/exploresense_workspace_policy_test.cpp \
  -o "$work/exploresense-workspace-policy"
"$work/exploresense-workspace-policy"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -Ilibs \
  libs/workspace/revision.cpp \
  libs/portable_hash/sha256.cpp \
  tools/tests/exploresense_workspace_revision_test.cpp \
  -o "$work/exploresense-workspace-revision"
"$work/exploresense-workspace-revision"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/instruments/instrument_math.cpp \
  libs/exploresense_api/pressure_runtime.cpp \
  libs/exploresense_api/measurement.cpp \
  tools/tests/exploresense_api_test.cpp \
  -o "$work/exploresense-api-test"
"$work/exploresense-api-test"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/instruments/instrument_math.cpp \
  libs/exploresense_api/pressure_runtime.cpp \
  libs/exploresense_api/measurement.cpp \
  libs/exploresense_api/task_coordinator.cpp \
  libs/exploresense_api/reference_network.cpp \
  libs/workspace/revision.cpp \
  libs/portable_hash/sha256.cpp \
  tools/portable-core/test_platform.cpp \
  tools/portable-core/scenario_runner.cpp \
  tools/portable-core/virtual_scheduler.cpp \
  tools/portable-core/virtual_record_storage.cpp \
  tools/portable-core/virtual_reference_network.cpp \
  tools/portable-core/exploresense_cli.cpp \
  -o "$work/exploresense-cli"
"$work/exploresense-cli" pressure-demo
"$work/exploresense-cli" multi-device-demo
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -Ilibs \
  libs/exploresense_api/task_coordinator.cpp \
  tools/tests/exploresense_task_test.cpp \
  -o "$work/exploresense-task-test"
"$work/exploresense-task-test"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/instruments/instrument_math.cpp \
  libs/exploresense_api/pressure_runtime.cpp \
  libs/exploresense_api/measurement.cpp \
  libs/exploresense_api/task_coordinator.cpp \
  tools/portable-core/virtual_scheduler.cpp \
  tools/tests/exploresense_scheduler_test.cpp \
  -o "$work/exploresense-scheduler-test"
"$work/exploresense-scheduler-test"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -Ilibs \
  libs/workspace/revision.cpp \
  libs/portable_hash/sha256.cpp \
  tools/portable-core/virtual_record_storage.cpp \
  tools/tests/exploresense_record_storage_test.cpp \
  -o "$work/exploresense-record-storage-test"
"$work/exploresense-record-storage-test"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -Ilibs \
  libs/exploresense_api/reference_network.cpp \
  libs/exploresense_api/task_coordinator.cpp \
  libs/workspace/revision.cpp \
  libs/portable_hash/sha256.cpp \
  tools/portable-core/virtual_reference_network.cpp \
  tools/portable-core/virtual_scheduler.cpp \
  tools/tests/exploresense_reference_network_test.cpp \
  -o "$work/exploresense-reference-network-test"
"$work/exploresense-reference-network-test"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/instruments/instrument_math.cpp \
  libs/exploresense_api/pressure_runtime.cpp \
  libs/exploresense_api/measurement.cpp \
  libs/exploresense_api/task_coordinator.cpp \
  libs/exploresense_api/reference_network.cpp \
  libs/workspace/revision.cpp \
  libs/portable_hash/sha256.cpp \
  tools/portable-core/test_platform.cpp \
  tools/portable-core/scenario_runner.cpp \
  tools/portable-core/virtual_scheduler.cpp \
  tools/portable-core/virtual_record_storage.cpp \
  tools/portable-core/virtual_reference_network.cpp \
  tools/tests/exploresense_test_platform_test.cpp \
  -o "$work/exploresense-test-platform"
"$work/exploresense-test-platform"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/instruments/instrument_math.cpp \
  libs/exploresense_api/pressure_runtime.cpp \
  libs/exploresense_api/measurement.cpp \
  tools/tests/exploresense_measurement_test.cpp \
  -o "$work/exploresense-measurement-test"
"$work/exploresense-measurement-test"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/instruments/instrument_math.cpp \
  libs/exploresense_api/pressure_runtime.cpp \
  libs/exploresense_api/measurement.cpp \
  tools/tests/exploresense_selection_test.cpp \
  -o "$work/exploresense-selection-test"
"$work/exploresense-selection-test"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/instruments/instrument_math.cpp \
  libs/exploresense_api/pressure_runtime.cpp \
  libs/exploresense_api/measurement.cpp \
  libs/exploresense_api/measurement_replay.cpp \
  libs/exploresense_api/capture_journal.cpp \
  libs/exploresense_api/capture_codec.cpp \
  libs/portable_hash/sha256.cpp \
  tools/tests/exploresense_capture_test.cpp \
  -o "$work/exploresense-capture-test"
"$work/exploresense-capture-test"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/instruments/instrument_math.cpp \
  libs/exploresense_api/pressure_runtime.cpp \
  libs/exploresense_api/measurement.cpp \
  libs/exploresense_api/measurement_replay.cpp \
  libs/exploresense_api/capture_journal.cpp \
  libs/exploresense_api/capture_codec.cpp \
  libs/portable_hash/sha256.cpp \
  tools/portable-core/virtual_record_storage.cpp \
  tools/tests/exploresense_capture_codec_test.cpp \
  -o "$work/exploresense-capture-codec-test"
"$work/exploresense-capture-codec-test"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/instruments/instrument_math.cpp \
  libs/exploresense_api/pressure_runtime.cpp \
  libs/exploresense_api/measurement.cpp \
  libs/exploresense_api/capture_codec.cpp \
  libs/exploresense_api/capture_journal.cpp \
  libs/portable_hash/sha256.cpp \
  tools/portable-core/virtual_record_storage.cpp \
  tools/tests/exploresense_capture_journal_test.cpp \
  -o "$work/exploresense-capture-journal-test"
"$work/exploresense-capture-journal-test"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/instruments/instrument_math.cpp \
  libs/exploresense_api/pressure_runtime.cpp \
  libs/exploresense_api/measurement.cpp \
  libs/exploresense_api/capture_codec.cpp \
  libs/exploresense_api/capture_journal.cpp \
  libs/exploresense_api/capture_controller.cpp \
  libs/portable_hash/sha256.cpp \
  tools/portable-core/virtual_record_storage.cpp \
  tools/tests/exploresense_capture_controller_test.cpp \
  -o "$work/exploresense-capture-controller-test"
"$work/exploresense-capture-controller-test"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/instruments/instrument_math.cpp \
  libs/exploresense_api/pressure_runtime.cpp \
  libs/exploresense_api/measurement.cpp \
  libs/exploresense_api/measurement_replay.cpp \
  libs/exploresense_api/capture_codec.cpp \
  libs/exploresense_api/capture_journal.cpp \
  libs/portable_hash/sha256.cpp \
  tools/portable-core/virtual_record_storage.cpp \
  tools/tests/exploresense_journal_replay_test.cpp \
  -o "$work/exploresense-journal-replay-test"
"$work/exploresense-journal-replay-test"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/instruments/instrument_math.cpp \
  libs/exploresense_api/pressure_runtime.cpp \
  libs/exploresense_api/measurement.cpp \
  libs/exploresense_api/measurement_replay.cpp \
  libs/exploresense_api/capture_codec.cpp \
  libs/exploresense_api/capture_journal.cpp \
  libs/exploresense_api/replay_controller.cpp \
  libs/portable_hash/sha256.cpp \
  tools/portable-core/virtual_record_storage.cpp \
  tools/tests/exploresense_replay_controller_test.cpp \
  -o "$work/exploresense-replay-controller-test"
"$work/exploresense-replay-controller-test"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/instruments/instrument_math.cpp \
  libs/exploresense_api/pressure_runtime.cpp \
  libs/exploresense_api/measurement.cpp \
  tools/tests/exploresense_altitude_api_test.cpp \
  -o "$work/exploresense-altitude-api-test"
"$work/exploresense-altitude-api-test"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/instruments/instrument_math.cpp \
  libs/exploresense_api/pressure_runtime.cpp \
  libs/exploresense_api/measurement.cpp \
  libs/exploresense_api/capture_codec.cpp \
  libs/exploresense_api/capture_journal.cpp \
  libs/portable_hash/sha256.cpp \
  libs/exploresense_platform/file_record_storage.cpp \
  tools/tests/exploresense_file_record_storage_test.cpp \
  -o "$work/exploresense-file-record-storage-test"
"$work/exploresense-file-record-storage-test"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -Ilibs \
  libs/terrain/terrain_geometry.cpp \
  libs/terrain/terrain_grid.cpp \
  libs/terrain/terrain_surface.cpp \
  libs/terrain/terrain_derivatives.cpp \
  libs/terrain/terrain_profile.cpp \
  libs/terrain/terrain_visibility.cpp \
  libs/terrain/terrain_raster.cpp \
  libs/terrain/terrain_contours.cpp \
  libs/terrain/terrain_contour_lines.cpp \
  libs/terrain/terrain_height_codec.cpp \
  libs/terrain/terrain_height_block.cpp \
  libs/terrain/terrain_block_file.cpp \
  libs/terrain/terrain_block_cache.cpp \
  libs/terrain/terrain_copernicus_record.cpp \
  libs/terrain/terrain_copernicus_catalog.cpp \
  libs/terrain/terrain_copernicus_surface.cpp \
  libs/terrain/terrain_coverage.cpp \
  libs/terrain/terrain_copernicus_import.cpp \
  libs/terrain/terrain_geoid.cpp \
  libs/terrain/terrain_astronomy.cpp \
  libs/terrain/terrain_sha256.cpp \
  libs/portable_hash/sha256.cpp \
  libs/exploresense_platform/file_terrain.cpp \
  libs/exploresense_api/resource_package.cpp \
  libs/exploresense_api/resource_zip.cpp \
  libs/exploresense_api/reference_network.cpp \
  tools/portable-core/virtual_reference_network.cpp \
  tools/tests/exploresense_file_terrain_test.cpp \
  -lz -o "$work/exploresense-file-terrain"
"$work/exploresense-file-terrain"
"$compiler" -std=c++23 -Wall -Wextra -Wpedantic -Werror -Ilibs \
  libs/portable_hash/sha256.cpp \
  libs/exploresense_platform/file_terrain_cache.cpp \
  tools/tests/exploresense_file_terrain_cache_test.cpp \
  -o "$work/exploresense-file-terrain-cache"
"$work/exploresense-file-terrain-cache"
python3 tools/unix/check_exploresense_portability.py
