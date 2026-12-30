// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_raster.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <limits>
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
}  // namespace terrain
