// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "portable_hash/sha256.hpp"
#include <filesystem>
#include <map>
#include <memory>
#include <optional>
#include <vector>

namespace exploresense::platform
{
// Derived, disposable data only. Private dedicated pre-created directory,
// one cooperative owner, serialized calls. A failure is a cache miss,
// never a reason to fail the underlying calculation. File byte quota
// includes envelopes and staging, excludes filesystem allocation overhead.
class FileTerrainCache
{
public:
  using Digest=portable_hash::Sha256Digest;
  using Bytes=std::vector<std::uint8_t>;
  static constexpr std::uint64_t kDefaultLimit=1024ULL*1024*1024;
  static constexpr std::uint64_t kMaxLimit=16ULL*kDefaultLimit;
  static constexpr std::size_t kMaxEntries=65536;
  static constexpr std::size_t kMaxPayload=16*1024*1024;
  static constexpr std::size_t kOverhead=100;
  FileTerrainCache(std::filesystem::path directory,Digest generation,
      std::uint64_t limit=kDefaultLimit);
  ~FileTerrainCache();
  FileTerrainCache(FileTerrainCache const &)=delete;
  FileTerrainCache & operator=(FileTerrainCache const &)=delete;
  bool Ready() const { return m_ready; }
  std::uint64_t UsedBytes() const { return m_used; }
  std::size_t Count() const { return m_entries.size(); }
  std::optional<Bytes> Get(Digest const & key);
  bool Put(Digest const & key,std::span<std::uint8_t const> payload);
  // Zero deletes owned cache entries and disables writes, not DEM data.
  bool SetLimit(std::uint64_t bytes);
private:
  struct Lock;
  struct Entry { Digest key; std::uint64_t bytes; };
  using Entries=std::map<std::uint64_t,Entry>;
  void Scan();
  void Remove(Entries::iterator it);
  void Trim(std::uint64_t incoming,std::size_t count);
  std::uint64_t NextAge();
  std::filesystem::path Path(std::uint64_t age,Digest const & key) const;
  std::filesystem::path m_directory;
  Digest m_generation;
  std::uint64_t m_limit,m_used=0,m_age=0;
  bool m_ready=false;
  std::unique_ptr<Lock> m_lock;
  Entries m_entries;
  std::map<Digest,std::uint64_t> m_byKey;
};
}  // namespace exploresense::platform
