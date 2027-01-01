project(storage_tests)

set(SRC
  countries_tests.cpp
  country_info_getter_tests.cpp
  country_name_getter_tests.cpp
  downloader_tests.cpp
  fake_map_files_downloader.cpp
  fake_map_files_downloader.hpp
  helpers.cpp
  helpers.hpp
  simple_tree_test.cpp
  storage_tests.cpp
  task_runner.cpp
  task_runner.hpp
  test_map_files_downloader.cpp
  test_map_files_downloader.hpp
)

omim_add_test(${PROJECT_NAME} ${SRC} REQUIRE_QT REQUIRE_SERVER)

target_link_libraries(${PROJECT_NAME}
  PUBLIC
    base
    coding
    geometry
    platform
    storage
  PRIVATE
    generator_tests_support
    indexer
    platform_tests_support
)

# Small offline resource integration suite, no test HTTP server or generator fixtures.
omim_add_test(exploresense_resource_storage_tests resource_archive_tests.cpp
  test_map_files_downloader.cpp test_map_files_downloader.hpp REQUIRE_QT)
target_link_libraries(exploresense_resource_storage_tests PRIVATE storage platform_tests_support
  exploresense_platform exploresense_api terrain coding indexer)
