project(kml_tests)

set(SRC
  color_parser_tests.cpp
  gpx_tests.cpp
  minzoom_quadtree_tests.cpp
  serdes_tests.cpp
  tests_data.hpp
)

omim_add_test(${PROJECT_NAME} ${SRC})

if (NOT MSVC)
  target_compile_options(${PROJECT_NAME} PRIVATE -fno-fast-math)
endif()

target_link_libraries(${PROJECT_NAME}
  PRIVATE
    base
    coding
    geometry
    i18n
    indexer
    kml
    map
    platform
)
