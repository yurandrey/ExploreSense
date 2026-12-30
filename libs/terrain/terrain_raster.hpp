// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_derivatives.hpp"

#include <vector>

namespace terrain
{
struct RasterPixel
{
  DerivativeStatus status;
  float slopeDegrees;
  float aspectDegrees;
  float hillshade;
};

// Pixel-center geographic raster, north-up. Rendering, palettes and
// projection are deliberately outside the numeric kernel.
class Raster
{
public:
  static constexpr int kMaxSide = 256;
  static Raster Calculate(IElevationSurface const & surface, Point const & origin,
                          int rows, int columns, double azimuth, double elevation,
                          std::stop_token stop = {});

  SurfaceInfo const & Source() const { return m_info; }
  Spacing const & SampleSpacing() const { return m_spacing; }
  Point const & Origin() const { return m_origin; }
  int Rows() const { return m_rows; }
  int Columns() const { return m_columns; }
  double Azimuth() const { return m_azimuth; }
  double Elevation() const { return m_elevation; }
  Point PointAt(int row, int column) const;
  RasterPixel const & PixelAt(int row, int column) const;

private:
  Raster(SurfaceInfo info, Spacing spacing, Point origin, int rows, int columns,
         double azimuth, double elevation);
  Point Coordinate(int row, int column) const;
  std::size_t Index(int row, int column) const;

  SurfaceInfo m_info;
  Spacing m_spacing;
  Point m_origin;
  int m_rows, m_columns;
  double m_azimuth, m_elevation;
  std::vector<RasterPixel> m_pixels;
};
}  // namespace terrain
