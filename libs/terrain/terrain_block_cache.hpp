// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_block_file.hpp"

#include <list>
#include <map>

namespace terrain
{
// Source-local LRU of decoded sample bytes, with a second bound on entries.
// Single worker/externally serialized use. Keys use the lifetime identity of
// an immutable opened record, not its path, so replacement cannot hit stale
// blocks. Weak ownership avoids pinning a file descriptor per cached block.
class HeightBlockCache
{
public:
  static constexpr std::size_t kMaxEntries = 2048;
  static constexpr std::size_t kMaxSampleBytes = 64 * 1024 * 1024;
  explicit HeightBlockCache(std::size_t byteBudget = kMaxSampleBytes,
                            std::size_t entryLimit = kMaxEntries);
  HeightBlockCache(HeightBlockCache const &) = delete;
  HeightBlockCache & operator=(HeightBlockCache const &) = delete;

  double HeightAt(std::shared_ptr<HeightBlockFile const> const & file,
                  std::size_t row, std::size_t column, std::stop_token stop = {});
  std::size_t SampleBytes() const { return m_bytes; }
  std::size_t EntryCount() const { return m_index.size(); }
  void Clear();

private:
  struct Key
  {
    std::weak_ptr<HeightBlockFile const> file;
    std::uintptr_t identity;
    std::size_t by, bx;
    bool operator<(Key const & rhs) const;
  };
  struct Entry
  {
    Key key;
    std::vector<std::uint16_t> codes;
  };
  using Entries = std::list<Entry>;
  void EvictOne();
  std::size_t m_budget, m_limit, m_bytes = 0;
  Entries m_entries;
  std::map<Key, Entries::iterator> m_index;
};
}  // namespace terrain
