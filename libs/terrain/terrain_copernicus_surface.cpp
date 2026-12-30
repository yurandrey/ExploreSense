// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_copernicus_surface.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <stdexcept>
#include <utility>

namespace terrain
{
namespace
{
Reading Missing(ReadingStatus status)
{
  return {status, std::numeric_limits<double>::quiet_NaN()};
}

Reading Blend(Reading a, Reading b, double f)
{
  if (f == 0.0) return a;
  if (f == 1.0) return b;
  if (a.status == ReadingStatus::NoTile || b.status == ReadingStatus::NoTile)
    return Missing(ReadingStatus::NoTile);
  if (!a.IsAvailable() || !b.IsAvailable()) return Missing(ReadingStatus::NoData);
  return {ReadingStatus::Available, a.heightMeters * (1.0 - f) + b.heightMeters * f};
}

double Snap(double value)
{
  double const nearest = std::round(value);
  return std::abs(value - nearest) < 1e-9 ? nearest : value;
}

int East(int west) { return west == 179 ? -180 : west + 1; }
int West(int west) { return west == -180 ? 179 : west - 1; }
double Inside(TileKey key, double lon) { return key.West() == 179 && lon == -180.0 ? 180.0 : lon; }

// Metadata is exposed as ordinary UTF-8 by the shared surface interface.
// Unpaired UTF-16 surrogates have no valid Unicode scalar; fail explicitly.
std::string Utf8(std::u16string const & units)
{
  std::string out;
  auto append = [&](std::uint32_t c) { out.push_back(static_cast<char>(c)); };
  for (std::size_t i = 0; i < units.size(); ++i)
  {
    std::uint32_t c = units[i];
    if (c >= 0xd800 && c <= 0xdbff)
    {
      if (++i >= units.size() || units[i] < 0xdc00 || units[i] > 0xdfff)
        throw std::invalid_argument("Invalid Unicode metadata");
      c = 0x10000 + ((c - 0xd800) << 10) + (static_cast<std::uint32_t>(units[i]) - 0xdc00);
    }
    else if (c >= 0xdc00 && c <= 0xdfff)
      throw std::invalid_argument("Invalid Unicode metadata");
    if (c < 0x80) append(c);
    else if (c < 0x800)
    {
      append(0xc0 | (c >> 6)); append(0x80 | (c & 63));
    }
    else if (c < 0x10000)
    {
      append(0xe0 | (c >> 12)); append(0x80 | ((c >> 6) & 63)); append(0x80 | (c & 63));
    }
    else
    {
      append(0xf0 | (c >> 18)); append(0x80 | ((c >> 12) & 63));
      append(0x80 | ((c >> 6) & 63)); append(0x80 | (c & 63));
    }
  }
  return out;
}

SurfaceInfo Info(std::shared_ptr<CopernicusCatalog> const & catalog)
{
  if (!catalog) throw std::invalid_argument("Missing Copernicus catalog");
  auto const & manifest = catalog->Manifest();
  std::string dataset = manifest.Product() == CopernicusProduct::Glo30 ?
      "Copernicus GLO30" : "Copernicus GLO90";
  dataset += manifest.Layout() == CopernicusLayout::CroppedCog ? " COG" : " DGED";
  double const step = 1.0 / static_cast<double>(CopernicusRows(manifest.Product()) - 1);
  return {dataset, Utf8(manifest.Release()), Datum::Egm2008, Utf8(manifest.Attribution()), step, step};
}
}  // namespace

CopernicusSurface::CopernicusSurface(std::shared_ptr<CopernicusCatalog> catalog, std::stop_token stop)
  : m_catalog(std::move(catalog)), m_info(Info(m_catalog)), m_stop(stop)
{
  CheckCancelled(m_stop);
}

Spacing CopernicusSurface::GetSpacingAt(Point const & point) const
{
  auto const product = m_catalog->Manifest().Product();
  double const dy = m_info.latitudeSpacingDegrees;
  int const first = std::max(-90, static_cast<int>(std::ceil(std::max(-90.0, point.latitude() - dy))) - 1);
  int const last = std::min(89, static_cast<int>(std::floor(std::min(90.0, point.latitude() + dy))));
  double dx = 0.0;
  for (int s = first; s <= last; ++s)
    dx = std::max(dx, 1.0 / static_cast<double>(CopernicusColumns(product, TileKey(s, 0)) - 1));
  return {dy, dx};
}

Reading CopernicusSurface::GetElevation(Point const & point) const
{
  CheckCancelled(m_stop);
  return m_catalog->Manifest().Layout() == CopernicusLayout::CroppedCog ? Cropped(point) : Closed(point);
}

Reading CopernicusSurface::OwnedRow(TileKey key, std::size_t row, double longitude) const
{
  auto const n = CopernicusColumns(m_catalog->Manifest().Product(), key) - 1;
  double const x = Snap((Inside(key, longitude) - key.West()) * static_cast<double>(n));
  if (!(x >= 0.0 && x <= static_cast<double>(n)))
    throw std::runtime_error("Invalid COG longitude");
  auto const c = static_cast<std::size_t>(std::floor(x));
  TileKey const east(key.South(), East(key.West()));
  if (c == n) return m_catalog->Sample(east, row, 0, m_stop);
  auto const a = m_catalog->Sample(key, row, c, m_stop);
  double const f = x - static_cast<double>(c);
  if (f == 0.0) return a;
  auto const b = c + 1 == n ? m_catalog->Sample(east, row, 0, m_stop) :
                             m_catalog->Sample(key, row, c + 1, m_stop);
  return Blend(a, b, f);
}

Reading CopernicusSurface::Cropped(Point const & point) const
{
  double const lat = point.latitude(), lon = point.longitude();
  if (lat == -90.0) return Missing(ReadingStatus::NoData);
  int const south = static_cast<int>(std::ceil(lat)) - 1;
  int const west = static_cast<int>(std::floor(lon));
  TileKey const key(south, west);
  auto const n = CopernicusRows(m_catalog->Manifest().Product()) - 1;
  double const y = Snap((south + 1 - lat) * static_cast<double>(n));
  auto const row = static_cast<std::size_t>(std::floor(y));
  if (row == n)
    return south == -90 ? Missing(ReadingStatus::NoData) : OwnedRow(TileKey(south - 1, west), 0, lon);
  auto const a = OwnedRow(key, row, lon);
  double const f = y - static_cast<double>(row);
  if (f == 0.0) return a;
  auto const b = row + 1 < n ? OwnedRow(key, row + 1, lon) :
      south == -90 ? Missing(ReadingStatus::NoData) : OwnedRow(TileKey(south - 1, west), 0, lon);
  return Blend(a, b, f);
}

Reading CopernicusSurface::Closed(Point const & point) const
{
  double const lat = point.latitude(), lon = point.longitude();
  int const south = std::min(89, static_cast<int>(std::floor(lat)));
  int const west = static_cast<int>(std::floor(lon));
  bool const southEdge = lat == south && south > -90;
  bool const westEdge = lon == west;
  std::vector<TileKey> candidates{TileKey(south, west)};
  if (southEdge) candidates.emplace_back(south - 1, west);
  if (westEdge) candidates.emplace_back(south, West(west));
  if (southEdge && westEdge) candidates.emplace_back(south - 1, West(west));
  auto const product = m_catalog->Manifest().Product();
  for (auto const key : candidates)
  {
    if (!m_catalog->Contains(key)) continue;
    auto const nr = CopernicusRows(product) - 1, nc = CopernicusColumns(product, key) - 1;
    double const y = Snap((key.South() + 1 - lat) * static_cast<double>(nr));
    double const x = Snap((Inside(key, lon) - key.West()) * static_cast<double>(nc));
    auto const row = std::min(nr - 1, static_cast<std::size_t>(std::floor(y)));
    auto const col = std::min(nc - 1, static_cast<std::size_t>(std::floor(x)));
    double const fy = y - static_cast<double>(row), fx = x - static_cast<double>(col);
    auto horizontal = [&](std::size_t r) {
      if (fx == 1.0) return m_catalog->Sample(key, r, col + 1, m_stop);
      auto const a = m_catalog->Sample(key, r, col, m_stop);
      return fx == 0.0 ? a : Blend(a, m_catalog->Sample(key, r, col + 1, m_stop), fx);
    };
    if (fy == 1.0) return horizontal(row + 1);
    auto const a = horizontal(row);
    return fy == 0.0 ? a : Blend(a, horizontal(row + 1), fy);
  }
  return Missing(ReadingStatus::NoTile);
}
}  // namespace terrain
