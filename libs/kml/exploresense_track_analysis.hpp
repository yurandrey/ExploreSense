#pragma once

#include "kml/types.hpp"
#include "geometry/mercator.hpp"

#include <algorithm>
#include <array>
#include <cmath>

namespace kml
{
// Analysis of stored geometry, not a reconstruction of actual movement.
// A missing or nonpositive time interval has no measurable speed.
inline constexpr double kExploreSenseMovingThresholdMps = 0.5;
struct ExploreSenseTrackAnalysis
{
  size_t m_segments = 0, m_points = 0, m_edges = 0, m_timedEdges = 0;
  double m_length = 0, m_timedDistance = 0, m_recordedSeconds = 0;
  double m_movingSeconds = 0, m_movingDistance = 0, m_maxEdgeSpeed = 0;
  double m_spanSeconds = -1, m_betweenSegmentsSeconds = -1;
};

inline ExploreSenseTrackAnalysis AnalyzeExploreSenseTrack(MultiGeometry const & g)
{
  ExploreSenseTrackAnalysis a;
  bool complete = true;
  double first = -1, last = -1, between = 0;
  auto const validTime = [](double t) { return std::isfinite(t) && t > 0 && t < 253402300800.0; };
  for (size_t s = 0; s < g.m_lines.size(); ++s)
  {
    auto const & line = g.m_lines[s];
    if (line.empty()) continue;
    ++a.m_segments;
    a.m_points += line.size();
    bool const hasTimes = s < g.m_timestamps.size() && g.m_timestamps[s].size() == line.size();
    if (!hasTimes)
      complete = false;
    else
    {
      auto const & times = g.m_timestamps[s];
      for (size_t i = 0; i < times.size(); ++i)
        if (!validTime(times[i]) || (i > 0 && times[i] < times[i-1]))
          complete = false;
      if (validTime(times.front()) && validTime(times.back()) && times.back() >= times.front())
      {
        if (first < 0) first = times.front();
        if (last >= 0)
        {
          if (times.front() < last) complete = false;
          else between += times.front() - last;
        }
        last = times.back();
      }
      else complete = false;
    }
    for (size_t i = 1; i < line.size(); ++i)
    {
      ++a.m_edges;
      double const d = mercator::DistanceOnEarth(line[i-1].GetPoint(), line[i].GetPoint());
      if (!std::isfinite(d) || d < 0) { complete = false; continue; }
      a.m_length += d;
      if (!hasTimes) continue;
      auto const & times = g.m_timestamps[s];
      if (!validTime(times[i-1]) || !validTime(times[i])) continue;
      double const dt = times[i] - times[i-1];
      if (!(dt > 0)) continue;
      double const speed = d / dt;
      if (!std::isfinite(speed)) continue;
      ++a.m_timedEdges;
      a.m_timedDistance += d;
      a.m_recordedSeconds += dt;
      a.m_maxEdgeSpeed = std::max(a.m_maxEdgeSpeed, speed);
      if (speed >= kExploreSenseMovingThresholdMps)
      {
        a.m_movingSeconds += dt;
        a.m_movingDistance += d;
      }
    }
  }
  if (complete && first >= 0 && last >= first)
  {
    a.m_spanSeconds = last - first;
    a.m_betweenSegmentsSeconds = between;
  }
  return a;
}
}  // namespace kml
