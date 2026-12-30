// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_geometry.hpp"
#include "terrain/terrain_grid.hpp"
#include "terrain/terrain_derivatives.hpp"

#include <cmath>
#include <cstdlib>
#include <algorithm>
#include <functional>
#include <iostream>
#include <limits>
#include <numbers>
#include <optional>
#include <stdexcept>
#include <vector>
#include <string_view>
#include <stop_token>
#include <utility>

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

template <typename F> void ThrowsOutOfRange(F && fn, std::string_view message)
{
  bool thrown = false;
  try { fn(); }
  catch (std::out_of_range const &) { thrown = true; }
  Check(thrown, message);
}

template <typename F> void ThrowsRuntimeError(F && fn, std::string_view message)
{
  bool thrown = false;
  try { fn(); }
  catch (std::runtime_error const &) { thrown = true; }
  Check(thrown, message);
}

class LambdaSurface final : public terrain::IElevationSurface
{
public:
  using Lookup = std::function<terrain::Reading(terrain::Point const &)>;

  LambdaSurface(terrain::SurfaceInfo info, Lookup lookup)
    : m_info(std::move(info)), m_lookup(std::move(lookup))
  {}

  terrain::SurfaceInfo GetInfo() const override
  {
    if (m_changedInfo && m_reads > 0)
      return *m_changedInfo;
    return m_info;
  }

  terrain::Reading GetElevation(terrain::Point const & point) const override
  {
    ++m_reads;
    return m_lookup(point);
  }

  void ChangeInfoAfterRead(terrain::SurfaceInfo info) { m_changedInfo = std::move(info); }
  std::size_t Reads() const { return m_reads; }

private:
  terrain::SurfaceInfo m_info;
  Lookup m_lookup;
  mutable std::size_t m_reads = 0;
  std::optional<terrain::SurfaceInfo> m_changedInfo;
};

