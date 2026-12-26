#include "map/track_statistics.hpp"

#include "geometry/mercator.hpp"
#include "geometry/point2d.hpp"

#include "platform/distance.hpp"
#include "platform/duration.hpp"
#include "platform/location.hpp"

#include "base/assert.hpp"

#include "i18n/duration.hpp"

namespace
{
double constexpr kInvalidTimestamp = std::numeric_limits<double>::min();
geometry::PointWithAltitude const kInvalidPoint = {m2::PointD::Zero(), geometry::kInvalidAltitude};
}  // namespace

TrackStatistics::TrackStatistics()
  : m_length(0)
  , m_duration(0)
  , m_ascent(0)
  , m_descent(0)
  , m_minElevation(geometry::kDefaultAltitudeMeters)
  , m_maxElevation(geometry::kDefaultAltitudeMeters)
  , m_previousPoint(kInvalidPoint)
  , m_previousTimestamp(kInvalidTimestamp)
{}

TrackStatistics::TrackStatistics(kml::MultiGeometry const & geometry) : TrackStatistics()
{
  for (auto const & line : geometry.m_lines)
    AddPoints(line);
  if (geometry.HasTimestamps())
  {
    for (size_t i = 0; i < geometry.m_timestamps.size(); ++i)
    {
      ASSERT(geometry.HasTimestampsFor(i), ());
      AddTimestamps(geometry.m_timestamps[i]);
    }
  }
}

void TrackStatistics::AddAltitude(geometry::Altitude altitude)
{
  if (altitude == geometry::kInvalidAltitude)
  {
    if (!m_hasElevation)
      m_minElevation = m_maxElevation = geometry::kInvalidAltitude;
    return;
  }
  if (!m_hasElevation)
    m_minElevation = m_maxElevation = altitude;
  else
  {
    m_minElevation = std::min(m_minElevation, altitude);
    m_maxElevation = std::max(m_maxElevation, altitude);
  }
  m_hasElevation = true;
}

void TrackStatistics::AddAltitudeDelta(geometry::Altitude previous, geometry::Altitude current)
{
  // Missing measurements never become a fictitious ascent/descent or a bridge over a gap.
  if (previous == geometry::kInvalidAltitude || current == geometry::kInvalidAltitude)
    return;
  int const delta = static_cast<int>(current) - static_cast<int>(previous);
  if (delta > 0)
    m_ascent += delta;
  else
    m_descent -= delta;
}

void TrackStatistics::AddGpsInfoPoint(location::GpsInfo const & point)
{
  auto const pointWithAltitude =
      geometry::PointWithAltitude(mercator::FromLatLon(point.m_latitude, point.m_longitude), point.m_altitude);
  auto const altitude = pointWithAltitude.GetAltitude();
  AddAltitude(altitude);
  if (!HasNoPoints() && !point.StartsTrackSegment())
  {
    AddAltitudeDelta(m_previousPoint.GetAltitude(), altitude);
    m_length += mercator::DistanceOnEarth(m_previousPoint.GetPoint(), pointWithAltitude.GetPoint());
    if (m_previousTimestamp != kInvalidTimestamp && point.m_timestamp >= m_previousTimestamp)
      m_duration += point.m_timestamp - m_previousTimestamp;
  }
  m_hasPoints = true;
  m_previousPoint = pointWithAltitude;
  m_previousTimestamp = point.m_timestamp;
}

void TrackStatistics::AddPoints(Points const & points)
{
  if (points.empty())
    return;

  m_previousPoint = points.front();
  m_hasPoints = true;
  AddAltitude(m_previousPoint.GetAltitude());
  for (size_t i = 1; i < points.size(); ++i)
  {
    auto const & point = points[i];
    AddAltitude(point.GetAltitude());
    AddAltitudeDelta(m_previousPoint.GetAltitude(), point.GetAltitude());
    m_length += mercator::DistanceOnEarth(m_previousPoint.GetPoint(), point.GetPoint());
    m_previousPoint = point;
  }
}

void TrackStatistics::AddTimestamps(Timestamps const & timestamps)
{
  if (timestamps.empty())
    return;
  m_duration += timestamps.back() - timestamps.front();
  m_previousTimestamp = timestamps.back();
}

bool TrackStatistics::HasNoPoints() const
{
  return !m_hasPoints;
}

std::string TrackStatistics::GetFormattedLength() const
{
  return platform::Distance::CreateFormatted(m_length).ToString();
}

std::string TrackStatistics::GetFormattedDuration() const
{
  return platform::GetPlatformLocalizedString(platform::Duration(static_cast<int>(m_duration)));
}

std::string TrackStatistics::GetFormattedAscent() const
{
  return platform::Distance::FormatAltitude(m_ascent);
}

std::string TrackStatistics::GetFormattedDescent() const
{
  return platform::Distance::FormatAltitude(m_descent);
}

std::string TrackStatistics::GetFormattedMinElevation() const
{
  return platform::Distance::FormatAltitude(m_minElevation);
}

std::string TrackStatistics::GetFormattedMaxElevation() const
{
  return platform::Distance::FormatAltitude(m_maxElevation);
}
