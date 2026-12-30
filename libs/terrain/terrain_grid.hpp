// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <limits>
#include <vector>

namespace terrain
{
enum class Datum
{
  Unknown,
  Egm96,
  Egm2008,
  Wgs84Ellipsoid
};

// Read-only regular node grid; permits floating point provider heights without
// converting them to the legacy signed-integer representation.
class IRegularNodeGrid
{
public:
  virtual ~IRegularNodeGrid() = default;
  virtual Datum GetDatum() const = 0;
  virtual std::size_t Rows() const = 0;
  virtual std::size_t Columns() const = 0;
  virtual double LatitudeAt(std::size_t row) const = 0;
  virtual double LongitudeAt(std::size_t column) const = 0;
  virtual double HeightAt(std::size_t row, std::size_t column) const = 0;
};

// Immutable regular geographic DEM grid. Rows run north to south, columns
// west to east, and both closed tile boundaries contain sample nodes.
// Heights are signed integer metres in the declared vertical datum.
class Grid final : public IRegularNodeGrid
{
public:
  static constexpr std::int16_t kNoData = std::numeric_limits<std::int16_t>::min();
  static constexpr std::size_t kMaxSide = 3601;

  Grid(double south, double west, double north, double east, std::size_t rows,
       std::size_t columns, Datum datum, std::vector<std::int16_t> heights);

  Datum GetDatum() const override { return m_datum; }
  std::size_t Rows() const override { return m_rows; }
  std::size_t Columns() const override { return m_columns; }
  double LatitudeSpacing() const;
  double LongitudeSpacing() const;

  double LatitudeAt(std::size_t row) const override;
  double LongitudeAt(std::size_t column) const override;
  std::int16_t SampleAt(std::size_t row, std::size_t column) const;
  double HeightAt(std::size_t row, std::size_t column) const override;
  bool Contains(double latitude, double longitude) const;

  // Bilinear interpolation. A missing node with positive weight makes the
  // result unknown. Zero-weight nodes are not required at edges/vertices.
  // Outside coverage and no-data return NaN, never zero or extrapolation.
  double Height(double latitude, double longitude) const;

private:
  double m_south;
  double m_west;
  double m_north;
  double m_east;
  std::size_t m_rows;
  std::size_t m_columns;
  Datum m_datum;
  std::vector<std::int16_t> m_heights;
};
}  // namespace terrain
