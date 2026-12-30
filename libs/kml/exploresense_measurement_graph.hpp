#pragma once

#include "kml/exploresense_measurements.hpp"
#include "kml/exploresense_zero_altitude.hpp"
#include "geometry/mercator.hpp"

#include <vector>

namespace kml
{
// One selected field, ordered by parent fix, not by sensor-clock offset.
// Keep stable geometry indices and exact coordinates even at equal distances.
struct ExploreSenseGraphPoint
{
  size_t m_segment, m_point;
  int64_t m_utc;
  double m_distance, m_lat, m_lon, m_value;
  int m_source;
  bool m_derived;
};

inline std::optional<std::vector<ExploreSenseGraphPoint>> ExploreSenseGraph(
    std::string_view encoded, MultiGeometry const & geometry, int selected)
{
  if (selected < 1 || selected > static_cast<int>(kExploreSenseMeasurementFields))
    return std::nullopt;
  std::vector<ExploreSenseGraphPoint> result;
  size_t line = 0, point = 0;
  double distance = 0;
  bool valid = true;
  if (!VisitExploreSenseMeasurements(encoded, geometry,
      [&](size_t segment, size_t index, int64_t utc, int field, double value,
          double, double, int source, bool derived)
      {
        if (field != selected || !valid)
          return;
        // Walk only once across the original geometry, including points
        // without readings. Do not accumulate a connecting edge between lines.
        while (line <= segment)
        {
          auto const & points = geometry.m_lines[line];
          size_t const end = line == segment ? index + 1 : points.size();
          while (point < end)
          {
            if (point != 0)
              distance += mercator::DistanceOnEarth(points[point - 1].GetPoint(), points[point].GetPoint());
            ++point;
          }
          if (line == segment)
            break;
          ++line;
          point = 0;
        }
        auto const latlon = mercator::ToLatLon(geometry.m_lines[segment][index].GetPoint());
        if (!std::isfinite(distance) || !std::isfinite(latlon.m_lat) || !std::isfinite(latlon.m_lon) ||
            (!result.empty() && utc <= result.back().m_utc) ||
            std::abs(value) > 1e30)
        {
          valid = false;
          return;
        }
        result.push_back({segment, index, utc, distance, latlon.m_lat, latlon.m_lon,
                          value, source, derived});
      }) || !valid)
    return std::nullopt;
  return result;
}
// Geometry profile has no measurement-provider claim, and requires no timestamps.
// Keep the original point indices, including skipped unknown altitudes.
inline std::vector<ExploreSenseGraphPoint> ExploreSenseGeometryProfile(MultiGeometry const & geometry,
                                                                      bool explicitZero = false)
{
  std::vector<ExploreSenseGraphPoint> result;
  if (!explicitZero && AllExploreSenseAltitudesZero(geometry))
    return result;
  double distance = 0;
  for (size_t s = 0; s < geometry.m_lines.size(); ++s)
  {
    auto const & line = geometry.m_lines[s];
    for (size_t i = 0; i < line.size(); ++i)
    {
      if (i != 0)
        distance += mercator::DistanceOnEarth(line[i-1].GetPoint(), line[i].GetPoint());
      auto const altitude = line[i].GetAltitude();
      if (altitude == geometry::kInvalidAltitude)
        continue;
      auto const ll = mercator::ToLatLon(line[i].GetPoint());
      result.push_back({s, i, 0, distance, ll.m_lat, ll.m_lon, static_cast<double>(altitude), 0, false});
    }
  }
  return result;
}
}  // namespace kml
