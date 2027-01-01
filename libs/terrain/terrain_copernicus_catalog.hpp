// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_copernicus_record.hpp"
#include "terrain/terrain_block_cache.hpp"
#include "terrain/terrain_surface.hpp"

#include <map>
#include <optional>
#include <string_view>

namespace terrain
{
struct CatalogEntry
{
  std::string name;
  std::uint64_t size;
  bool regular;
};

// An immutable selected-directory lease. The platform adapter must reject
// aliases and nonregular opens, prevent mutations for the lease lifetime,
// and return exact reads of the originally opened resource. Enumeration
// is bounded at the adapter (including stages). No network or implicit writes.
class ICopernicusDirectory
{
public:
  virtual ~ICopernicusDirectory() = default;
  virtual std::vector<CatalogEntry> List(std::size_t limit) const = 0;
  virtual std::shared_ptr<IHeightBlockReader const> Open(std::string const & name) const = 0;
};

struct TileKeyLess
{
  bool operator()(TileKey a, TileKey b) const;
};
TileKey ParseRecordName(std::string_view name);

struct CatalogCoverage
{
  std::vector<TileKey> tiles;
  std::uint64_t recordBytes = 0;
  std::uint64_t budget = 0;
  std::size_t interruptedImports = 0;
};

// Validated inventory metadata; logical file bytes, not allocated disk
// blocks. The index identity is not a fresh verification of the payload.
struct CatalogRecordInfo
{
  std::uint64_t size;
  Sha256Digest index;
  friend bool operator==(CatalogRecordInfo const &,CatalogRecordInfo const &) = default;
};

// One selected dataset. Header/index checks establish inventory, not proof
// of sample availability. The immutable lease excludes concurrent publication.
// Single worker/externally serialized, like HeightBlockCache.
class CopernicusCatalog
{
public:
  static constexpr std::size_t kMaxTiles = 180 * 360;
  static constexpr std::size_t kMaxEntries = kMaxTiles + 1024 + 1;
  static constexpr std::size_t kMaxOpen = 16;
  explicit CopernicusCatalog(std::shared_ptr<ICopernicusDirectory const> directory,
      std::size_t cacheBytes = HeightBlockCache::kMaxSampleBytes, std::stop_token stop = {});
  CopernicusManifest const & Manifest() const { return m_manifest; }
  CatalogCoverage const & Coverage() const { return m_coverage; }
  // Stable identity of validated manifest and ordered record indexes.
  // Does not verify every compressed sample block; not authentication.
  Sha256Digest ContentIdentity() const;
  bool Contains(TileKey key) const;
  std::optional<CatalogRecordInfo> RecordInfo(TileKey key) const;
  Reading Sample(TileKey key, std::size_t row, std::size_t col, std::stop_token stop = {});
  void VerifyAll(std::stop_token stop = {});
  void ClearCache();
  std::size_t OpenCount() const { return m_open.size(); }
  std::size_t CachedSampleBytes() const { return m_cache.SampleBytes(); }
private:
  struct OpenRecord
  {
    TileKey key;
    std::shared_ptr<HeightBlockFile const> file;
  };
  std::shared_ptr<HeightBlockFile const> Load(TileKey key, std::stop_token stop);
  std::shared_ptr<ICopernicusDirectory const> m_directory;
  CopernicusManifest m_manifest;
  CatalogCoverage m_coverage;
  std::map<TileKey, CatalogRecordInfo, TileKeyLess> m_records;
  std::list<OpenRecord> m_open;
  HeightBlockCache m_cache;
};
}  // namespace terrain
