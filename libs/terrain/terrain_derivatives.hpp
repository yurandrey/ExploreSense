// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_surface.hpp"

#include <array>
#include <optional>

namespace terrain
{
enum class DerivativeStatus
{
  Available,
  NoData,
  NoTile,
  UnsupportedGeometry
};

struct DirectionalSlope
{
  double degrees;
  double percent;
};
// Signed local slope along a true-north azimuth (positive = ascent).
// The input is maximum slope percent and its uphill azimuth. NaN maximum
// represents unavailable terrain; flat terrain has undefined bearing.
// No DEM reads, valid after the original surface lease is closed.
DirectionalSlope CalculateDirectionalSlope(double maximumPercent,double uphillAzimuth,
                                           double travelAzimuth);

struct DerivativeResult
{
  SurfaceInfo source;
  DerivativeStatus status;
  double eastGradient;
  double northGradient;
  double slopeDegrees;
  double aspectDegrees;
  Spacing spacing;

  bool IsAvailable() const { return status == DerivativeStatus::Available; }
  double SlopePercent() const;
  // Steepest ascent, clockwise from true north. Undefined for flat/unknown.
  double UphillAzimuthDegrees() const;
  // Sun azimuth is clockwise from true north; elevation is above horizontal.
  // Returns local Lambertian intensity in [0,1], or NaN for unavailable terrain.
  double Hillshade(double azimuthDegrees, double elevationDegrees) const;
};

// Shared stencil evaluator for point derivatives and rolling-row rasters.
// Readings are ordered NW,N,NE,W,C,E,SW,S,SE. No source reads.
DerivativeResult EvaluateDerivatives(SurfaceInfo const & info, Spacing const & spacing,
    Point const & center, std::array<Reading, 9> const & readings);

// Local WGS84 3x3 stencil. All nine readings must be valid; no one-sided
// gradients or synthetic zero heights are permitted. Call off the UI thread.
DerivativeResult CalculateDerivatives(IElevationSurface const & surface, Point const & center,
                                       std::stop_token stop = {});
// Both inputs are immutable EGM2008 surfaces, ordered fine then coarse.
// Prefer one complete reading/stencil from fine, then try coarse only
// for explicit missing data/tiles. Never mask I/O errors or geometry
// errors. No mixed-resolution stencil or synthetic boundary gradient.
struct PreferredHeight
{
  SurfaceInfo source;
  Reading reading;
  bool coarse;
  std::optional<ReadingStatus> fineMissing;
};
struct PreferredDerivative
{
  DerivativeResult result;
  bool coarse;
  std::optional<DerivativeStatus> fineMissing;
};
PreferredHeight ReadPreferredHeight(IElevationSurface const & fine,IElevationSurface const & coarse,
    Point const & point,std::stop_token stop = {});
PreferredDerivative CalculatePreferredDerivatives(IElevationSurface const & fine,
    IElevationSurface const & coarse,Point const & point,std::stop_token stop = {});
}  // namespace terrain
