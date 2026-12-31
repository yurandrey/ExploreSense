// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_raster.hpp"
#include "terrain/terrain_astronomy.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <limits>
#include <numbers>
#include <stdexcept>
#include <utility>

namespace terrain
{
Raster::Raster(SurfaceInfo info, Spacing spacing, Point origin, int rows, int columns,
               double azimuth, double elevation)
  : m_info(std::move(info)), m_spacing(spacing), m_origin(origin), m_rows(rows),
    m_columns(columns), m_azimuth(azimuth), m_elevation(elevation),
    m_pixels(static_cast<std::size_t>(rows * columns))
{}

Point Raster::Coordinate(int row, int column) const
{
  double lon = m_origin.longitude() + column * m_spacing.longitudeDegrees;
  if (lon >= 180.0)
    lon -= 360.0;
  if (lon < -180.0)
    lon += 360.0;
  return {m_origin.latitude() - row * m_spacing.latitudeDegrees, lon};
}

std::size_t Raster::Index(int row, int column) const
{
  if (row < 0 || row >= m_rows || column < 0 || column >= m_columns)
    throw std::out_of_range("Terrain raster pixel");
  return static_cast<std::size_t>(row * m_columns + column);
}

Point Raster::PointAt(int row, int column) const
{
  (void)Index(row, column);
  return Coordinate(row, column);
}

RasterPixel const & Raster::PixelAt(int row, int column) const
{
  return m_pixels.at(Index(row, column));
}

Raster Raster::Calculate(IElevationSurface const & surface, Point const & origin,
                         int rows, int columns, double azimuth, double elevation,
                         std::stop_token stop)
{
  if (rows < 1 || rows > kMaxSide || columns < 1 || columns > kMaxSide ||
      !(azimuth >= 0.0 && azimuth <= 360.0) || !(elevation >= 0.0 && elevation <= 90.0))
    throw std::invalid_argument("Invalid terrain raster request");
  CheckCancelled(stop);
  auto const info = surface.GetInfo();
  auto const spacing = surface.GetSpacingAt(origin);
  Spacing const checked(spacing.latitudeDegrees, spacing.longitudeDegrees);
  double const dy = checked.latitudeDegrees, dx = checked.longitudeDegrees;
  if (dy > 1.0 || dx > 1.0 || origin.latitude() - (rows - 1) * dy < -90.0 ||
      (columns + 1) * dx >= 360.0 || origin.latitude() - dy == origin.latitude() ||
      origin.longitude() + dx == origin.longitude())
    throw std::invalid_argument("Unsupported terrain raster geometry");

  Raster result(info, checked, origin, rows, columns, azimuth, elevation);
  // A single window may not straddle native resolution transitions.
  for (int row = 0; row < rows; ++row)
    for (int col = 0; col < columns; ++col)
    {
      CheckCancelled(stop);
      auto const local = surface.GetSpacingAt(result.Coordinate(row, col));
      if (local.latitudeDegrees != dy || local.longitudeDegrees != dx)
        throw std::invalid_argument("Split terrain raster at spacing transition");
    }

  auto const width = static_cast<std::size_t>(columns + 2);
  std::vector<Reading> top(width), middle(width), bottom(width);
  auto readRow = [&](int row, std::vector<Reading> & buffer)
  {
    double const lat = origin.latitude() - row * dy;
    bool const supported = std::abs(lat) < 90.0;
    for (int col = -1; col <= columns; ++col)
    {
      CheckCancelled(stop);
      if (supported)
      {
        auto const reading = surface.GetElevation(result.Coordinate(row, col));
        buffer[static_cast<std::size_t>(col + 1)] = Reading(reading.status, reading.heightMeters);
        CheckCancelled(stop);
      }
    }
    return supported;
  };

  bool topValid = readRow(-1, top);
  bool middleValid = readRow(0, middle);
  std::array<Reading, 9> stencil{};
  float const nan = std::numeric_limits<float>::quiet_NaN();
  for (int row = 0; row < rows; ++row)
  {
    bool const bottomValid = readRow(row + 1, bottom);
    for (int col = 0; col < columns; ++col)
    {
      CheckCancelled(stop);
      auto & pixel = result.m_pixels[result.Index(row, col)];
      if (!(topValid && middleValid && bottomValid))
      {
        pixel = {DerivativeStatus::UnsupportedGeometry, nan, nan, nan};
        continue;
      }
      std::copy_n(top.begin() + col, 3, stencil.begin());
      std::copy_n(middle.begin() + col, 3, stencil.begin() + 3);
      std::copy_n(bottom.begin() + col, 3, stencil.begin() + 6);
      auto const d = EvaluateDerivatives(info, checked, result.Coordinate(row, col), stencil);
      float const aspect = static_cast<float>(d.aspectDegrees);
      pixel = {d.status, static_cast<float>(d.slopeDegrees),
               aspect == 360.0f ? 0.0f : aspect, static_cast<float>(d.Hillshade(azimuth, elevation))};
    }
    top.swap(middle);
    middle.swap(bottom);
    topValid = middleValid;
    middleValid = bottomValid;
  }
  CheckCancelled(stop);
  if (!(info == surface.GetInfo()))
    throw std::runtime_error("Terrain source changed during raster");
  CheckCancelled(stop);
  return result;
}
bool ValidMapLightingTime(std::int64_t utcMs)
{
  return utcMs==kFixedMapLighting ||
      (utcMs>=astronomy::kMinUtcMs && utcMs<=astronomy::kMaxUtcMs);
}

void TerrainLighting::Validate() const
{
  if(!(azimuthDegrees>=0 && azimuthDegrees<=360) ||
     !(elevationDegrees>=0 && elevationDegrees<=90) || !ValidMapLightingTime(solarUtcMs))
    throw std::invalid_argument("Invalid terrain lighting");
}

void MapRasterRequest::Validate() const
{
  TerrainLighting{azimuthDegrees,elevationDegrees,solarUtcMs}.Validate();
  if (zoom < 0 || zoom > 22 || side < 1 || side > Raster::kMaxSide)
    throw std::invalid_argument("Invalid map raster request");
  int const count = 1 << zoom;
  if (x < 0 || y < 0 || x >= count || y >= count)
    throw std::invalid_argument("Invalid XYZ tile");
}

Point MapRasterRequest::PointAt(int row, int column) const
{
  Validate();
  if (row < 0 || row >= side || column < 0 || column >= side)
    throw std::out_of_range("Map raster pixel");
  double const n = static_cast<double>(1 << zoom);
  double const u = (x + (column + 0.5) / side) / n;
  double const v = (y + (row + 0.5) / side) / n;
  // Same inverse spherical Mercator as the engine's YToLat, expressed
  // without its renderer/base dependencies. CoMaps y points north.
  double constexpr pi = std::numbers::pi_v<double>;
  return {2.0 * std::atan(std::tanh(0.5 * pi * (1.0 - 2.0 * v))) * 180.0 / pi,
          360.0 * u - 180.0};
}

namespace
{
template <typename Sample>
RasterPixel LitPixel(Sample const & d,Point const & point,TerrainLighting const & lighting)
{
  double light=std::numeric_limits<double>::quiet_NaN();
  if(d.status==DerivativeStatus::Available)
  {
    if(lighting.solarUtcMs==kFixedMapLighting)
      light=d.Hillshade(lighting.azimuthDegrees,lighting.elevationDegrees);
    else
    {
      auto const sun=astronomy::Position(astronomy::Body::Sun,point.latitude(),
          point.longitude(),lighting.solarUtcMs);
      // Local direct-beam incidence, not cast shadows or actual
      // irradiance. No direct beam below the geometric horizon.
      light=sun.altitudeDeg<=0?0:d.Hillshade(
          std::isfinite(sun.azimuthDeg)?sun.azimuthDeg:0,
          std::clamp(sun.altitudeDeg,0.0,90.0));
    }
  }
  float const aspect = static_cast<float>(d.aspectDegrees);
  return {d.status, static_cast<float>(d.slopeDegrees),
      aspect == 360.0f ? 0.0f : aspect,static_cast<float>(light)};
}
RasterPixel MapPixel(DerivativeResult const & d,Point const & point,MapRasterRequest const & request)
{
  return LitPixel(d,point,{request.azimuthDegrees,request.elevationDegrees,request.solarUtcMs});
}
}  // namespace

std::vector<SourcedRasterPixel> IlluminateTerrainField(TerrainField const & field,
    TerrainLighting const & lighting,std::stop_token stop)
{
  lighting.Validate();
  CheckCancelled(stop);
  auto const points=field.Points();
  auto const samples=field.Samples();
  std::vector<SourcedRasterPixel> result;
  result.reserve(samples.size());
  for(std::size_t i=0;i<samples.size();++i)
  {
    CheckCancelled(stop);
    result.push_back({LitPixel(samples[i],points[i],lighting),samples[i].source});
  }
  CheckCancelled(stop);
  return result;
}

std::vector<RasterPixel> CalculateMapRasterRows(IElevationSurface const & surface,
    MapRasterRequest const & request, int firstRow, int rowCount, std::stop_token stop)
{
  request.Validate();
  if (firstRow < 0 || firstRow >= request.side || rowCount < 1 || rowCount > request.side - firstRow)
    throw std::invalid_argument("Invalid map raster row window");
  CheckCancelled(stop);
  auto const info = surface.GetInfo();
  std::vector<RasterPixel> result;
  result.reserve(static_cast<std::size_t>(rowCount * request.side));
  for (int row = firstRow; row < firstRow + rowCount; ++row)
    for (int col = 0; col < request.side; ++col)
    {
      CheckCancelled(stop);
      auto const point=request.PointAt(row,col);
      auto const d=CalculateDerivatives(surface,point,stop);
      result.push_back(MapPixel(d,point,request));
    }
  if (!(info == surface.GetInfo()))
    throw std::runtime_error("Terrain source changed during map raster");
  CheckCancelled(stop);
  return result;
}

std::vector<SourcedRasterPixel> CalculatePreferredMapRasterRows(IElevationSurface const & fine,
    IElevationSurface const & coarse,MapRasterRequest const & request,int firstRow,int rowCount,
    std::stop_token stop)
{
  request.Validate();
  if(firstRow<0 || firstRow>=request.side || rowCount<1 || rowCount>request.side-firstRow)
    throw std::invalid_argument("Invalid preferred raster rows");
  CheckCancelled(stop);
  auto const a=fine.GetInfo(),b=coarse.GetInfo();
  if(a.datum!=Datum::Egm2008 || b.datum!=Datum::Egm2008 ||
     !(a.latitudeSpacingDegrees<b.latitudeSpacingDegrees))
    throw std::invalid_argument("Invalid preferred raster sources");
  std::vector<SourcedRasterPixel> result;
  result.reserve(static_cast<std::size_t>(rowCount*request.side));
  for(int row=firstRow;row<firstRow+rowCount;++row)
    for(int col=0;col<request.side;++col)
    {
      CheckCancelled(stop);
      auto const point=request.PointAt(row,col);
      auto const chosen=CalculatePreferredDerivatives(fine,coarse,point,stop);
      result.push_back({MapPixel(chosen.result,point,request),
          !chosen.result.IsAvailable()?RasterSource::Unavailable:
          chosen.coarse?RasterSource::Fallback:RasterSource::Primary});
    }
  if(!(a==fine.GetInfo()) || !(b==coarse.GetInfo()))
    throw std::runtime_error("Preferred raster source changed");
  CheckCancelled(stop);
  return result;
}

bool IsMapRasterLayer(MapRasterLayer layer)
{
  switch(layer)
  {
  case MapRasterLayer::Slope:
  case MapRasterLayer::Aspect:
  case MapRasterLayer::Hillshade:
  case MapRasterLayer::ShadedSlope:
  case MapRasterLayer::ShadedAspect:
    return true;
  }
  return false;
}

std::uint32_t MapRasterArgb(MapRasterLayer layer, RasterPixel const & pixel)
{
  if (!IsMapRasterLayer(layer))
    throw std::invalid_argument("Unknown map raster layer");
  if (pixel.status != DerivativeStatus::Available)
    return 0;
  auto const rgb = [](int r, int g, int b) {
    return 0xff000000u | (static_cast<std::uint32_t>(r) << 16) |
        (static_cast<std::uint32_t>(g) << 8) | static_cast<std::uint32_t>(b);
  };
  auto const rounded = [](double x) { return static_cast<int>(std::lround(x)); };
  switch (layer)
  {
  case MapRasterLayer::ShadedSlope:
  case MapRasterLayer::ShadedAspect:
  {
    // Multiplicative brightness in display RGB: retain the base palette's
    // hue, keep shadows readable, avoid a second derivative pass and
    // avoid blending an opaque grayscale image over the thematic colors.
    if (!(pixel.hillshade >= 0.0f && pixel.hillshade <= 1.0f))
      throw std::invalid_argument("Invalid hillshade");
    auto const color=MapRasterArgb(layer==MapRasterLayer::ShadedSlope ?
        MapRasterLayer::Slope : MapRasterLayer::Aspect,pixel);
    double const light=0.55+0.45*static_cast<double>(pixel.hillshade);
    return rgb(rounded(static_cast<double>((color>>16)&255u)*light),
               rounded(static_cast<double>((color>>8)&255u)*light),
               rounded(static_cast<double>(color&255u)*light));
  }
  case MapRasterLayer::Hillshade:
  {
    if (!(pixel.hillshade >= 0.0f && pixel.hillshade <= 1.0f))
      throw std::invalid_argument("Invalid hillshade");
    int const gray = rounded(static_cast<double>(pixel.hillshade) * 255.0);
    return rgb(gray, gray, gray);
  }
  case MapRasterLayer::Slope:
  {
    if (!(pixel.slopeDegrees >= 0.0f && pixel.slopeDegrees <= 90.0f))
      throw std::invalid_argument("Invalid slope");
    double const t = static_cast<double>(pixel.slopeDegrees) / 45.0;
    if (t <= 1.0) return rgb(rounded(48 + 207 * t), rounded(150 + 75 * t), 64);
    return rgb(255, rounded(225 - 180 * (t - 1)), 64);
  }
  case MapRasterLayer::Aspect:
  {
    if (std::isnan(pixel.aspectDegrees)) return rgb(160,160,160);
    if (!(pixel.aspectDegrees >= 0.0f && pixel.aspectDegrees < 360.0f))
      throw std::invalid_argument("Invalid aspect");
    double const h = static_cast<double>(pixel.aspectDegrees) / 60.0;
    int const x = rounded(180 * (1 - std::abs(std::fmod(h, 2.0) - 1)));
    switch (static_cast<int>(h))
    {
    case 0: return rgb(220,40+x,40);
    case 1: return rgb(40+x,220,40);
    case 2: return rgb(40,220,40+x);
    case 3: return rgb(40,40+x,220);
    case 4: return rgb(40+x,40,220);
    case 5: return rgb(220,40,40+x);
    }
    break;
  }
  }
  throw std::invalid_argument("Invalid map raster color");
}
std::vector<MapRasterLegendEntry> MapRasterLegend(MapRasterLayer layer)
{
  if(!IsMapRasterLayer(layer)) throw std::invalid_argument("Invalid legend layer");
  std::vector<MapRasterLegendEntry> entries;
  bool const aspect=layer==MapRasterLayer::Aspect || layer==MapRasterLayer::ShadedAspect;
  bool const shaded=layer==MapRasterLayer::ShadedSlope || layer==MapRasterLayer::ShadedAspect;
  auto add=[&](int value,RasterPixel pixel) {
    auto const lit=MapRasterArgb(layer,pixel);
    if(shaded) pixel.hillshade=0;
    entries.push_back({value,lit,MapRasterArgb(layer,pixel)});
  };
  if(layer==MapRasterLayer::Hillshade)
  {
    for(int value=0;value<=100;value+=25)
      add(value,{DerivativeStatus::Available,0,0,static_cast<float>(value)/100.0f});
  }
  else if(aspect)
  {
    for(int value=0;value<360;value+=45)
      add(value,{DerivativeStatus::Available,30,static_cast<float>(value),1});
    add(-1,{DerivativeStatus::Available,0,std::numeric_limits<float>::quiet_NaN(),1});
  }
  else
    for(int value=0;value<=90;value+=15)
      add(value,{DerivativeStatus::Available,static_cast<float>(value),0,1});
  return entries;
}
}  // namespace terrain
