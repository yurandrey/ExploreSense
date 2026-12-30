// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_block_cache.hpp"

#include "terrain/terrain_surface.hpp"

#include <algorithm>
#include <stdexcept>
#include <tuple>
#include <utility>

namespace terrain
{
bool HeightBlockCache::Key::operator<(Key const & rhs) const
{
  if (file.owner_before(rhs.file)) return true;
  if (rhs.file.owner_before(file)) return false;
  return std::tie(identity, by, bx) < std::tie(rhs.identity, rhs.by, rhs.bx);
}

HeightBlockCache::HeightBlockCache(std::size_t byteBudget, std::size_t entryLimit)
  : m_budget(byteBudget), m_limit(entryLimit)
{
  if (byteBudget > kMaxSampleBytes || entryLimit > kMaxEntries)
    throw std::invalid_argument("Invalid DEM cache budget");
}

void HeightBlockCache::Clear()
{
  m_index.clear();
  m_entries.clear();
  m_bytes = 0;
}

void HeightBlockCache::EvictOne()
{
  auto const & entry = m_entries.back();
  m_bytes -= entry.codes.size() * sizeof(std::uint16_t);
  m_index.erase(entry.key);
  m_entries.pop_back();
}

double HeightBlockCache::HeightAt(std::shared_ptr<HeightBlockFile const> const & file,
    std::size_t row, std::size_t column, std::stop_token stop)
{
  CheckCancelled(stop);
  if (!file || row >= file->Rows() || column >= file->Columns())
    throw std::out_of_range("DEM sample");
  Key const key{file, reinterpret_cast<std::uintptr_t>(file.get()),
                row / kHeightBlockSide, column / kHeightBlockSide};
  auto const width = std::min(kHeightBlockSide, file->Columns() - key.bx * kHeightBlockSide);
  auto const index = (row % kHeightBlockSide) * width + column % kHeightBlockSide;
  if (auto const hit = m_index.find(key); hit != m_index.end())
  {
    m_entries.splice(m_entries.begin(), m_entries, hit->second);
    return DecodeHeight(hit->second->codes.at(index));
  }
  auto codes = file->ReadBlock(key.by, key.bx, stop);
  CheckCancelled(stop);
  double const height = DecodeHeight(codes.at(index));
  auto const bytes = codes.size() * sizeof(std::uint16_t);
  if (m_limit == 0 || bytes > m_budget)
    return height;
  while (!m_entries.empty() && (m_bytes > m_budget - bytes || m_index.size() >= m_limit))
    EvictOne();
  m_entries.push_front({key, std::move(codes)});
  try
  {
    m_index.emplace(key, m_entries.begin());
  }
  catch (...)
  {
    m_entries.pop_front();
    throw;
  }
  m_bytes += bytes;
  return height;
}
}  // namespace terrain
