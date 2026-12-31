# SPDX-License-Identifier: GPL-3.0-or-later
# Strict native link only. This is not a Qt Android application target.
if(NOT PLATFORM_ANDROID OR NOT EXPLORESENSE_QUICK_ANDROID_LINK_PROBE)
  message(FATAL_ERROR "Android native link probe must be explicitly selected at root")
endif()

add_library(exploresense_quick_android_native SHARED
  ../map_item.cpp ../map_item.hpp
  ../frame_source.cpp ../frame_source.hpp
  ../drape_source.cpp
  ../qt_host_task_loop.cpp ../qt_host_task_loop.hpp
  ../../qt_common/qtoglcontext.cpp
  ../../qt_common/qtoglcontextfactory.cpp)
set_target_properties(exploresense_quick_android_native PROPERTIES AUTOMOC ON)
target_compile_definitions(exploresense_quick_android_native PRIVATE ES_QUICK_DRAPE=1)
target_include_directories(exploresense_quick_android_native PRIVATE
  ${CMAKE_SOURCE_DIR} ${CMAKE_SOURCE_DIR}/libs)
target_link_libraries(exploresense_quick_android_native PRIVATE
  map drape_frontend drape platform
  Qt6::Core Qt6::Gui Qt6::Quick Qt6::Qml Qt6::OpenGL
  log android EGL GLESv3 atomic z)
# Retain all objects that are actually linked and reject unresolved symbols.
# This is not a dummy main() that allows the map to be garbage collected.
target_link_options(exploresense_quick_android_native PRIVATE
  LINKER:--no-undefined LINKER:--no-gc-sections)

option(EXPLORESENSE_QUICK_ANDROID_MAP_APK "Package the isolated Android Drape application" OFF)
if(EXPLORESENSE_QUICK_ANDROID_MAP_APK)
  set(EXPLORESENSE_QUICK_DRAPE_PROTOTYPE ON)
  add_subdirectory(.. app)
endif()
