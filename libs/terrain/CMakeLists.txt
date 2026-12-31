project(terrain)

set(SRC
  terrain_decimal.hpp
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
  terrain_raster.cpp
  terrain_raster.hpp
  terrain_map_tiles.cpp
  terrain_map_tiles.hpp
  terrain_contours.cpp
  terrain_contours.hpp
  terrain_contour_lines.cpp
  terrain_contour_lines.hpp
  terrain_map_contours.cpp
  terrain_map_contours.hpp
  terrain_height_codec.cpp
  terrain_height_codec.hpp
  terrain_height_block.cpp
  terrain_height_block.hpp
  terrain_block_file.cpp
  terrain_block_file.hpp
  terrain_block_cache.cpp
  terrain_block_cache.hpp
  terrain_io_adapters.hpp
  terrain_copernicus_record.hpp
  terrain_copernicus_record.cpp
  terrain_copernicus_catalog.hpp
  terrain_copernicus_catalog.cpp
  terrain_copernicus_surface.hpp
  terrain_copernicus_surface.cpp
  terrain_coverage.hpp
  terrain_coverage.cpp
  terrain_copernicus_import.hpp
  terrain_copernicus_import.cpp
  terrain_geoid.hpp
  terrain_geoid.cpp
  terrain_astronomy.hpp
  terrain_astronomy.cpp
  terrain_sha256.cpp
  terrain_sha256.hpp
)

omim_add_library(${PROJECT_NAME} ${SRC})
target_link_libraries(${PROJECT_NAME} PRIVATE ZLIB::ZLIB exploresense_hash)

# The terrain model uses NaN for unavailable samples and validates finite
# values. The repository-wide -ffast-math flag is not valid for this target.
if (MSVC)
  target_compile_options(${PROJECT_NAME} PRIVATE /fp:precise)
else()
  target_compile_options(${PROJECT_NAME} PRIVATE -fno-fast-math)
endif()
# Independent translation units have private helpers with common names.
set_target_properties(${PROJECT_NAME} PROPERTIES UNITY_BUILD OFF)
