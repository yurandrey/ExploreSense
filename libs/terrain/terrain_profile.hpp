// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_surface.hpp"

#include <vector>
#include <optional>
#include <functional>

namespace terrain
{
std::size_t constexpr kMaxProfileSamples = 20000;

struct ProfilePosition
{
  Point point;
  double distanceMeters;
};

enum class ProfileSource { Unavailable, Primary, Fallback };

struct ProfileSample
{
  Point point;
  double distanceMeters;
  Reading reading;
  ProfileSource source = ProfileSource::Primary;
};

struct ProfileStatistics
{
  double distanceMeters;
  double sampledKnownDistanceMeters;
  std::size_t availableSamples;
  std::size_t totalSamples;
  double minimumMeters;
  double maximumMeters;
  double knownAscentMeters;
  double knownDescentMeters;

  std::size_t fallbackSamples = 0;
  std::size_t sourceTransitions = 0;
  double transitionDistanceMeters = 0.0;

  // Complete sample coverage does not guarantee a continuous profile.
  bool IsComplete() const { return availableSamples == totalSamples; }
  bool IsContinuous() const { return IsComplete() && sourceTransitions == 0; }
};

struct ProfileResult
{
  SurfaceInfo source;
  double requestedMaxStepMeters;
  std::vector<ProfileSample> samples;
  ProfileStatistics statistics;
  std::optional<SurfaceInfo> fallbackSource = {};
};

// Exact horizontal sample plan, independent of elevation source or I/O.
// Includes the first point and each nonduplicate vertex. Rejects excessive
// work before any elevation lookup instead of silently reducing density.
std::vector<ProfilePosition> SampleProfileGeometry(std::vector<Point> const & vertices,
    double maxStepMeters, std::size_t sampleLimit = kMaxProfileSamples,
    std::stop_token stop = {});

// No partial result is returned on cancellation, source change or read error.
ProfileResult CalculateProfile(IElevationSurface const & surface, std::vector<Point> const & vertices,
    double maxStepMeters, std::size_t sampleLimit = kMaxProfileSamples,
    std::stop_token stop = {});
// Sample one common route plan, prefer fine heights at each position.
// Retain exact source provenance; never connect different sources in
// ascent/descent or known-distance statistics. No vertical offset fitting.
ProfileResult CalculatePreferredProfile(IElevationSurface const & fine,IElevationSurface const & coarse,
    std::vector<Point> const & vertices,double maxStepMeters,
    std::size_t sampleLimit = kMaxProfileSamples,std::stop_token stop = {},
    std::function<void()> const & checkpoint = {});
}  // namespace terrain
