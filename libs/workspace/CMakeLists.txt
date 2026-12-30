project(workspace)

omim_add_library(${PROJECT_NAME}
  resource_policy.hpp resource_policy.cpp
  revision.hpp revision.cpp
)
target_link_libraries(${PROJECT_NAME} PRIVATE exploresense_hash)
set_target_properties(${PROJECT_NAME} PROPERTIES UNITY_BUILD OFF)