terrain::Reading HeightReading(double value)
{
  return {terrain::ReadingStatus::Available, value};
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

  // Immutable DEM grid and bilinear interpolation.
  terrain::Grid const oriented(60.0, 30.0, 61.0, 31.0, 2, 2, terrain::Datum::Egm96,
                               {100, 200, 300, 400});
  Near(oriented.Height(61.0, 30.0), 100.0, 0.0, "grid north-west node");
  Near(oriented.Height(61.0, 31.0), 200.0, 0.0, "grid north-east node");
  Near(oriented.Height(60.0, 30.0), 300.0, 0.0, "grid south-west node");
  Near(oriented.Height(60.0, 31.0), 400.0, 0.0, "grid south-east node");
  Near(oriented.Height(60.5, 30.5), 250.0, 1e-10, "grid bilinear center");
  Near(oriented.Height(60.75, 30.25), 175.0, 1e-10, "grid bilinear quarter");
  Check(oriented.GetDatum() == terrain::Datum::Egm96, "grid retains vertical datum");
  Check(oriented.Rows() == 2 && oriented.Columns() == 2, "grid dimensions");
  Near(oriented.LatitudeSpacing(), 1.0, 0.0, "grid latitude spacing");
  Near(oriented.LongitudeSpacing(), 1.0, 0.0, "grid longitude spacing");
  Near(oriented.LatitudeAt(0), 61.0, 0.0, "grid first row north");
  Near(oriented.LatitudeAt(1), 60.0, 0.0, "grid last row south");
  Near(oriented.LongitudeAt(0), 30.0, 0.0, "grid first column west");
  Near(oriented.LongitudeAt(1), 31.0, 0.0, "grid last column east");

  terrain::Grid const voidGrid(60.0, 30.0, 61.0, 31.0, 2, 2, terrain::Datum::Egm96,
                               {-40, 0, 10, terrain::Grid::kNoData});
  Near(voidGrid.Height(61.0, 30.0), -40.0, 0.0, "negative terrain elevation retained");
  Near(voidGrid.Height(61.0, 31.0), 0.0, 0.0, "real zero elevation retained");
  Near(voidGrid.Height(61.0, 30.5), -20.0, 0.0, "zero-weight void does not poison edge");
  Near(voidGrid.Height(60.5, 30.0), -15.0, 0.0, "zero-weight void does not poison edge node");
  Check(std::isnan(voidGrid.Height(60.0, 31.0)), "void node returns NaN");
  Check(std::isnan(voidGrid.Height(60.5, 30.5)), "positive-weight void returns NaN");
  Check(!voidGrid.Contains(59.999, 30.5), "grid rejects south extrapolation");
  Check(std::isnan(voidGrid.Height(61.001, 30.5)), "grid rejects north extrapolation");
  Check(std::isnan(voidGrid.Height(60.5, 29.999)), "grid rejects west extrapolation");
  Check(std::isnan(voidGrid.Height(60.5, 31.001)), "grid rejects east extrapolation");
  Check(std::isnan(voidGrid.Height(std::numeric_limits<double>::quiet_NaN(), 30.0)), "grid rejects NaN latitude");
  Check(std::isnan(voidGrid.Height(60.0, std::numeric_limits<double>::infinity())), "grid rejects infinite longitude");

  terrain::Grid const nonSquare(-2.0, -3.0, 0.0, 1.0, 3, 4, terrain::Datum::Unknown,
      {0, 10, 20, 30, 40, 50, 60, 70, 80, 90, 100, 110});
  Near(nonSquare.LatitudeSpacing(), 1.0, 0.0, "non-square latitude spacing");
  Near(nonSquare.LongitudeSpacing(), 4.0 / 3.0, 1e-12, "non-square longitude spacing");
  Near(nonSquare.Height(-1.0, -3.0 + 8.0 / 3.0), 60.0, 1e-10, "non-square exact interior node");
  Near(nonSquare.Height(-1.0, -1.0), 55.0, 1e-10, "non-square interpolation");
  Near(nonSquare.Height(-2.0, 1.0), 110.0, 0.0, "non-square south-east boundary");
  Throws([] { terrain::Grid(0, 0, 1, 1, 2, 2, terrain::Datum::Unknown, {1}); }, "grid rejects wrong sample count");
  Throws([] { terrain::Grid(0, 179, 1, -179, 2, 2, terrain::Datum::Unknown, {1, 2, 3, 4}); }, "grid rejects dateline-spanning bounds");
  Throws([] { terrain::Grid(0, 0, 91, 1, 2, 2, terrain::Datum::Unknown, {1, 2, 3, 4}); }, "grid rejects latitude beyond pole");
  Throws([] { terrain::Grid(0, 0, 1, 1, 3602, 2, terrain::Datum::Unknown, {}); }, "grid rejects oversized dimensions");
  Throws([] { terrain::Grid(0, 0, 1, 1, 2, 2, static_cast<terrain::Datum>(99), {1, 2, 3, 4}); }, "grid rejects invalid datum enum");
  ThrowsOutOfRange([&] { (void)oriented.SampleAt(2, 0); }, "grid rejects out-of-range sample row");
  Near(oriented.HeightAt(0, 1), 200.0, 0.0, "grid exact sample access");
  Check(std::isnan(voidGrid.HeightAt(1, 1)), "grid exact void access returns NaN");
  std::vector<std::int16_t> ownedSamples{7, 8, 9, 10};
  terrain::Grid const ownedGrid(0, 0, 1, 1, 2, 2, terrain::Datum::Unknown, ownedSamples);
  ownedSamples[0] = 99;
  Near(ownedGrid.HeightAt(0, 0), 7.0, 0.0, "grid owns its sample storage");

  // Shared surface contract and WGS84 terrain derivatives.
  terrain::SurfaceInfo const info("synthetic", "1", terrain::Datum::Egm2008, "fixture",
                                  1.0 / 3600.0, 1.0 / 3600.0);
  LambdaSurface flat(info, [](terrain::Point const &) { return HeightReading(-80.0); });
  auto const flatResult = terrain::CalculateDerivatives(flat, terrain::Point(0.0, 0.0));
  Check(flatResult.IsAvailable(), "flat terrain derivative available");
  Check(flatResult.source == info, "derivative retains source provenance");
  Near(flatResult.slopeDegrees, 0.0, 0.0, "flat terrain slope");
  Near(flatResult.SlopePercent(), 0.0, 0.0, "flat terrain slope percent");
  Check(std::isnan(flatResult.aspectDegrees), "flat terrain has no aspect");
  Near(flatResult.Hillshade(315.0, 30.0), 0.5, 1e-12, "flat terrain diffuse hillshade");
  Near(flatResult.Hillshade(0.0, 90.0), 1.0, 1e-12, "flat terrain overhead illumination");
  Near(flatResult.Hillshade(90.0, 0.0), 0.0, 1e-12, "flat terrain horizon illumination");
  Check(flat.Reads() == 9, "derivative reads the complete nine-point stencil");

  LambdaSurface risingEast(info, [](terrain::Point const & point) {
    return HeightReading(point.longitude() * 111319.490793);
  });
  auto const eastResult = terrain::CalculateDerivatives(risingEast, terrain::Point(0.0, 0.0));
  Near(eastResult.eastGradient, 1.0, 1e-9, "east gradient");
  Near(eastResult.northGradient, 0.0, 1e-12, "east slope north gradient");
  Near(eastResult.slopeDegrees, 45.0, 1e-8, "east slope angle");
  Near(eastResult.SlopePercent(), 100.0, 1e-7, "east slope percent");
  Near(eastResult.aspectDegrees, 270.0, 1e-8, "east-rising slope faces west");
  Near(eastResult.Hillshade(270.0, 45.0), 1.0, 1e-10, "sun illuminates west-facing slope");
  Near(eastResult.Hillshade(90.0, 0.0), 0.0, 1e-12, "opposite low sun does not illuminate slope");

  LambdaSurface risingNorth(info, [](terrain::Point const & point) {
    return HeightReading(point.latitude() * 110574.275822 * 0.5);
  });
  auto const northResult = terrain::CalculateDerivatives(risingNorth, terrain::Point(0.0, 0.0));
  Near(northResult.northGradient, 0.5, 1e-9, "north gradient");
  Near(northResult.eastGradient, 0.0, 1e-12, "north slope east gradient");
  Near(northResult.slopeDegrees, std::atan(0.5) * 180.0 / std::numbers::pi_v<double>, 1e-8,
       "north slope angle");
  Near(northResult.aspectDegrees, 180.0, 1e-8, "north-rising slope faces south");

  LambdaSurface diagonal(info, [](terrain::Point const & point) {
    return HeightReading(-point.longitude() * 111319.490793 - point.latitude() * 110574.275822);
  });
  auto const diagonalResult = terrain::CalculateDerivatives(diagonal, terrain::Point(0.0, 0.0));
  Near(diagonalResult.aspectDegrees, 45.0, 1e-8, "diagonal downhill aspect");
  Near(diagonalResult.slopeDegrees, std::atan(std::sqrt(2.0)) * 180.0 / std::numbers::pi_v<double>,
       1e-8, "diagonal slope angle");
  Near(diagonalResult.SlopePercent(), 100.0 * std::sqrt(2.0), 1e-7, "diagonal slope percent");

  LambdaSurface eastHighLatitude(info, [](terrain::Point const & point) {
    return HeightReading(point.longitude() * 10000.0);
  });
  auto const equator = terrain::CalculateDerivatives(eastHighLatitude, terrain::Point(0.0, 0.0));
  auto const highLatitude = terrain::CalculateDerivatives(eastHighLatitude, terrain::Point(60.0, 0.0));
  Near(highLatitude.eastGradient, 10000.0 / 55800.001572, 1e-9, "WGS84 high-latitude east scale");
  Check(highLatitude.eastGradient > 1.99 * equator.eastGradient, "longitude spacing contracts with latitude");
  Near(highLatitude.aspectDegrees, 270.0, 1e-8, "high-latitude west-facing aspect");

  std::vector<terrain::Point> stencilPoints;
  LambdaSurface dateLineSurface(info, [&](terrain::Point const & point) {
    stencilPoints.push_back(point);
    double delta = point.longitude() + 180.0;
    if (delta > 180.0) delta -= 360.0;
    return HeightReading(delta * 111319.490793);
  });
  auto const dateLineResult = terrain::CalculateDerivatives(dateLineSurface, terrain::Point(0.0, 180.0));
  Check(stencilPoints.size() == 9, "date-line stencil has nine points");
  Check(std::any_of(stencilPoints.begin(), stencilPoints.end(), [](auto const & p) { return p.longitude() > 179.0; }),
        "date-line stencil retains eastern longitudes");
  Check(std::any_of(stencilPoints.begin(), stencilPoints.end(), [](auto const & p) { return p.longitude() < -179.0; }),
        "date-line stencil wraps western longitudes");
  Near(dateLineResult.eastGradient, 1.0, 1e-8, "date-line gradient has no artificial jump");

  LambdaSurface noData(info, [](terrain::Point const & point) {
    return point.longitude() > 0.0 ? terrain::Reading(terrain::ReadingStatus::NoData,
        std::numeric_limits<double>::quiet_NaN()) : HeightReading(0.0);
  });
  auto const voidResult = terrain::CalculateDerivatives(noData, terrain::Point(0.0, 0.0));
  Check(voidResult.status == terrain::DerivativeStatus::NoData, "void stencil remains no-data");
  Check(std::isnan(voidResult.slopeDegrees), "void stencil does not become flat");
  Check(std::isnan(voidResult.Hillshade(315.0, 45.0)), "void stencil has no hillshade");
  LambdaSurface missingTile(info, [](terrain::Point const & point) {
    return point.longitude() < 0.0 ? terrain::Reading(terrain::ReadingStatus::NoTile,
        std::numeric_limits<double>::quiet_NaN()) : terrain::Reading(terrain::ReadingStatus::NoData,
        std::numeric_limits<double>::quiet_NaN());
  });
  Check(terrain::CalculateDerivatives(missingTile, terrain::Point(0.0, 0.0)).status ==
        terrain::DerivativeStatus::NoTile, "missing tile remains distinct from void");

  LambdaSurface unsupported(info, [](terrain::Point const &) { return HeightReading(0.0); });
  Check(terrain::CalculateDerivatives(unsupported, terrain::Point(90.0, 0.0)).status ==
        terrain::DerivativeStatus::UnsupportedGeometry, "pole stencil rejected");
  Check(unsupported.Reads() == 0, "unsupported pole performs no source reads");
  LambdaSurface coarse(terrain::SurfaceInfo("coarse", "1", terrain::Datum::Egm96, "", 2.0, 2.0),
                       [](terrain::Point const &) { return HeightReading(0.0); });
  Check(terrain::CalculateDerivatives(coarse, terrain::Point(0.0, 0.0)).status ==
        terrain::DerivativeStatus::UnsupportedGeometry, "coarse stencil rejected");
  Check(coarse.Reads() == 0, "unsupported coarse grid performs no reads");

  LambdaSurface failing(info, [](terrain::Point const &) -> terrain::Reading {
    throw std::runtime_error("damaged terrain record");
  });
  ThrowsRuntimeError([&] { (void)terrain::CalculateDerivatives(failing, terrain::Point(0.0, 0.0)); },
                     "terrain IO failure propagates");
  Throws([&] { (void)flatResult.Hillshade(0.0, -1.0); }, "negative sun elevation rejected");
  Throws([&] { (void)flatResult.Hillshade(std::numeric_limits<double>::quiet_NaN(), 45.0); },
         "NaN sun azimuth rejected");
  Throws([&] { (void)flatResult.Hillshade(361.0, 45.0); }, "out-of-range sun azimuth rejected");
  std::stop_source stopSource;
  stopSource.request_stop();
  ThrowsRuntimeError([&] { (void)terrain::CalculateDerivatives(flat, terrain::Point(0.0, 0.0), stopSource.get_token()); },
                     "cancelled derivative is rejected");
  LambdaSurface changing(info, [](terrain::Point const &) { return HeightReading(0.0); });
  changing.ChangeInfoAfterRead(terrain::SurfaceInfo("synthetic", "2", terrain::Datum::Egm2008,
      "fixture", 1.0 / 3600.0, 1.0 / 3600.0));
  ThrowsRuntimeError([&] { (void)terrain::CalculateDerivatives(changing, terrain::Point(0.0, 0.0)); },
                     "changed terrain provenance is rejected");
  Throws([] { terrain::SurfaceInfo(" ", "1", terrain::Datum::Egm96, "", 1.0, 1.0); },
         "empty terrain dataset is rejected");
  Throws([] { terrain::SurfaceInfo("x", "1", terrain::Datum::Egm96, "", 0.0, 1.0); },
         "invalid terrain spacing is rejected");
  Throws([] { terrain::Reading(terrain::ReadingStatus::Available,
      std::numeric_limits<double>::quiet_NaN()); }, "available NaN reading rejected");
  Throws([] { terrain::Reading(terrain::ReadingStatus::NoTile, 0.0); }, "missing zero reading rejected");

  std::cout << "ExploreSense portable terrain geometry/grid/derivatives: " << g_checks << " checks passed\n";
  return 0;
}
