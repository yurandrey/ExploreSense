// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_profile.hpp"
#include "terrain/terrain_derivatives.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <stdexcept>
#include <utility>

namespace terrain
{
namespace
{
struct Segment
{
  Arc arc;
  std::size_t intervals;
};

ProfileStatistics CalculateStatistics(std::vector<ProfileSample> const & samples)
{
  double min = std::numeric_limits<double>::infinity();
  double max = -std::numeric_limits<double>::infinity();
  double ascent = 0.0;
  double descent = 0.0;
  double knownDistance = 0.0;
  std::size_t known = 0, fallback = 0, transitions = 0;
  double transitionDistance = 0.0;
  ProfileSample const * previous = nullptr;

  for (auto const & sample : samples)
  {
    if (sample.reading.IsAvailable())
    {
      ++known;
      if(sample.source==ProfileSource::Fallback) ++fallback;
      double const height = sample.reading.heightMeters;
      min = std::min(min, height);
      max = std::max(max, height);
      if (previous != nullptr && previous->reading.IsAvailable())
      {
        double const distance=sample.distanceMeters-previous->distanceMeters;
        if(previous->source==sample.source)
        {
          double const delta = height - previous->reading.heightMeters;
          ascent += std::max(0.0, delta);
          descent += std::max(0.0, -delta);
          knownDistance += distance;
        }
        else
        {
          ++transitions;
          transitionDistance+=distance;
        }
      }
    }
    // Never bridge a missing sample with an invented height difference.
    previous = &sample;
  }

  if (!std::isfinite(ascent) || !std::isfinite(descent) || !std::isfinite(knownDistance) || !std::isfinite(transitionDistance))
    throw std::runtime_error("Terrain elevation statistics overflow");
  if (known == 0)
    min = max = std::numeric_limits<double>::quiet_NaN();
  // Without a known interval, ascent/descent are undefined rather than zero.
  if (known == 0 || (knownDistance == 0.0 && samples.size() > 1))
    ascent = descent = std::numeric_limits<double>::quiet_NaN();

  return {samples.back().distanceMeters, knownDistance, known, samples.size(), min, max, ascent, descent,
          fallback,transitions,transitionDistance};
}
}  // namespace

std::vector<ProfilePosition> SampleProfileGeometry(std::vector<Point> const & vertices,
    double maxStepMeters, std::size_t sampleLimit, std::stop_token stop)
{
  if (vertices.empty() || !(maxStepMeters > 0.0) || !std::isfinite(maxStepMeters) ||
      sampleLimit < 1 || sampleLimit > kMaxProfileSamples || vertices.size() > kMaxProfileSamples)
    throw std::invalid_argument("Invalid terrain profile request");

  CheckCancelled(stop);
  std::vector<Segment> segments;
  segments.reserve(vertices.size() - 1);
  std::size_t count = 1;
  Point const * previous = &vertices.front();
  for (std::size_t i = 1; i < vertices.size(); ++i)
  {
    CheckCancelled(stop);
    Arc arc(*previous, vertices[i]);
    previous = &vertices[i];
    double const length = arc.DistanceMeters();
    if (length == 0.0)
      continue;
    double const intervalsDouble = std::max(1.0, std::ceil(length / maxStepMeters));
    if (!std::isfinite(intervalsDouble) || intervalsDouble > static_cast<double>(sampleLimit - count))
      throw std::invalid_argument("Terrain profile exceeds sample limit");
    auto const intervals = static_cast<std::size_t>(intervalsDouble);
    count += intervals;
    segments.push_back({std::move(arc), intervals});
  }

  std::vector<ProfilePosition> result;
  result.reserve(count);
  result.push_back({vertices.front(), 0.0});
  double distance = 0.0;
  for (auto const & segment : segments)
  {
    double const length = segment.arc.DistanceMeters();
    for (std::size_t i = 1; i <= segment.intervals; ++i)
    {
      CheckCancelled(stop);
      double const fraction = static_cast<double>(i) / static_cast<double>(segment.intervals);
      result.push_back({segment.arc.At(fraction), distance + length * fraction});
    }
    distance += length;
  }
  CheckCancelled(stop);
  return result;
}

ProfileResult CalculateProfile(IElevationSurface const & surface, std::vector<Point> const & vertices,
    double maxStepMeters, std::size_t sampleLimit, std::stop_token stop)
{
  auto const positions = SampleProfileGeometry(vertices, maxStepMeters, sampleLimit, stop);
  auto const info = surface.GetInfo();
  std::vector<ProfileSample> samples;
  samples.reserve(positions.size());
  for (auto const & position : positions)
  {
    CheckCancelled(stop);
    auto const reading = surface.GetElevation(position.point);
    CheckCancelled(stop);
    samples.push_back({position.point, position.distanceMeters, reading,
        reading.IsAvailable()?ProfileSource::Primary:ProfileSource::Unavailable});
  }
  CheckCancelled(stop);
  if (!(info == surface.GetInfo()))
    throw std::runtime_error("Terrain source changed during profile");
  auto statistics = CalculateStatistics(samples);
  return {info, maxStepMeters, std::move(samples), statistics};
}
ProfileResult CalculatePreferredProfile(IElevationSurface const & fine,IElevationSurface const & coarse,
    std::vector<Point> const & vertices,double maxStepMeters,std::size_t sampleLimit,std::stop_token stop,
    std::function<void()> const & checkpoint)
{
  if(checkpoint) checkpoint();
  auto const positions=SampleProfileGeometry(vertices,maxStepMeters,sampleLimit,stop);
  auto const a=fine.GetInfo(),b=coarse.GetInfo();
  if(a.datum!=Datum::Egm2008 || b.datum!=Datum::Egm2008 ||
     !(a.latitudeSpacingDegrees<b.latitudeSpacingDegrees))
    throw std::invalid_argument("Invalid preferred profile sources");
  std::vector<ProfileSample> samples;
  samples.reserve(positions.size());
  for(auto const & pos:positions)
  {
    CheckCancelled(stop);
    if(checkpoint) checkpoint();
    auto const chosen=ReadPreferredHeight(fine,coarse,pos.point,stop);
    auto reading=chosen.reading;
    // Do not turn an installed fine void into evidence of tile absence
    // when the coarse product has no tile at this sample.
    if(!reading.IsAvailable() && chosen.fineMissing==ReadingStatus::NoData)
      reading=Reading(ReadingStatus::NoData,std::numeric_limits<double>::quiet_NaN());
    samples.push_back({pos.point,pos.distanceMeters,reading,
        !reading.IsAvailable()?ProfileSource::Unavailable:
        chosen.coarse?ProfileSource::Fallback:ProfileSource::Primary});
  }
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  if(!(a==fine.GetInfo()) || !(b==coarse.GetInfo()))
    throw std::runtime_error("Preferred profile source changed");
  auto const statistics=CalculateStatistics(samples);
  return {a,maxStepMeters,std::move(samples),statistics,b};
}
}  // namespace terrain
