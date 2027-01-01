// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_copernicus_catalog.hpp"
#include "portable_hash/sha256.hpp"

#include <algorithm>
#include <set>
#include <stdexcept>
#include <tuple>

namespace terrain
{
namespace
{
std::shared_ptr<IHeightBlockReader const> RequireOpen(ICopernicusDirectory const & directory,
                                                     std::string const & name)
{
  auto reader = directory.Open(name);
  if (!reader) throw std::runtime_error("Declared DEM resource unavailable");
  return reader;
}

CopernicusManifest ReadManifest(std::shared_ptr<ICopernicusDirectory const> const & directory,
                               std::stop_token stop)
{
  CheckCancelled(stop);
  if (!directory) throw std::invalid_argument("Missing DEM directory");
  return CopernicusManifest::Read(*RequireOpen(*directory, "dataset.esd"), stop);
}

bool StageName(std::string const & name)
{
  return name.starts_with(".tile-") && name.ends_with(".tmp") && name.size() > 10 &&
         name.find_first_of("/\\") == std::string::npos && name.find('\0') == std::string::npos;
}
}  // namespace

bool TileKeyLess::operator()(TileKey a, TileKey b) const
{
  return std::pair(a.South(), a.West()) < std::pair(b.South(), b.West());
}

TileKey ParseRecordName(std::string_view name)
{
  if (name.size() != 12 || !name.ends_with(".estb") ||
      (name[0] != 'N' && name[0] != 'S') || (name[3] != 'E' && name[3] != 'W'))
    throw std::invalid_argument("Invalid DEM record name");
  auto digit = [](char c) {
    if (c < '0' || c > '9') throw std::invalid_argument("Invalid DEM record digit");
    return c - '0';
  };
  int const s = 10 * digit(name[1]) + digit(name[2]);
  int const w = 100 * digit(name[4]) + 10 * digit(name[5]) + digit(name[6]);
  TileKey const key(name[0] == 'S' ? -s : s, name[3] == 'W' ? -w : w);
  if (key.RecordName() != name) throw std::invalid_argument("Noncanonical DEM record name");
  return key;
}

CopernicusCatalog::CopernicusCatalog(std::shared_ptr<ICopernicusDirectory const> directory,
    std::size_t cacheBytes, std::stop_token stop)
  : m_directory(std::move(directory)), m_manifest(ReadManifest(m_directory, stop)), m_cache(cacheBytes)
{
  auto const entries = m_directory->List(kMaxEntries);
  if (entries.size() > kMaxEntries) throw std::runtime_error("DEM inventory limit exceeded");
  std::set<std::string> seen;
  bool manifestFound = false;
  m_coverage.budget = m_manifest.Budget();
  for (auto const & entry : entries)
  {
    CheckCancelled(stop);
    if (!entry.regular || !seen.insert(entry.name).second)
      throw std::runtime_error("Invalid DEM inventory entry");
    if (entry.name == "dataset.esd")
    {
      manifestFound = true;
      if (entry.size != m_manifest.Bytes().size()) throw std::runtime_error("Manifest size mismatch");
      continue;
    }
    if (StageName(entry.name))
    {
      if (++m_coverage.interruptedImports > 1024) throw std::runtime_error("Too many interrupted imports");
      continue;
    }
    auto const key = ParseRecordName(entry.name);
    if (m_records.size() >= kMaxTiles || entry.size > m_coverage.budget - m_coverage.recordBytes)
      throw std::runtime_error("DEM dataset quota exceeded");
    auto reader = RequireOpen(*m_directory, entry.name);
    if (reader->Size() != entry.size) throw std::runtime_error("DEM inventory size mismatch");
    auto const file = OpenCopernicusRecord(reader, m_manifest, key, stop);
    m_records.emplace(key, CatalogRecordInfo{entry.size, file->IndexHash()});
    m_coverage.recordBytes += entry.size;
  }
  if (!manifestFound || ReadManifest(m_directory, stop).Binding() != m_manifest.Binding())
    throw std::runtime_error("DEM manifest changed during inventory");
  for (auto const & [key, record] : m_records)
  {
    (void)record;
    m_coverage.tiles.push_back(key);
  }
  CheckCancelled(stop);
}

Sha256Digest CopernicusCatalog::ContentIdentity() const
{
  portable_hash::Sha256Stream hash;
  std::array<std::uint8_t,4> const domain{'E','S','I','4'};
  hash.Update(domain);
  hash.Update(m_manifest.Binding());
  for(auto const & [key,record]:m_records)
  {
    std::array<std::uint8_t,12> bytes{};
    auto const south=static_cast<unsigned>(key.South()+90);
    auto const west=static_cast<unsigned>(key.West()+180);
    bytes[0]=static_cast<std::uint8_t>(south>>8);bytes[1]=static_cast<std::uint8_t>(south);
    bytes[2]=static_cast<std::uint8_t>(west>>8);bytes[3]=static_cast<std::uint8_t>(west);
    for(std::size_t i=0;i<8;++i)
      bytes[4+i]=static_cast<std::uint8_t>(record.size>>(56-8*i));
    hash.Update(bytes);
    hash.Update(record.index);
  }
  return hash.Digest();
}

bool CopernicusCatalog::Contains(TileKey key) const { return m_records.contains(key); }

std::optional<CatalogRecordInfo> CopernicusCatalog::RecordInfo(TileKey key) const
{
  auto const it=m_records.find(key);
  if(it==m_records.end()) return std::nullopt;
  return it->second;
}

std::shared_ptr<HeightBlockFile const> CopernicusCatalog::Load(TileKey key, std::stop_token stop)
{
  CheckCancelled(stop);
  auto const record = m_records.find(key);
  if (record == m_records.end()) return {};
  auto const hit = std::find_if(m_open.begin(), m_open.end(), [key](auto const & x) { return x.key == key; });
  if (hit != m_open.end())
  {
    m_open.splice(m_open.begin(), m_open, hit);
    return hit->file;
  }
  auto reader = RequireOpen(*m_directory, key.RecordName());
  if (reader->Size() != record->second.size) throw std::runtime_error("DEM record size changed");
  auto file = OpenCopernicusRecord(reader, m_manifest, key, stop);
  if (file->IndexHash() != record->second.index) throw std::runtime_error("DEM record index changed");
  if (m_open.size() >= kMaxOpen) m_open.pop_back();
  m_open.push_front({key, file});
  return file;
}

Reading CopernicusCatalog::Sample(TileKey key, std::size_t row, std::size_t col, std::stop_token stop)
{
  CheckCancelled(stop);
  if (row >= CopernicusRows(m_manifest.Product()) || col >= CopernicusColumns(m_manifest.Product(), key))
    throw std::out_of_range("Copernicus sample");
  auto const file = Load(key, stop);
  double const nan = std::numeric_limits<double>::quiet_NaN();
  if (!file) return {ReadingStatus::NoTile, nan};
  auto const height = m_cache.HeightAt(file, row, col, stop);
  return std::isnan(height) ? Reading(ReadingStatus::NoData, nan) : Reading(ReadingStatus::Available, height);
}

void CopernicusCatalog::VerifyAll(std::stop_token stop)
{
  CheckCancelled(stop);
  // Read every block, bypassing sample cache.
  for (auto const & key : m_coverage.tiles)
    Load(key, stop)->VerifyAll(stop);
  CheckCancelled(stop);
}

void CopernicusCatalog::ClearCache()
{
  m_cache.Clear();
  m_open.clear();
}
}  // namespace terrain
