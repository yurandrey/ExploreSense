project(workspace)

omim_add_library(${PROJECT_NAME}
  resource_policy.hpp resource_policy.cpp
)
set_target_properties(${PROJECT_NAME} PROPERTIES UNITY_BUILD OFF)
