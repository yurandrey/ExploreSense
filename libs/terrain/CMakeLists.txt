project(terrain)

set(SRC
  terrain_geometry.cpp
  terrain_geometry.hpp
  terrain_grid.cpp
  terrain_grid.hpp
  terrain_surface.cpp
  terrain_surface.hpp
  terrain_derivatives.cpp
  terrain_derivatives.hpp
  terrain_profile.cpp
  terrain_profile.hpp
  terrain_visibility.cpp
  terrain_visibility.hpp
)

omim_add_library(${PROJECT_NAME} ${SRC})

# The terrain model uses NaN for unavailable samples and validates finite
# values. The repository-wide -ffast-math flag is not valid for this target.
if (NOT MSVC)
  target_compile_options(${PROJECT_NAME} PRIVATE -fno-fast-math)
endif()
