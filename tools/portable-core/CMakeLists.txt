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
