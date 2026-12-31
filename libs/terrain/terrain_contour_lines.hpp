// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_contours.hpp"

#include <span>

namespace terrain
{
inline constexpr std::size_t kMaxContourCandidates = 50000;

struct ContourStep
{
  ContourSegment segment;
  bool forward;
  ContourPoint From() const { return forward ? segment.from : segment.to; }
  ContourPoint To() const { return forward ? segment.to : segment.from; }
  friend bool operator==(ContourStep const &, ContourStep const &) = default;
};

struct ContourPath
{
  int elevationMeters;
  std::vector<ContourStep> steps;
  bool closed;
  friend bool operator==(ContourPath const &, ContourPath const &) = default;
};

struct ContourLabel
{
  int elevationMeters;
  ContourPoint point;
  double tangentDegrees;  // True north, modulo 180 degrees.
};

struct ContourMarks
{
  std::vector<ContourLabel> labels;
  std::vector<Hachure> hachures;
};

// Input must belong to one selected surface and contour interval. Exact
// endpoint matches only, no snapping across voids or the projection seam.
// Stop at branch vertices. Preserve original downhill direction even when
// the path is traversed backwards. Distinct altitude levels never connect.
std::vector<ContourPath> StitchContours(std::span<ContourSegment const> segments,
                                       std::stop_token stop = {});

// Metric-spaced candidates, not final screen-space placement. The existing
// map renderer is responsible for projection, style, clipping and collision.
ContourMarks PlaceContourMarks(std::span<ContourPath const> paths, int majorInterval,
    double labelSpacingMeters, double markSpacingMeters, double markLengthMeters,
    std::size_t limit = kMaxContourCandidates, std::stop_token stop = {});
// Closed geographic lattice, independent of map projection and zoom.
// Axes must be strictly north-to-south and west-to-east, respectively,
// with at most 513 nodes per axis and kMaxContourCells cells total.
// Split patches at the antimeridian; preserve both world-edge coordinates.
struct GeographicContours
{
  SurfaceInfo primarySource;
  std::optional<SurfaceInfo> fallbackSource;
  int intervalMeters;
  std::size_t primaryCells, fallbackCells, missingCells;
  // Keep paths from different DEM products separate even when endpoints
  // coincide. No artificial slopes or contour stitching across products.
  std::vector<ContourPath> primaryPaths, fallbackPaths;
};

GeographicContours CalculateGeographicContours(IElevationSurface const & primary,
    std::span<double const> latitudes, std::span<double const> longitudes,
    int intervalMeters, IElevationSurface const * fallback = nullptr,
    std::stop_token stop = {});
}  // namespace terrain
