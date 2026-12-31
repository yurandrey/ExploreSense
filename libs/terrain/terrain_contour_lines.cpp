// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_contour_lines.hpp"

#include <algorithm>
#include <cmath>
#include <map>
#include <limits>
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
// Validate the full axes before any DEM read; reject oversized,
// malformed and wraparound requests instead of silently reordering.
void ValidateLattice(std::span<double const> latitudes,std::span<double const> longitudes)
{
  if(latitudes.size()<2 || latitudes.size()>513 ||
     longitudes.size()<2 || longitudes.size()>513 ||
     (latitudes.size()-1)>kMaxContourCells/(longitudes.size()-1))
    throw std::invalid_argument("Invalid geographic contour lattice size");
  for(std::size_t i=0;i<latitudes.size();++i)
    if(!(latitudes[i]>=-90 && latitudes[i]<=90) ||
       (i && !(latitudes[i-1]>latitudes[i])))
      throw std::invalid_argument("Invalid geographic contour latitude axis");
  for(std::size_t i=0;i<longitudes.size();++i)
    if(!(longitudes[i]>=-180 && longitudes[i]<=180) ||
       (i && (!(longitudes[i-1]<longitudes[i]) || longitudes[i]-longitudes[i-1]>180)))
      throw std::invalid_argument("Invalid geographic contour longitude axis");
}
class SampledGrid final : public IRegularNodeGrid
{
public:
  SampledGrid(IElevationSurface const & surface,std::span<double const> latitudes,
      std::span<double const> longitudes,Datum datum,std::stop_token stop,
      SampledGrid const * fine=nullptr)
    : m_datum(datum),m_latitudes(latitudes.begin(),latitudes.end()),
      m_longitudes(longitudes.begin(),longitudes.end())
  {
    m_heights.reserve(Rows()*Columns());
    for(std::size_t row=0;row<Rows();++row)
      for(std::size_t col=0;col<Columns();++col)
      {
        CheckCancelled(stop);
        // Coarse reads only for nodes incident to incomplete fine cells.
        bool needed=fine==nullptr;
        if(fine)
          for(std::size_t r=row==0?0:row-1;r<=row && r+1<Rows();++r)
            for(std::size_t c=col==0?0:col-1;c<=col && c+1<Columns();++c)
              needed=needed || !fine->CompleteCell(r,c);
        if(!needed)
        {
          m_heights.push_back(std::numeric_limits<double>::quiet_NaN());
          continue;
        }
        auto const h=surface.GetElevation(Point(m_latitudes[row],m_longitudes[col]));
        CheckCancelled(stop);
        m_heights.push_back(h.IsAvailable()?h.heightMeters:
            std::numeric_limits<double>::quiet_NaN());
      }
  }
  bool CompleteCell(std::size_t row,std::size_t col) const
  {
    return std::isfinite(HeightAt(row,col)) && std::isfinite(HeightAt(row+1,col)) &&
           std::isfinite(HeightAt(row,col+1)) && std::isfinite(HeightAt(row+1,col+1));
  }
  Datum GetDatum() const override { return m_datum; }
  std::size_t Rows() const override { return m_latitudes.size(); }
  std::size_t Columns() const override { return m_longitudes.size(); }
  double LatitudeAt(std::size_t row) const override { return m_latitudes.at(row); }
  double LongitudeAt(std::size_t col) const override { return m_longitudes.at(col); }
  double HeightAt(std::size_t row,std::size_t col) const override
  {
    if(row>=Rows() || col>=Columns()) throw std::out_of_range("Contour grid node");
    return m_heights.at(row*Columns()+col);
  }
private:
  Datum m_datum;
  std::vector<double> m_latitudes,m_longitudes,m_heights;
};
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
GeographicContours CalculateGeographicContours(IElevationSurface const & primary,
    std::span<double const> latitudes,std::span<double const> longitudes,int interval,
    IElevationSurface const * fallback,std::stop_token stop)
{
  ValidateLattice(latitudes,longitudes);
  if(interval<1 || interval>65535)
    throw std::invalid_argument("Invalid geographic contour interval");
  CheckCancelled(stop);
  auto const a=primary.GetInfo();
  std::optional<SurfaceInfo> b;
  if(fallback) b=fallback->GetInfo();
  if(a.datum!=Datum::Egm2008 ||
     (b && (b->datum!=Datum::Egm2008 ||
       !(a.latitudeSpacingDegrees<b->latitudeSpacingDegrees))))
    throw std::invalid_argument("Geographic contours require ordered EGM2008 sources");
  SampledGrid fine(primary,latitudes,longitudes,a.datum,stop);
  auto const rows=latitudes.size()-1,cols=longitudes.size()-1;
  auto first=ExtractContours(fine,0,rows,0,cols,interval,kMaxContourSegments,stop);
  GeographicContours result{a,b,interval,first.validCells,0,first.missingCells,
      StitchContours(first.segments,stop),{}};
  if(fallback && first.missingCells)
  {
    SampledGrid coarse(*fallback,latitudes,longitudes,b->datum,stop,&fine);
    auto second=ExtractContours(coarse,0,rows,0,cols,interval,kMaxContourSegments,stop,
        [&](std::size_t row,std::size_t col){return !fine.CompleteCell(row,col);});
    if(second.segments.size()>kMaxContourSegments-first.segments.size())
      throw std::invalid_argument("Geographic contour segment budget exceeded");
    result.fallbackCells=second.validCells;
    result.missingCells=second.missingCells;
    result.fallbackPaths=StitchContours(second.segments,stop);
  }
  CheckCancelled(stop);
  if(!(a==primary.GetInfo()) || (fallback && !(*b==fallback->GetInfo())))
    throw std::runtime_error("Geographic contour source changed");
  CheckCancelled(stop);
  return result;
}
}  // namespace terrain
