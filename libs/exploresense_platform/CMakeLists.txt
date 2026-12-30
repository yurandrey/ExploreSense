project(exploresense_platform)
omim_add_library(${PROJECT_NAME} file_record_storage.hpp file_record_storage.cpp)
target_link_libraries(${PROJECT_NAME} PRIVATE exploresense_hash)
set_target_properties(${PROJECT_NAME} PROPERTIES UNITY_BUILD OFF)
