project(exploresense_hash)
omim_add_library(${PROJECT_NAME} sha256.hpp sha256.cpp)
set_target_properties(${PROJECT_NAME} PROPERTIES UNITY_BUILD OFF)
