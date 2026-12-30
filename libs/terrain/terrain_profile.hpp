// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_surface.hpp"

#include <vector>

namespace terrain
{
std::size_t constexpr kMaxProfileSamples = 20000;

struct ProfilePosition
{
  Point point;
  double distanceMeters;
};

struct ProfileSample
{
  Point point;
  double distanceMeters;
  Reading reading;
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

  bool IsComplete() const { return availableSamples == totalSamples; }
};

struct ProfileResult
{
  SurfaceInfo source;
  double requestedMaxStepMeters;
  std::vector<ProfileSample> samples;
  ProfileStatistics statistics;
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
}  // namespace terrain
