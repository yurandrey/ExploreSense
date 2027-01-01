// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_surface.hpp"

#include <cstddef>
#include <cstdint>
#include <vector>
#include <span>
#include <optional>

namespace terrain
{
double constexpr kMaxVisibilityDistanceMeters = 500000.0;
double constexpr kMaxObserverOffsetMeters = 100000.0;
std::size_t constexpr kMaxVisibilitySamples = 20000;

// Status values intentionally match the stable Java result ordering.
enum class VisibilityStatus : std::uint8_t
{
  Visible = 0,
  Blocked = 1,
  Unknown = 2
};

struct VisibilitySettings
{
  double maxStepMeters;
  std::size_t sampleLimit;
  double radiusFactor;

  VisibilitySettings(double maxStepMeters, std::size_t sampleLimit, double radiusFactor);
  void Validate() const;
};

// Shared exact sampling policy for the calculation and its offline
// acquisition review. The caller supplies the same shortest-arc distance.
std::size_t VisibilityIntervals(double distanceMeters,VisibilitySettings const & settings);

struct VisibilitySample
{
  Point point;
  double distanceMeters;
  Reading ground;
  double rayHeightMeters;
  double clearanceMeters;
};

struct VisibilityResult
{
  SurfaceInfo source;
  VisibilitySettings settings;
  double observerOffsetMeters;
  double targetOffsetMeters;
  double distanceMeters;
  VisibilityStatus status;
  std::vector<VisibilitySample> samples;
  std::size_t missingTileSamples;
  std::size_t voidSamples;
  int lowestClearanceIndex;

  double MinimumInteriorClearanceMeters() const;
  bool KnownObstruction() const;
};

// Renderer-neutral explanation of the sampled sightline. A run is the
// extent of consecutive sampled points, NOT a surveyed obstacle polygon.
// Single-point runs must be drawn as markers. Do not bridge missing data
// or infer the transverse width or the type of DSM objects.
struct SightlineRun
{
  std::size_t firstIndex,lastIndex;
  Point firstPoint,lastPoint;
  double firstDistanceMeters,lastDistanceMeters;
};
struct SightlineObstruction
{
  SightlineRun run;
  std::size_t minimumClearanceIndex;
  double minimumClearanceMeters;
};
enum class SightlineConclusion { Visible, Blocked, Unknown, BlockedWithGaps };
struct SightlineExplanation
{
  SightlineConclusion conclusion;
  std::vector<SightlineObstruction> obstructions;
  std::vector<SightlineRun> unknownRuns;
  std::optional<std::size_t> firstObstructionIndex,criticalObstructionIndex;
};
// No DEM I/O. Preserve existing conservative VisibilityResult::status
// for legacy consumers; a known interior blocker with defined ray is
// conclusive even if other samples are missing.
SightlineExplanation ExplainSightline(VisibilityResult const & result,std::stop_token stop = {});

void RequireObserverOffset(double offsetMeters);
Reading ReadTerrain(IElevationSurface const & surface, Point const & point, std::stop_token stop = {});
double RayHeight(double distanceMeters, double fraction, double observerHeightMeters,
                 double targetHeightMeters, double effectiveRadiusMeters);
double ApparentSlope(double distanceMeters, double observerHeightMeters, double terrainHeightMeters,
                     double effectiveRadiusMeters);
VisibilityResult CalculateVisibility(IElevationSurface const & surface, Point const & observer,
    Point const & target, double observerOffsetMeters, double targetOffsetMeters,
    VisibilitySettings const & settings, std::stop_token stop = {});

struct ViewshedSettings
{
  double radiusMeters;
  std::size_t bearings;
  std::size_t rings;
  double radiusFactor;

  ViewshedSettings(double radiusMeters, std::size_t bearings, std::size_t rings, double radiusFactor);
  void Validate() const;
  double RadialSpacingMeters() const;
  double AngularSpacingDegrees() const;
  std::size_t MaximumReads() const;
};

struct ViewshedResult
{
  SurfaceInfo source;
  Point observer;
  Reading observerGround;
  ViewshedSettings settings;
  double observerOffsetMeters;
  double targetOffsetMeters;
  std::vector<std::uint8_t> cells;
  std::size_t elevationReads;

