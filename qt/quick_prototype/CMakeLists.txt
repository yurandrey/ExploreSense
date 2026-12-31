# SPDX-License-Identifier: GPL-3.0-or-later
cmake_minimum_required(VERSION 3.22)
if(CMAKE_SOURCE_DIR STREQUAL CMAKE_CURRENT_SOURCE_DIR)
  project(ExploreSenseQuickPrototype LANGUAGES CXX)
  set(CMAKE_CXX_STANDARD 23)
  set(CMAKE_CXX_STANDARD_REQUIRED ON)
endif()
find_package(Qt6 6.4 REQUIRED COMPONENTS Core Gui Quick Qml OpenGL QuickControls2)
qt_add_executable(exploresense_quick_prototype
  main.cpp map_item.cpp map_item.hpp frame_source.cpp frame_source.hpp)
set_target_properties(exploresense_quick_prototype PROPERTIES AUTOMOC ON)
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
