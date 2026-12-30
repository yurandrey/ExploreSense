// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_copernicus_record.hpp"

namespace terrain
{
// Restricted Copernicus classic GeoTIFF importer, not a generic TIFF API.
// Decodes native Float32 samples losslessly, including explicitly missing
// cropped south/east nodes. Product provenance is supplied by the caller;
// neither sample values nor optional CRS tags authenticate the release.
// Source must be an immutable opened resource.
class CopernicusImportGrid final : public IRegularNodeGrid
{
public:
  static constexpr std::uint64_t kMaxFileBytes = 128ULL * 1024 * 1024;
  static CopernicusImportGrid Read(IHeightBlockReader const & reader, TileKey key,
      CopernicusProduct product, CopernicusLayout layout, std::stop_token stop = {});
  Datum GetDatum() const override { return Datum::Egm2008; }
  std::size_t Rows() const override { return m_rows; }
  std::size_t Columns() const override { return m_columns; }
  double LatitudeAt(std::size_t row) const override;
  double LongitudeAt(std::size_t column) const override;
  double HeightAt(std::size_t row, std::size_t column) const override;
private:
  CopernicusImportGrid(TileKey key, std::size_t rows, std::size_t columns,
      std::vector<float> values);
  TileKey m_key;
  std::size_t m_rows, m_columns;
  std::vector<float> m_values;
};

// TIFF predictor 3: byte-plane accumulation followed by MSB-first
// reconstruction, independent of TIFF endianness.
void UndoFloatPredictor(std::span<std::uint8_t> row);
}  // namespace terrain
