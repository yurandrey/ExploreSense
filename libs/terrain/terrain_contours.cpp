// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_contours.hpp"

#include <algorithm>
#include <cmath>
#include <numbers>
#include <set>
#include <tuple>
#include <utility>

namespace terrain
{
namespace
{
struct Node
{
  ContourPoint point;
  double height;
};

bool Less(ContourPoint const & a, ContourPoint const & b)
{
  return std::tie(a.latitude, a.longitude) < std::tie(b.latitude, b.longitude);
}

bool Valid(ContourPoint const & p)
{
  return p.latitude >= -90.0 && p.latitude <= 90.0 &&
         p.longitude >= -180.0 && p.longitude <= 180.0;
}

struct Key
{
  int level;
  ContourPoint a, b;
  bool operator<(Key const & other) const
  {
    return std::tie(level, a.latitude, a.longitude, b.latitude, b.longitude) <
           std::tie(other.level, other.a.latitude, other.a.longitude,
                    other.b.latitude, other.b.longitude);
  }
};

Node ReadNode(IRegularNodeGrid const & grid, std::size_t row, std::size_t col)
{
  ContourPoint p{grid.LatitudeAt(row), grid.LongitudeAt(col)};
  if (!Valid(p))
    throw std::invalid_argument("Invalid contour node coordinate");
  if (p.latitude == 0.0) p.latitude = 0.0;
  if (p.longitude == 0.0) p.longitude = 0.0;
  return {p, grid.HeightAt(row, col)};
}

std::optional<ContourPoint> Crossing(Node a, Node b, int level)
{
  if ((a.height >= level) == (b.height >= level))
    return std::nullopt;
  // Canonical endpoint order ensures identical shared-edge interpolation.
  if (Less(b.point, a.point)) std::swap(a, b);
  if (a.height == level) return a.point;
  if (b.height == level) return b.point;
  double const fraction = (level - a.height) / (b.height - a.height);
  return ContourPoint{a.point.latitude + fraction * (b.point.latitude - a.point.latitude),
                      a.point.longitude + fraction * (b.point.longitude - a.point.longitude)};
}

void Triangle(Node const & a, Node const & b, Node const & c, int level,
              std::vector<ContourSegment> & out, std::set<Key> & seen, std::size_t limit)
{
  auto p = Crossing(a, b, level);
  auto q = Crossing(b, c, level);
  auto const r = Crossing(c, a, level);
  if (!p) { p = q; q = r; }
  else if (!q) q = r;
  if (!p || !q || *p == *q)
    return;

  Key const key = Less(*p, *q) ? Key{level, *p, *q} : Key{level, *q, *p};
  if (seen.contains(key))
    return;
  if (out.size() >= limit)
    throw std::invalid_argument("Contour segment limit exceeded");
  seen.insert(key);

  Node const & low = a.height < level ? a : b.height < level ? b : c;
  double const cross = (q->longitude - p->longitude) * (low.point.latitude - p->latitude) -
                       (q->latitude - p->latitude) * (low.point.longitude - p->longitude);
  if (cross > 0.0)
    std::swap(p, q);
  int const equal = (a.height == level ? 1 : 0) + (b.height == level ? 1 : 0) +
                    (c.height == level ? 1 : 0);
  out.push_back({level, *p, *q, equal < 2 && cross != 0.0});
}
}  // namespace

ContourResult ExtractContours(IRegularNodeGrid const & grid,
    std::size_t rowStart, std::size_t rowEnd, std::size_t colStart, std::size_t colEnd,
    int interval, std::size_t segmentLimit, std::stop_token stop,
    std::function<bool(std::size_t,std::size_t)> const & includeCell)
{
  if (interval < 1 || interval > 65535 || segmentLimit < 1 ||
      segmentLimit > kMaxContourSegments || rowStart >= rowEnd || colStart >= colEnd ||
      rowEnd >= grid.Rows() || colEnd >= grid.Columns() ||
      rowEnd - rowStart > kMaxContourCells / (colEnd - colStart))
    throw std::invalid_argument("Invalid contour request");
  CheckCancelled(stop);
  Datum const datum = grid.GetDatum();
  switch (datum)
  {
  case Datum::Unknown:
  case Datum::Egm96:
  case Datum::Egm2008:
  case Datum::Wgs84Ellipsoid: break;
  default: throw std::invalid_argument("Invalid contour datum");
  }
  ContourResult result{datum, interval, 0, 0, {}};
  std::set<Key> seen;
  for (std::size_t row = rowStart; row < rowEnd; ++row)
    for (std::size_t col = colStart; col < colEnd; ++col)
    {
      CheckCancelled(stop);
      if(includeCell && !includeCell(row,col)) continue;
      Node const a = ReadNode(grid, row, col);
      Node const b = ReadNode(grid, row, col + 1);
      Node const c = ReadNode(grid, row + 1, col + 1);
      Node const d = ReadNode(grid, row + 1, col);
      if (!(a.point.latitude > d.point.latitude && b.point.latitude == a.point.latitude &&
            c.point.latitude == d.point.latitude && a.point.longitude < b.point.longitude &&
            d.point.longitude == a.point.longitude && c.point.longitude == b.point.longitude &&
            b.point.longitude - a.point.longitude <= 180.0))
        throw std::invalid_argument("Invalid regular contour cell");
      if (std::isinf(a.height) || std::isinf(b.height) || std::isinf(c.height) || std::isinf(d.height))
        throw std::invalid_argument("Infinite contour height");
      if (std::isnan(a.height) || std::isnan(b.height) || std::isnan(c.height) || std::isnan(d.height))
      {
        ++result.missingCells;
        continue;
      }
      ++result.validCells;
      double const min = std::min({a.height, b.height, c.height, d.height});
      double const max = std::max({a.height, b.height, c.height, d.height});
      if (min < -100000.0 || max > 100000.0)
        throw std::invalid_argument("Unsupported contour elevation");
      int const first = (static_cast<int>(std::floor(min / interval)) + 1) * interval;
      for (int level = first; level <= max; level += interval)
      {
        CheckCancelled(stop);
        Triangle(a, b, c, level, result.segments, seen, segmentLimit);
        Triangle(a, c, d, level, result.segments, seen, segmentLimit);
      }
    }
  CheckCancelled(stop);
  if (grid.GetDatum() != datum)
    throw std::runtime_error("Contour grid datum changed");
  return result;
}

std::optional<Hachure> ContourHachureAt(ContourSegment const & segment,
                                      double fraction, double lengthMeters)
{
  if (!Valid(segment.from) || !Valid(segment.to) || !(lengthMeters > 0.0 && lengthMeters <= 1000.0) ||
      !(fraction >= 0.0 && fraction <= 1.0))
    throw std::invalid_argument("Invalid hachure");
  if (!segment.hachureEligible || fraction == 0.0 || fraction == 1.0)
    return std::nullopt;
  auto const & a = segment.from;
  auto const & b = segment.to;
  double const lat = a.latitude + fraction * (b.latitude - a.latitude);
  double const lon = a.longitude + fraction * (b.longitude - a.longitude);
  double constexpr radians = std::numbers::pi_v<double> / 180.0;
  double constexpr axis = 6378137.0;
  double constexpr e2 = 6.6943799901413165e-3;
  double const phi = lat * radians;
  double const sine = std::sin(phi);
  double const w = std::sqrt(1.0 - e2 * sine * sine);
  double const east = axis / w * std::cos(phi) * radians;
  double const north = axis * (1.0 - e2) / (w * w * w) * radians;
  if (std::abs(lat) >= 90.0 || !(east > 0.0 && north > 0.0) ||
      std::abs(a.longitude - b.longitude) > 180.0)
    return std::nullopt;
  double const dx = (b.longitude - a.longitude) * east;
  double const dy = (b.latitude - a.latitude) * north;
  double const distance = std::hypot(dx, dy);
  if (!(distance > 0.0) || !std::isfinite(distance))
    return std::nullopt;
  ContourPoint const end{lat - dx / distance * lengthMeters / north,
                         lon + dy / distance * lengthMeters / east};
  if (!Valid(end))
    return std::nullopt;
  return Hachure{{lat, lon}, end};
}
}  // namespace terrain
