// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_surface.hpp"

#include <cstddef>
#include <cstdint>
#include <vector>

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
}  // namespace terrain
