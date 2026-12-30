// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_copernicus_catalog.hpp"

namespace terrain
{
// Offline surface backed by a single immutable catalog lease. The catalog
// and its caches are used on one worker. No implicit downloads or fallback.
class CopernicusSurface final : public IElevationSurface
{
public:
  explicit CopernicusSurface(std::shared_ptr<CopernicusCatalog> catalog,
                             std::stop_token stop = {});
  SurfaceInfo GetInfo() const override { return m_info; }
  Spacing GetSpacingAt(Point const & point) const override;
  Reading GetElevation(Point const & point) const override;
private:
  Reading OwnedRow(TileKey key, std::size_t row, double longitude) const;
  Reading Cropped(Point const & point) const;
  Reading Closed(Point const & point) const;
  std::shared_ptr<CopernicusCatalog> m_catalog;
  SurfaceInfo m_info;
  std::stop_token m_stop;
};
}  // namespace terrain
