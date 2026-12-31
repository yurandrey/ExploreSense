// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_derivatives.hpp"

#include <cstdint>
#include <limits>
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
// Standard XYZ tiles: z=0 is the world, x eastwards, y southwards.
// The map adapter must translate the engine's tile indices explicitly.
// Pixel centers are inverse Web Mercator; stencils use local DEM spacing,
// never screen-pixel spacing. No downsampling/antialiasing yet.
// Fixed map lighting is independent of wall clock. For solar lighting
// the request carries one exact UTC instant for every tile in a frame.
inline constexpr std::int64_t kFixedMapLighting=std::numeric_limits<std::int64_t>::min();
bool ValidMapLightingTime(std::int64_t utcMs);
struct MapRasterRequest
{
  int zoom, x, y, side;
  double azimuthDegrees, elevationDegrees;
  std::int64_t solarUtcMs=kFixedMapLighting;
  void Validate() const;
  Point PointAt(int row, int column) const;
};
// Explicit stable bridge codes. The shaded variants reuse the same
// derivative sample as their plain color palette.
enum class MapRasterLayer { Slope=0, Aspect=1, Hillshade=2, ShadedSlope=3, ShadedAspect=4 };
bool IsMapRasterLayer(MapRasterLayer layer);

// Bounded row window in a single tile, north-up, row-major. Caller holds
// one immutable dataset lease across windows. No partial result on failure.
std::vector<RasterPixel> CalculateMapRasterRows(IElevationSurface const & surface,
    MapRasterRequest const & request, int firstRow, int rowCount, std::stop_token stop = {});
// Provenance accompanies every mixed-source pixel. No source for an
// unavailable result; otherwise one entire derivative stencil supplies it.
using RasterSource = TerrainSampleSource;
struct SourcedRasterPixel
{
  RasterPixel pixel;
  RasterSource source;
};
// Geographic illumination is independent of XYZ and has no DEM access.
// Fixed light or one UTC instant for the entire batch; same local
// Lambertian incidence as existing map raster, not terrain cast shadows.
struct TerrainLighting
{
  double azimuthDegrees=315, elevationDegrees=45;
  std::int64_t solarUtcMs=kFixedMapLighting;
  void Validate() const;
};
std::vector<SourcedRasterPixel> IlluminateTerrainField(TerrainField const & field,
    TerrainLighting const & lighting,std::stop_token stop = {});
std::vector<SourcedRasterPixel> CalculatePreferredMapRasterRows(IElevationSurface const & fine,
    IElevationSurface const & coarse,MapRasterRequest const & request,int firstRow,int rowCount,
    std::stop_token stop = {});
// Straight ARGB8888 preview palette; no-data and missing tiles transparent.
// Renderer controls opacity, blending, filtering and final style.
std::uint32_t MapRasterArgb(MapRasterLayer layer, RasterPixel const & pixel);
// Legend values: degrees for slope/aspect, percent for hillshade.
// Aspect -1 denotes flat ground. Colors are straight ARGB, before map
// opacity; shadow equals lit for non-composite modes. No DEM access.
struct MapRasterLegendEntry
{
  int value;
  std::uint32_t litArgb, shadowArgb;
};
std::vector<MapRasterLegendEntry> MapRasterLegend(MapRasterLayer layer);
}  // namespace terrain
