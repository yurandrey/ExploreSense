// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_surface.hpp"

#include <array>
#include <optional>
#include <span>
#include <vector>
#include <cstdint>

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
// Compact immutable geographic derivative snapshot. No map projection,
// renderer, palette or lighting time in the sampling stage. Positions and
// samples retain input ordering; source metadata is stored once per batch.
enum class TerrainSampleSource : std::uint8_t { Unavailable=0, Primary=1, Fallback=2 };
// Height-only geographic snapshot. Unlike derivative stencils, fallback
// is chosen per individual point. Consumers must not infer a continuous
// single-source triangle or normal across a source boundary.
struct HeightFieldSample
{
  Point point;
  Reading reading;
  TerrainSampleSource source;
  std::optional<ReadingStatus> primaryMissing;
};
struct HeightField
{
  static constexpr std::size_t kMaxPoints=65536;
  SurfaceInfo primarySource;
  std::optional<SurfaceInfo> fallbackSource;
  std::vector<HeightFieldSample> samples;
};
// Explicit EGM2008 inputs; coarse source is optional. Missing heights
// stay NaN. No projection, implicit download or visual sea-level fill.
HeightField CalculateHeightField(IElevationSurface const & primary,
    std::span<Point const> points, IElevationSurface const * fallback=nullptr,
    std::stop_token stop = {});

struct TerrainFieldSample
{
  DerivativeStatus status;
  TerrainSampleSource source;
  double eastGradient, northGradient, slopeDegrees, aspectDegrees;
  double Hillshade(double azimuthDegrees,double elevationDegrees) const;
};

class TerrainField
{
public:
  static constexpr std::size_t kMaxPoints=65536;
  // Caller holds immutable dataset lease(s) through the whole calculation.
  // No reads for a missing coarse source; no fallback on corrupt data or
  // unsupported geometry. All-or-nothing result, including cancellation.
  static TerrainField Calculate(IElevationSurface const & primary,
      std::span<Point const> points, IElevationSurface const * fallback=nullptr,
      std::stop_token stop = {});
  SurfaceInfo const & PrimarySource() const { return m_primary; }
  std::optional<SurfaceInfo> const & FallbackSource() const { return m_fallback; }
  std::span<Point const> Points() const { return m_points; }
  std::span<TerrainFieldSample const> Samples() const { return m_samples; }
private:
  TerrainField(SurfaceInfo primary,std::optional<SurfaceInfo> fallback,
      std::vector<Point> points,std::vector<TerrainFieldSample> samples);
  SurfaceInfo m_primary;
  std::optional<SurfaceInfo> m_fallback;
  std::vector<Point> m_points;
  std::vector<TerrainFieldSample> m_samples;
};
}  // namespace terrain
