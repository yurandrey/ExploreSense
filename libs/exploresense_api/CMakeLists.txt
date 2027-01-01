project(exploresense_api)
omim_add_library(${PROJECT_NAME}
  platform_api.hpp record_storage.hpp map_storage_journal.hpp sensor_api.hpp core_api.hpp pressure_runtime.hpp pressure_runtime.cpp
  measurement.hpp measurement.cpp source_selection.hpp
  capture_api.hpp measurement_replay.hpp measurement_replay.cpp
  capture_codec.hpp capture_codec.cpp
  capture_journal.hpp capture_journal.cpp
  capture_controller.hpp capture_controller.cpp
  replay_controller.hpp replay_controller.cpp
  reference_network.hpp reference_network.cpp
  resource_package.hpp resource_package.cpp
  resource_zip.hpp resource_zip.cpp
  task_api.hpp task_coordinator.hpp task_coordinator.cpp
)
target_link_libraries(${PROJECT_NAME} PRIVATE instruments exploresense_hash ZLIB::ZLIB)
set_target_properties(${PROJECT_NAME} PROPERTIES UNITY_BUILD OFF)
if(MSVC)
  target_compile_options(${PROJECT_NAME} PRIVATE /fp:precise)
else()
  target_compile_options(${PROJECT_NAME} PRIVATE -fno-fast-math)
endif()
