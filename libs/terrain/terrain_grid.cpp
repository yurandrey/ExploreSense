// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_grid.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <stdexcept>
#include <utility>

namespace terrain
{
namespace
{
bool IsFinite(double value)
{
  return std::isfinite(value);
}

bool IsValidDatum(Datum datum)
{
  switch (datum)
  {
  case Datum::Unknown:
  case Datum::Egm96:
  case Datum::Egm2008:
  case Datum::Wgs84Ellipsoid:
    return true;
  }
  return false;
}

double GridIndex(double coordinate, std::size_t size)
{
  double const index = std::clamp(coordinate, 0.0, static_cast<double>(size - 1));
  double const nearest = std::rint(index);
  // Compensate floating-point coordinate conversion at exact grid nodes.
  return std::abs(index - nearest) <= 1e-9 ? nearest : index;
}

double Weighted(std::int16_t height, double weight)
{
  if (weight == 0.0)
    return 0.0;
  if (height == Grid::kNoData)
    return std::numeric_limits<double>::quiet_NaN();
  return static_cast<double>(height) * weight;
}
}  // namespace

Grid::Grid(double south, double west, double north, double east, std::size_t rows,
           std::size_t columns, Datum datum, std::vector<std::int16_t> heights)
  : m_south(south)
  , m_west(west)
  , m_north(north)
  , m_east(east)
  , m_rows(rows)
  , m_columns(columns)
  , m_datum(datum)
  , m_heights(std::move(heights))
{
  if (!IsFinite(south) || !IsFinite(west) || !IsFinite(north) || !IsFinite(east) ||
      south < -90.0 || north > 90.0 || west < -180.0 || east > 180.0 || south >= north ||
      west >= east || rows < 2 || rows > kMaxSide || columns < 2 || columns > kMaxSide ||
      !IsValidDatum(datum) || m_heights.size() != rows * columns)
    throw std::invalid_argument("Invalid DEM grid");
}

double Grid::LatitudeSpacing() const
{
  return (m_north - m_south) / static_cast<double>(m_rows - 1);
}

double Grid::LongitudeSpacing() const
{
  return (m_east - m_west) / static_cast<double>(m_columns - 1);
}

double Grid::LatitudeAt(std::size_t row) const
{
  if (row >= m_rows)
    throw std::out_of_range("DEM row");
  return row == m_rows - 1 ? m_south : m_north - static_cast<double>(row) * LatitudeSpacing();
}

double Grid::LongitudeAt(std::size_t column) const
{
  if (column >= m_columns)
    throw std::out_of_range("DEM column");
  return column == m_columns - 1 ? m_east : m_west + static_cast<double>(column) * LongitudeSpacing();
}

std::int16_t Grid::SampleAt(std::size_t row, std::size_t column) const
{
  if (row >= m_rows || column >= m_columns)
    throw std::out_of_range("DEM node");
  return m_heights[row * m_columns + column];
}

double Grid::HeightAt(std::size_t row, std::size_t column) const
{
  std::int16_t const value = SampleAt(row, column);
  return value == kNoData ? std::numeric_limits<double>::quiet_NaN() : static_cast<double>(value);
}

bool Grid::Contains(double latitude, double longitude) const
{
  return IsFinite(latitude) && IsFinite(longitude) && latitude >= m_south && latitude <= m_north &&
         longitude >= m_west && longitude <= m_east;
}

double Grid::Height(double latitude, double longitude) const
{
  if (!Contains(latitude, longitude))
    return std::numeric_limits<double>::quiet_NaN();

  double const y = GridIndex((m_north - latitude) / (m_north - m_south) * static_cast<double>(m_rows - 1), m_rows);
  double const x = GridIndex((longitude - m_west) / (m_east - m_west) * static_cast<double>(m_columns - 1), m_columns);
  std::size_t const row = std::min(static_cast<std::size_t>(std::floor(y)), m_rows - 2);
  std::size_t const column = std::min(static_cast<std::size_t>(std::floor(x)), m_columns - 2);
  double const fy = y - static_cast<double>(row);
  double const fx = x - static_cast<double>(column);

  double const a = Weighted(m_heights[row * m_columns + column], (1.0 - fy) * (1.0 - fx));
  double const b = Weighted(m_heights[row * m_columns + column + 1], (1.0 - fy) * fx);
  double const d = Weighted(m_heights[(row + 1) * m_columns + column], fy * (1.0 - fx));
  double const e = Weighted(m_heights[(row + 1) * m_columns + column + 1], fy * fx);
  return a + b + d + e;
}
}  // namespace terrain
