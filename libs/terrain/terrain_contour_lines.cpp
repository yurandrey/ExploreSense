// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_contour_lines.hpp"

#include <algorithm>
#include <cmath>
#include <map>
#include <numbers>
#include <tuple>
#include <utility>

namespace terrain
{
namespace
{
ContourPoint Checked(ContourPoint p)
{
  if (!(p.latitude >= -90.0 && p.latitude <= 90.0 &&
        p.longitude >= -180.0 && p.longitude <= 180.0))
    throw std::invalid_argument("Invalid contour endpoint");
  if (p.latitude == 0.0) p.latitude = 0.0;
  if (p.longitude == 0.0) p.longitude = 0.0;
  return p;
}

bool Less(ContourPoint const & a, ContourPoint const & b)
{
  return std::tie(a.latitude, a.longitude) < std::tie(b.latitude, b.longitude);
}

struct Node
{
  int level;
  ContourPoint point;
  bool operator<(Node const & b) const
  {
    return std::tie(level, point.latitude, point.longitude) <
           std::tie(b.level, b.point.latitude, b.point.longitude);
  }
  friend bool operator==(Node const &, Node const &) = default;
};

struct Edge
{
  ContourSegment segment;
  Node a, b;
  bool used = false;
};

using Graph = std::map<Node, std::vector<std::size_t>>;
using Key = std::pair<Node, Node>;

ContourPath Walk(Node const & start, std::size_t index, Graph const & graph,
                 std::vector<Edge> & edges, std::stop_token stop)
{
  Node at = start;
  ContourPath path{start.level, {}, false};
  while (true)
  {
    CheckCancelled(stop);
    auto & edge = edges.at(index);
    bool const forward = edge.a == at;
    path.steps.push_back({edge.segment, forward});
    edge.used = true;
    at = forward ? edge.b : edge.a;
    if (at == start)
    {
      path.closed = true;
      break;
    }
    auto const & incident = graph.at(at);
    if (incident.size() != 2)
      break;
    index = edges[incident[0]].used ? incident[1] : incident[0];
    if (edges[index].used)
      break;
  }
  return path;
}

std::size_t CandidateCount(double length, double spacing, std::size_t remaining)
{
  double const n = std::floor(length / spacing);
  if (!std::isfinite(n) || n > static_cast<double>(remaining))
    throw std::invalid_argument("Contour mark budget exceeded");
  return static_cast<std::size_t>(n);
}

double Tangent(ContourPoint a, ContourPoint b, ContourPoint at)
{
  double constexpr radians = std::numbers::pi_v<double> / 180.0;
  double constexpr e2 = 6.6943799901413165e-3;
  double const phi = at.latitude * radians;
  double const sine = std::sin(phi);
  double const w = std::sqrt(1.0 - e2 * sine * sine);
  double const east = (b.longitude - a.longitude) * std::cos(phi) / w;
  double const north = (b.latitude - a.latitude) * (1.0 - e2) / (w * w * w);
  return std::fmod(std::atan2(east, north) / radians + 360.0, 180.0);
}
}  // namespace

std::vector<ContourPath> StitchContours(std::span<ContourSegment const> segments,
                                       std::stop_token stop)
{
  if (segments.size() > kMaxContourSegments)
    throw std::invalid_argument("Contour stitching budget exceeded");
  CheckCancelled(stop);
  std::map<Key, ContourSegment> unique;
  for (auto s : segments)
  {
    CheckCancelled(stop);
    s.from = Checked(s.from);
    s.to = Checked(s.to);
    if (s.from == s.to) continue;
    if (std::abs(s.from.longitude - s.to.longitude) > 180.0)
      throw std::invalid_argument("Contour crosses projection seam");
    Node const a{s.elevationMeters, s.from}, b{s.elevationMeters, s.to};
    Key const key = Less(s.from, s.to) ? Key{a, b} : Key{b, a};
    auto const [it, inserted] = unique.try_emplace(key, s);
    if (!inserted && (!it->second.hachureEligible || !s.hachureEligible ||
                      !(it->second.from == s.from)))
      it->second = {s.elevationMeters, key.first.point, key.second.point, false};
  }

  Graph graph;
  std::vector<Edge> edges;
  edges.reserve(unique.size());
  for (auto const & entry : unique)
  {
    CheckCancelled(stop);
    auto const & s = entry.second;
    Node const a{s.elevationMeters, s.from}, b{s.elevationMeters, s.to};
    auto const index = edges.size();
    edges.push_back({s, a, b, false});
    graph[a].push_back(index);
    graph[b].push_back(index);
  }
  std::vector<ContourPath> paths;
  for (auto const & [node, incident] : graph)
  {
    CheckCancelled(stop);
    if (incident.size() == 2) continue;
    for (auto const index : incident)
      if (!edges[index].used)
        paths.push_back(Walk(node, index, graph, edges, stop));
  }
  for (std::size_t i = 0; i < edges.size(); ++i)
  {
    CheckCancelled(stop);
    auto const & e = edges[i];
    if (!e.used)
      paths.push_back(Walk(e.a < e.b ? e.a : e.b, i, graph, edges, stop));
  }
  CheckCancelled(stop);
  return paths;
}

ContourMarks PlaceContourMarks(std::span<ContourPath const> paths, int majorInterval,
    double labelSpacing, double markSpacing, double markLength, std::size_t limit,
    std::stop_token stop)
{
  if (paths.size() > kMaxContourSegments || majorInterval < 1 ||
      !(labelSpacing >= 1.0 && std::isfinite(labelSpacing)) ||
      !(markSpacing >= 1.0 && std::isfinite(markSpacing)) ||
      !(markLength > 0.0 && markLength <= 1000.0) ||
      limit < 1 || limit > kMaxContourCandidates)
    throw std::invalid_argument("Invalid contour mark request");
  CheckCancelled(stop);
  ContourMarks result;
  std::size_t edges = 0, attempts = 0;
  for (auto const & path : paths)
  {
    CheckCancelled(stop);
    auto const n = path.steps.size();
    if (n == 0 || n > kMaxContourSegments - edges)
      throw std::invalid_argument("Invalid contour path");
    edges += n;
    std::vector<double> cumulative(n + 1, 0.0);
    ContourPoint previous = Checked(path.steps.front().From());
    for (std::size_t i = 0; i < n; ++i)
    {
      CheckCancelled(stop);
      auto const & step = path.steps[i];
      auto const a = Checked(step.From()), b = Checked(step.To());
      if (step.segment.elevationMeters != path.elevationMeters || !(previous == a) ||
          std::abs(a.longitude - b.longitude) > 180.0)
        throw std::invalid_argument("Disconnected contour path");
      double const length = Distance(Point(a.latitude, a.longitude), Point(b.latitude, b.longitude));
      cumulative[i + 1] = cumulative[i] + length;
      if (!(cumulative[i + 1] > cumulative[i]))
        throw std::invalid_argument("Degenerate contour step");
      previous = b;
    }
    if (path.closed != (previous == path.steps.front().From()))
      throw std::invalid_argument("Invalid contour closure");
    double const length = cumulative.back();
    auto const labels = path.elevationMeters % majorInterval == 0 ?
        CandidateCount(length, labelSpacing, limit - attempts) : 0;
    attempts += labels;
    auto const marks = CandidateCount(length, markSpacing, limit - attempts);
    attempts += marks;
    for (int kind = 0; kind < 2; ++kind)
    {
      auto const count = kind == 0 ? labels : marks;
      std::size_t edge = 0;
      for (std::size_t i = 0; i < count; ++i)
      {
        CheckCancelled(stop);
        double const distance = length * ((static_cast<double>(i) + 0.5) / static_cast<double>(count));
        while (edge + 1 < n && cumulative[edge + 1] <= distance)
        {
          CheckCancelled(stop);
          ++edge;
        }
        double const f = (distance - cumulative[edge]) / (cumulative[edge + 1] - cumulative[edge]);
        if (!(f > 1e-10 && f < 1.0 - 1e-10)) continue;
        auto const & step = path.steps[edge];
        if (kind == 0)
        {
          auto const a = step.From(), b = step.To();
          ContourPoint const p{a.latitude + f * (b.latitude - a.latitude),
                               a.longitude + f * (b.longitude - a.longitude)};
          if (std::abs(p.latitude) < 90.0)
            result.labels.push_back({path.elevationMeters, p, Tangent(a, b, p)});
        }
        else if (auto mark = ContourHachureAt(step.segment, step.forward ? f : 1.0 - f, markLength))
          result.hachures.push_back(*mark);
      }
    }
  }
  CheckCancelled(stop);
  return result;
}
}  // namespace terrain
