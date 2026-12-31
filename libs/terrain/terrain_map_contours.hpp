// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_contour_lines.hpp"
#include "terrain/terrain_map_tiles.hpp"
#include <functional>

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
  int intervalMeters = 0;  // 0 = automatic; explicit 5/10/20/25/50/100/200.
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
  std::optional<SurfaceInfo> fallbackSource = {};
  std::size_t fallbackCells = 0;
};

// Samples an immutable selected surface on a common XYZ boundary lattice,
// then reuses the existing triangle extraction and path stitching.
// Interpolated samples do not increase DEM information or accuracy.
// No cross-tile label placement or GPU work. Missing cells remain holes.
// All geometry is geographic, retains +180 at the projection edge.
MapContourTile CalculateMapContours(IElevationSurface const & surface,
    MapContourRequest const & request,std::stop_token stop = {});
// Choose one complete source per closed cell, not per height sample.
// Separate extraction/stitching; no interpolation across product offsets.
MapContourTile CalculatePreferredMapContours(IElevationSurface const & fine,
    IElevationSurface const & coarse,MapContourRequest const & request,std::stop_token stop = {});
// Renderer-neutral projected line and label payload. Coordinates are in
// Mercator degrees, x east/y north, preserving the two world edges.
struct MapContourPoint
{
  double x,y;
  auto operator<=>(MapContourPoint const &) const = default;
};
struct MapContourStroke
{
  enum class Kind { Minor, Major, Hachure };
  MapContourPoint from,to;
  int elevationMeters;
  Kind kind;
  friend bool operator==(MapContourStroke const &,MapContourStroke const &) = default;
};
struct MapContourLabel
{
  MapContourPoint position;
  int elevationMeters;
  double tangentDegrees;
  friend bool operator==(MapContourLabel const &,MapContourLabel const &) = default;
};
struct MapContourFrame
{
  int zoom,intervalMeters,majorIntervalMeters;
  std::vector<MapContourStroke> strokes;
  std::vector<MapContourLabel> labels;
  bool operator==(MapContourFrame const &) const = default;
  void Validate() const;
};

// Combine one generation's visible tiles. Caller must hold a stable
// source/content revision; metadata alone cannot identify mutations.
// Exact duplicate segments are emitted once, independent of input order.
// A bounded projected anchor-distance filter thins labels across tile
// boundaries. Final rotated text collision against other map objects is
// the renderer's responsibility. No geographic snapping or void bridging.
MapContourFrame BuildMapContourFrame(std::span<MapContourTile const> tiles,
    double labelSpacingProjectedDegrees,std::stop_token stop = {});
// Screen-space collision pass, with existing map labels always winning.
// Rectangles include actual glyph bounds and caller-selected padding.
struct ContourScreenRect
{
  double left,top,right,bottom;
};
inline constexpr std::size_t kMaxDisplayedContourLabels=128;
inline constexpr std::size_t kMaxContourLabelObstacles=4096;
// Ordered candidates; reject offscreen/invalid/overlapping rectangles.
// If obstacle inventory is invalid or too large, suppress all labels.
std::vector<std::size_t> PlaceContourScreenLabels(ContourScreenRect viewport,
    std::span<ContourScreenRect const> candidates,std::span<ContourScreenRect const> obstacles);
// Group by projected midpoint tile, then split into bounded local batches.
// Indices refer to the immutable frame, with no geometry copies. Using a
// local tile center avoids loss of float precision at detailed zooms.
struct MapContourDrawBatch
{
  MapTileKey key;
  std::vector<std::size_t> indices;
};
std::vector<MapContourDrawBatch> BatchMapContourStrokes(MapContourFrame const & frame,
    std::stop_token stop = {});
// One immutable viewport, bounded aggregate geometry. Checkpoint is an
// owner-provided cancellation check, called between whole tile operations.
MapContourFrame CalculateMapContourViewport(IElevationSurface const & surface,
    std::span<MapTileKey const> keys,int cells,int interval,bool hachures,
    std::function<void()> const & checkpoint = {});
MapContourFrame CalculatePreferredMapContourViewport(IElevationSurface const & fine,
    IElevationSurface const & coarse,std::span<MapTileKey const> keys,int cells,int interval,bool hachures,
    std::function<void()> const & checkpoint = {});
// Versioned, bounded value packet for platform bridges. Integral fields
// must be exact; coordinates retain double precision. No persistent format.
std::vector<double> EncodeMapContourFrame(MapContourFrame const & frame);
MapContourFrame DecodeMapContourFrame(std::span<double const> packet);
inline constexpr std::size_t kMaxContourPacket = 6+6*kMaxContourSegments+4*kMaxContourCandidates;
}  // namespace terrain
