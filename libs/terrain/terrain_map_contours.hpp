// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_contour_lines.hpp"
#include "terrain/terrain_map_tiles.hpp"

namespace terrain
{
// Same interval throughout a zoom level for a given source, not a local
// per-tile choice: neighboring contour levels must always agree.
int MapContourInterval(int zoom, SurfaceInfo const & info);

struct MapContourRequest
{
  MapTileKey key;
  int cells = 128;  // 32, 64, 128 or 256; same grid at this zoom across neighbors.
  bool hachures = true;
  void Validate() const;
  ContourPoint NodeAt(int row,int column) const;
};

struct MapContourTile
{
  MapTileKey key;
  SurfaceInfo source;
  int intervalMeters, majorIntervalMeters;
  std::size_t validCells, missingCells;
  std::vector<ContourPath> paths;
  ContourMarks marks;
};

// Samples an immutable selected surface on a common XYZ boundary lattice,
// then reuses the existing triangle extraction and path stitching.
// Interpolated samples do not increase DEM information or accuracy.
// No cross-tile label placement or GPU work. Missing cells remain holes.
// All geometry is geographic, retains +180 at the projection edge.
MapContourTile CalculateMapContours(IElevationSurface const & surface,
    MapContourRequest const & request,std::stop_token stop = {});
}  // namespace terrain
