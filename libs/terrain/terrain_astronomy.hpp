// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_visibility.hpp"

#include <optional>

namespace terrain::astronomy
{
// Approximate offline 20th/21st-century ephemeris. UTC milliseconds;
// civil day boundaries and clock/time-zone lookup belong to the caller.
inline constexpr std::int64_t kMinUtcMs=-2209161600000LL;
inline constexpr std::int64_t kMaxUtcMs=4134758400000LL;
inline constexpr double kSunHorizon = -0.833;
inline constexpr double kMoonHorizon = -0.833;
enum class Body { Sun, Moon, Polaris };
enum class State { Above, Below, Unknown };

struct Horizontal
{
  double azimuthDeg, altitudeDeg; // True north clockwise; geometric altitude.
};
struct LunarPhase
{
  int sector; // Nearest 45-degree phase sector, not exact phase instant.
  double illuminated;
};
struct Shadow
{
  double lengthM, azimuthDeg, northRelativeDeg;
};
struct Crossing
{
  std::int64_t utcMs;
  bool rising;
  double azimuthDeg;
};
struct DayEvents
{
  std::vector<Crossing> events;
  std::optional<std::int64_t> aboveMs; // Undefined if any evaluation unknown.
  std::size_t unknownEvaluations;
  bool Complete() const { return unknownEvaluations == 0; }
};
struct Current
{
  Horizontal position;
  State visibility;
};

Horizontal Position(Body body, double latitude, double longitude, std::int64_t utcMs);
LunarPhase Phase(std::int64_t utcMs);
std::optional<Shadow> CalculateShadow(Horizontal const & sun, double heightM);

// Five-minute brackets for ordinary events; one minute for terrain events.
// Crossings refined to <=1 second, no event at the exclusive right endpoint.
// Grazing events between samples may be missed; terrain uses sampled skyline
// and fixed upper-limb/refraction approximation, not cloud visibility.
DayEvents Events(Body body, double latitude, double longitude, std::int64_t start,
                 std::int64_t end, double horizonDeg, std::stop_token stop = {});
DayEvents TerrainEvents(HorizonResult const & horizon, std::int64_t start,
                        std::int64_t end, std::stop_token stop = {});
Current OrdinaryCurrent(Point const & point, std::int64_t utcMs);
Current TerrainCurrent(HorizonResult const & horizon, std::int64_t utcMs);

// Unknown heading uses north-up; unknown direction stays NaN.
double ScreenBearing(double bearing, double trueHeading);

struct SolarBeam
{
  Horizontal sun;
  ShadowRayResult terrain;
};
// Uses the same geometric solar ephemeris as raster illumination, not the
// approximate upper-limb/refraction convention of sunrise/sunset events.
SolarBeam CalculateSolarBeam(IElevationSurface const & surface, Point const & point,
    double observerOffsetMeters, std::int64_t utcMs, ShadowRaySettings const & settings,
    std::stop_token stop = {});
// Geographic direct-beam field at one UTC instant, independent of raster,
// projection and graphics. Compact samples share source/settings metadata.
// Lit means no sampled obstruction within the finite ray radius, not an
// irradiance prediction. The result is discrete, not a continuous shadow map.
inline constexpr std::size_t kMaxSolarFieldPoints=65536;
inline constexpr std::size_t kMaxSolarFieldReads=1000000;
struct SolarFieldSample
{
  Point point;
  Horizontal sun;
  BeamState state;
  Reading ground;
  double firstObstructionMeters;
  std::size_t availableSamples, missingTileSamples, voidSamples, elevationReads;
  // Exact-pole daytime bearings and undefined non-zenith daytime azimuths
  // cannot use the current spherical ray kernel. Distinguish from DEM gaps.
  bool unsupportedGeometry;
};
struct SolarFieldResult
{
  SurfaceInfo source;
  std::int64_t utcMs;
  double observerOffsetMeters;
  ShadowRaySettings settings;
  std::vector<SolarFieldSample> samples;
  std::size_t elevationReads;
};
// Validate and budget the worst-case reads for every supported daylight ray
// before reading any elevations; night and unsupported geometry need none.
// maxReads may be zero for a night-only batch. No partial publication on
// failure/cancellation. One immutable source lease for the whole operation.
SolarFieldResult CalculateSolarField(IElevationSurface const & surface,
    std::span<Point const> points,double observerOffsetMeters,std::int64_t utcMs,
    ShadowRaySettings const & settings,std::size_t maxReads=kMaxSolarFieldReads,
    std::stop_token stop = {});
}  // namespace terrain::astronomy
