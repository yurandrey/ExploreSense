// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_surface.hpp"

#include <optional>
#include <functional>
#include <vector>

namespace terrain
{
inline constexpr std::size_t kMaxContourCells = 262144;
inline constexpr std::size_t kMaxContourSegments = 200000;

// Closed tile coordinates: unlike geographic Point, retain +180 to keep
// opposite projection edges separate. Exact shared nodes must match.
struct ContourPoint
{
  double latitude;
  double longitude;
  friend bool operator==(ContourPoint const &, ContourPoint const &) = default;
};

struct ContourSegment
{
  int elevationMeters;
  ContourPoint from;
  ContourPoint to;
  bool hachureEligible;
  friend bool operator==(ContourSegment const &, ContourSegment const &) = default;
};

struct Hachure
{
  ContourPoint from;
  ContourPoint to;
};

struct ContourResult
{
  Datum datum;
  int intervalMeters;
  std::size_t validCells;
  std::size_t missingCells;
  std::vector<ContourSegment> segments;
};

// Split each valid cell NW--SE and intersect its two planar triangles.
// Cell ranges are half-open. Lower terrain is on the right of oriented
// segments; exact-level ambiguous edges have no hachures. No partial result
// on cancellation, invalid source geometry, read failure or segment limit.
ContourResult ExtractContours(IRegularNodeGrid const & grid,
    std::size_t rowStart, std::size_t rowEnd, std::size_t colStart, std::size_t colEnd,
    int interval, std::size_t segmentLimit = kMaxContourSegments, std::stop_token stop = {},
    std::function<bool(std::size_t,std::size_t)> const & includeCell = {});

// Local WGS84 downhill mark at an interior fraction of the original
// directed segment. Projection, spacing and collision policy are external.
std::optional<Hachure> ContourHachureAt(ContourSegment const & segment,
                                      double fraction, double lengthMeters);
}  // namespace terrain
