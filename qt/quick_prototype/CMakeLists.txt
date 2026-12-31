# SPDX-License-Identifier: GPL-3.0-or-later
cmake_minimum_required(VERSION 3.22)
if(CMAKE_SOURCE_DIR STREQUAL CMAKE_CURRENT_SOURCE_DIR)
  project(ExploreSenseQuickPrototype LANGUAGES CXX)
  set(CMAKE_CXX_STANDARD 23)
  set(CMAKE_CXX_STANDARD_REQUIRED ON)
endif()
find_package(Qt6 6.4 REQUIRED COMPONENTS Core Gui Quick Qml OpenGL QuickControls2)
qt_add_executable(exploresense_quick_prototype
  MANUAL_FINALIZATION
  main.cpp map_item.cpp map_item.hpp frame_source.cpp frame_source.hpp
  qt_host_task_loop.cpp qt_host_task_loop.hpp host_smoke.cpp)
set_target_properties(exploresense_quick_prototype PROPERTIES AUTOMOC ON)
target_include_directories(exploresense_quick_prototype PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../../libs")
target_link_libraries(exploresense_quick_prototype PRIVATE
  Qt6::Core Qt6::Gui Qt6::Quick Qt6::Qml Qt6::OpenGL Qt6::QuickControls2)
qt_add_resources(exploresense_quick_prototype "quick_prototype_qml"
  PREFIX "/" FILES Main.qml)
if(EXPLORESENSE_QUICK_DRAPE_PROTOTYPE AND TARGET map)
  target_sources(exploresense_quick_prototype PRIVATE
    drape_source.cpp
    ../qt_common/qtoglcontext.cpp
    ../qt_common/qtoglcontextfactory.cpp)
  target_include_directories(exploresense_quick_prototype PRIVATE
    ${CMAKE_SOURCE_DIR} ${CMAKE_SOURCE_DIR}/libs)
  target_compile_definitions(exploresense_quick_prototype PRIVATE ES_QUICK_DRAPE=1)
  target_link_libraries(exploresense_quick_prototype PRIVATE map drape_frontend drape platform)
endif()

# The fixture is an isolated package. Use the selected Qt SDK's own manifest
# template to retain version-specific QtActivity metadata, but opt out of
# automatically injected permissions. Audit the final merged APK in CI.
if(ANDROID)
  if(NOT EXISTS "${ES_ANDROID_MANIFEST_TEMPLATE}")
    message(FATAL_ERROR "Set ES_ANDROID_MANIFEST_TEMPLATE to the Qt SDK AndroidManifest.xml template")
  endif()
  file(READ "${ES_ANDROID_MANIFEST_TEMPLATE}" manifest)
  string(REGEX REPLACE "<!--[ \t\r\n]*%%INSERT_PERMISSIONS[ \t\r\n]*-->" "" manifest "${manifest}")
  string(REGEX REPLACE "<uses-permission[^>]*(/>|>[^<]*</uses-permission>)" "" manifest "${manifest}")
  if(manifest MATCHES "INSERT_PERMISSIONS|<uses-permission")
    message(FATAL_ERROR "Unexpected permissions in Qt manifest template")
  endif()
  set(package_dir "${CMAKE_CURRENT_BINARY_DIR}/fixture-android-package")
  file(MAKE_DIRECTORY "${package_dir}")
  file(WRITE "${package_dir}/AndroidManifest.xml" "${manifest}")
  set_target_properties(exploresense_quick_prototype PROPERTIES
    QT_ANDROID_PACKAGE_SOURCE_DIR "${package_dir}"
    QT_ANDROID_PACKAGE_NAME "org.exploresense.quickprototype"
    QT_ANDROID_APP_NAME "ExploreSense Quick Test"
    QT_ANDROID_MIN_SDK_VERSION 28
    QT_ANDROID_TARGET_SDK_VERSION 36
    QT_ANDROID_COMPILE_SDK_VERSION "android-36"
    QT_ANDROID_SDK_BUILD_TOOLS_REVISION "36.0.0"
    QT_QML_ROOT_PATH "${CMAKE_CURRENT_SOURCE_DIR}")
endif()
qt_finalize_target(exploresense_quick_prototype)
