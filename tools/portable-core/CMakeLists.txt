# Standalone compile/test harness for the exact shared terrain target.
# No map dependencies, Qt, Android SDK, submodules or packaging.
# Uses the same zlib dependency as the production engine.
cmake_minimum_required(VERSION 3.20)
project(exploresense_portable_core LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 23)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

get_filename_component(REPO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../.." ABSOLUTE)
# Adapt only the upstream library-construction helper. Source list and
# floating-point settings come from the production terrain CMakeLists.
function(omim_add_library name)
  add_library(${name} STATIC ${ARGN})
  target_include_directories(${name} PUBLIC "${REPO_ROOT}/libs")
  if(MSVC)
    target_compile_options(${name} PRIVATE /W4 /WX)
  else()
    target_compile_options(${name} PRIVATE -Wall -Wextra -Wpedantic -Werror)
  endif()
endfunction()
find_package(ZLIB REQUIRED)
add_subdirectory("${REPO_ROOT}/libs/terrain" terrain)
add_subdirectory("${REPO_ROOT}/libs/instruments" instruments)
add_subdirectory("${REPO_ROOT}/libs/workspace" workspace)

enable_testing()
add_executable(terrain_core_tests "${REPO_ROOT}/tools/tests/exploresense_terrain_geometry_test.cpp")
target_link_libraries(terrain_core_tests PRIVATE terrain ZLIB::ZLIB)
set_target_properties(terrain_core_tests PROPERTIES UNITY_BUILD OFF)
if(MSVC)
  target_compile_options(terrain_core_tests PRIVATE /W4 /WX /fp:precise)
else()
  target_compile_options(terrain_core_tests PRIVATE -Wall -Wextra -Wpedantic -Werror -fno-fast-math)
endif()
add_test(NAME terrain_core_tests COMMAND terrain_core_tests)

add_executable(instrument_core_tests "${REPO_ROOT}/tools/tests/exploresense_instrument_test.cpp")
target_link_libraries(instrument_core_tests PRIVATE instruments)
set_target_properties(instrument_core_tests PROPERTIES UNITY_BUILD OFF)
if(MSVC)
  target_compile_options(instrument_core_tests PRIVATE /W4 /WX /fp:precise)
else()
  target_compile_options(instrument_core_tests PRIVATE -Wall -Wextra -Wpedantic -Werror -fno-fast-math)
endif()
add_test(NAME instrument_core_tests COMMAND instrument_core_tests)

# Compile the production scalar geometry kernel without the full map engine.
add_executable(geodesic_core_tests
  "${REPO_ROOT}/libs/geometry/oblate_spheroid_geodesic.cpp"
  "${REPO_ROOT}/tools/tests/exploresense_geodesic_test.cpp")
target_include_directories(geodesic_core_tests PRIVATE "${REPO_ROOT}/libs")
set_target_properties(geodesic_core_tests PROPERTIES UNITY_BUILD OFF)
if(MSVC)
  target_compile_options(geodesic_core_tests PRIVATE /W4 /WX /fp:precise)
else()
  target_compile_options(geodesic_core_tests PRIVATE -Wall -Wextra -Wpedantic -Werror -fno-fast-math)
endif()
add_test(NAME geodesic_core_tests COMMAND geodesic_core_tests)

add_executable(workspace_policy_tests "${REPO_ROOT}/tools/tests/exploresense_workspace_policy_test.cpp")
target_link_libraries(workspace_policy_tests PRIVATE workspace)
set_target_properties(workspace_policy_tests PROPERTIES UNITY_BUILD OFF)
if(MSVC)
  target_compile_options(workspace_policy_tests PRIVATE /W4 /WX)
else()
  target_compile_options(workspace_policy_tests PRIVATE -Wall -Wextra -Wpedantic -Werror)
endif()
add_test(NAME workspace_policy_tests COMMAND workspace_policy_tests)
