// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <algorithm>
#include <cmath>

namespace stored_route_edge
{
// Project both route endpoints onto the original directed road segment.
// A close but reversed, unmatched or degenerate edge is not a height source.
// Metric reports metres; tolerance covers map quantization only.
template <class Metric>
bool Interpolate(double ax, double ay, double bx, double by, double za, double zb,
                 double sx, double sy, double ex, double ey, Metric metric,
                 double & start, double & end)
{
  if (!std::isfinite(ax) || !std::isfinite(ay) || !std::isfinite(bx) || !std::isfinite(by) ||
      !std::isfinite(sx) || !std::isfinite(sy) || !std::isfinite(ex) || !std::isfinite(ey) ||
      !(za > -32768 && za <= 32767 && zb > -32768 && zb <= 32767))
    return false;
  double const dx = bx-ax, dy = by-ay;
  // Do not infer a linear longitude interpolation across the date line.
  if (std::abs(dx) > 180)
    return false;
  double const length2 = dx*dx + dy*dy;
  if (!(length2 > 0) || !std::isfinite(length2))
    return false;
  auto project = [&](double x, double y, double & fraction)
  {
    fraction = std::clamp(((x-ax)*dx+(y-ay)*dy)/length2, 0.0, 1.0);
    double const error = metric(x,y,ax+fraction*dx,ay+fraction*dy);
    return std::isfinite(error) && error >= 0 && error <= 1.0;
  };
  double a=0,b=0;
  if (!project(sx,sy,a) || !project(ex,ey,b) || !(b > a))
    return false;
  start = za+(zb-za)*a;
  end = za+(zb-za)*b;
  return true;
}
}  // namespace stored_route_edge
