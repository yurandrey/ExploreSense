// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_geometry.hpp"

#include <cmath>
#include <cstdlib>
#include <iostream>
#include <limits>
#include <numbers>
#include <stdexcept>
#include <string_view>

namespace
{
int g_checks = 0;

void Check(bool condition, std::string_view message)
{
  if (!condition)
  {
    std::cerr << "FAIL: " << message << '\n';
    std::exit(1);
  }
  ++g_checks;
}

void Near(double actual, double expected, double tolerance, std::string_view message)
{
  Check(std::isfinite(actual) && std::abs(actual - expected) <= tolerance, message);
}

template <typename F> void Throws(F && fn, std::string_view message)
{
  bool thrown = false;
  try { fn(); }
  catch (std::invalid_argument const &) { thrown = true; }
  Check(thrown, message);
}
}  // namespace

int main()
{
  using terrain::Arc;
  using terrain::Destination;
  using terrain::Distance;
  using terrain::Point;

  Point const zero(0.0, 0.0);
  Near(Distance(zero, Point(0.0, 1.0)), std::numbers::pi_v<double> * terrain::kEarthRadiusMeters / 180.0,
       1e-8, "one degree at equator");

  Arc const dateLine(Point(0.0, 179.0), Point(0.0, -179.0));
  Near(dateLine.DistanceMeters(), 222390.16, 0.1, "short date-line arc");
  Check(std::abs(dateLine.At(0.5).longitude()) == 180.0, "date-line midpoint longitude");
  Near(dateLine.At(0.5).latitude(), 0.0, 1e-10, "date-line midpoint latitude");
  Check(dateLine.At(0.0) == Point(0.0, 179.0), "exact arc start");
  Check(dateLine.At(1.0) == Point(0.0, -179.0), "exact arc end");

  Check(Point(90.0, 123.0) == Point(90.0, 0.0), "north-pole longitude canonicalization");
  Check(Point(-90.0, -180.0) == Point(-90.0, 0.0), "south-pole longitude canonicalization");
  Near(Distance(Point(90.0, -180.0), Point(90.0, 100.0)), 0.0, 0.0, "same pole distance");
  Arc const polar(Point(80.0, 0.0), Point(80.0, 180.0));
  Near(polar.At(0.5).latitude(), 90.0, 1e-10, "polar arc midpoint");
  Throws([] { Arc(Point(0.0, 0.0), Point(0.0, 180.0)); }, "antipodal arc rejected");
  Throws([&] { dateLine.At(std::numeric_limits<double>::quiet_NaN()); }, "NaN fraction rejected");
  Check(Distance(Point(0.0, 0.0), Point(0.0, 1e-10)) > 0.0, "small nonzero arc retained");

  Point const north = Destination(zero, 0.0, 1000.0);
  Near(north.latitude(), 1000.0 / terrain::kEarthRadiusMeters * 180.0 / std::numbers::pi_v<double>,
       1e-12, "northward destination");
  Near(north.longitude(), 0.0, 1e-12, "northward destination longitude");
  Point const east = Destination(zero, 90.0, 1000.0);
  Near(east.latitude(), 0.0, 1e-12, "eastward destination latitude");
  Near(east.longitude(), 1000.0 / terrain::kEarthRadiusMeters * 180.0 / std::numbers::pi_v<double>,
       1e-12, "eastward destination longitude");
  Check(Destination(zero, 360.0, 1000.0) == north, "360 degree bearing canonicalized");
  Check(Destination(zero, 45.0, 0.0) == zero, "zero-distance destination");

  Throws([] { Point(-90.0001, 0.0); }, "latitude below range rejected");
  Throws([] { Point(0.0, 180.0001); }, "longitude above range rejected");
  Throws([] { Point(std::numeric_limits<double>::quiet_NaN(), 0.0); }, "NaN latitude rejected");
  Throws([] { Point(0.0, std::numeric_limits<double>::infinity()); }, "infinite longitude rejected");
  Throws([&] { Destination(Point(90.0, 0.0), 0.0, 0.0); }, "pole destination rejected");
  Throws([&] { Destination(zero, -1.0, 1.0); }, "negative bearing rejected");
  Throws([&] { Destination(zero, 0.0, std::numeric_limits<double>::quiet_NaN()); }, "NaN distance rejected");

  std::cout << "ExploreSense portable terrain geometry: " << g_checks << " checks passed\n";
  return 0;
}