  double BearingDegrees(std::size_t bearing) const;
  double DistanceMeters(std::size_t ring) const;
  Point PointAt(std::size_t bearing, std::size_t ring) const;
  VisibilityStatus StatusAt(std::size_t bearing, std::size_t ring) const;
  bool KnownObstructionAt(std::size_t bearing, std::size_t ring) const;
  std::size_t Count(VisibilityStatus status) const;
};

ViewshedResult CalculateViewshed(IElevationSurface const & surface, Point const & observer,
    double observerOffsetMeters, double targetOffsetMeters, ViewshedSettings const & settings,
    std::stop_token stop = {});

// A categorical geographic field over the immutable sampled polar result.
// Independent of map projection, camera, renderer, palette and DEM I/O.
// Nearest sampled cell, NOT a new LOS calculation at every queried point.
enum class ViewshedFieldState : std::uint8_t { Outside, Visible, Blocked, Unknown };
class ViewshedField
{
public:
  static constexpr std::size_t kMaxBatchPoints = 65536;
  explicit ViewshedField(ViewshedResult result);
  // Snapshot-only input; analytical provenance remains with its owner.
  ViewshedField(Point observer, ViewshedSettings settings, bool observerAvailable,
                std::vector<std::uint8_t> cells);
  ViewshedFieldState Classify(Point const & point) const;
  // One state per input point in order. No partial result on cancellation.
  std::vector<ViewshedFieldState> ClassifyBatch(std::span<Point const> points,
                                              std::stop_token stop = {}) const;
private:
  Point m_observer;
  ViewshedSettings m_settings;
  bool m_observerAvailable;
  std::vector<std::uint8_t> m_cells;
};

enum class HorizonCoverage : std::uint8_t
{
  Complete,
  Partial,
  Unknown
};

struct HorizonDirection
{
  double bearingDegrees;
  HorizonCoverage coverage;
  double highestKnownDegrees;
  double obstructionDistanceMeters;
  std::size_t availableSamples;
  std::size_t missingTileSamples;
  std::size_t voidSamples;
};

struct HorizonResult
{
  SurfaceInfo source;
  Point observer;
  Reading observerGround;
  double observerOffsetMeters;
  ViewshedSettings settings;
  std::vector<HorizonDirection> directions;
  std::size_t elevationReads;

  // Linear angular interpolation between adjacent COMPLETE bearings only.
  // No extrapolation across gaps; 360 degrees is the north seam.
  double AngleAt(double bearingDegrees) const;
};

HorizonResult CalculateHorizon(IElevationSurface const & surface, Point const & observer,
    double observerOffsetMeters, ViewshedSettings const & settings, std::stop_token stop = {});

// A direct beam is geometrically blocked by the terrain along its bearing.
// Lit means no obstruction was sampled within the requested finite radius,
// not a guarantee of sunlight. No clouds, refraction or local incidence.
enum class BeamState { Lit, Shadow, Night, Unknown };
struct ShadowRaySettings
{
  double radiusMeters;
  double maxStepMeters;
  std::size_t sampleLimit = kMaxVisibilitySamples; // Includes observer.
  std::size_t Intervals() const;
};
struct ShadowRayResult
{
  SurfaceInfo source;
  BeamState state;
  Reading ground;
  double firstObstructionMeters; // NaN if none found.
  std::size_t availableSamples, missingTileSamples, voidSamples; // Exclude observer.
  std::size_t elevationReads;
};
// A known blocker proves shadow even if other samples are missing. Without
// a blocker any missing sample makes the result unknown. The beam angle is
// geometric (degrees); azimuth is clockwise from true north, and may be
// NaN only when the direction is irrelevant (night or exact zenith).
ShadowRayResult CalculateShadowRay(IElevationSurface const & surface, Point const & observer,
    double observerOffsetMeters, double azimuthDegrees, double altitudeDegrees,
    ShadowRaySettings const & settings, std::stop_token stop = {});
}  // namespace terrain
