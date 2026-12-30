// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_block_file.hpp"

#include "terrain/terrain_surface.hpp"

#include <algorithm>
#include <stdexcept>
#include <utility>

namespace terrain
{
namespace
{
constexpr std::size_t kMaxSide = 3601;
constexpr std::size_t kPrefix = 12, kHash = 32, kHeader = kPrefix + kHash, kEntry = 4 + kHash;

void ValidateDimensions(std::size_t rows, std::size_t columns)
{
  if (rows < 1 || rows > kMaxSide || columns < 1 || columns > kMaxSide)
    throw std::invalid_argument("Invalid EGB1 dimensions");
}

std::size_t Blocks(std::size_t n) { return (n + kHeightBlockSide - 1) / kHeightBlockSide; }
std::size_t Extent(std::size_t n, std::size_t block)
{
  return std::min(kHeightBlockSide, n - block * kHeightBlockSide);
}

std::uint32_t ReadWord(std::span<std::uint8_t const, 4> bytes)
{
  std::uint32_t v = 0;
  for (auto b : bytes) v = (v << 8) | b;
  return v;
}

void ReadExact(IHeightBlockReader const & reader, std::uint64_t size, std::uint64_t offset,
               std::span<std::uint8_t> bytes, std::stop_token stop)
{
  CheckCancelled(stop);
  if (reader.Size() != size || offset > size || bytes.size() > size - offset)
    throw std::runtime_error("Truncated or changed EGB1 file");
  reader.Read(offset, bytes);
  CheckCancelled(stop);
  if (reader.Size() != size)
    throw std::runtime_error("Changed EGB1 file");
}
}  // namespace

std::uint64_t HeightBlockFile::MaximumBytes(std::size_t rows, std::size_t columns)
{
  ValidateDimensions(rows, columns);
  return kHeader + Blocks(rows) * Blocks(columns) * (kEntry + 1) + 2 * rows * columns;
}

HeightBlockFile::HeightBlockFile(std::shared_ptr<IHeightBlockReader const> reader,
                                 std::uint64_t base, std::stop_token stop)
  : m_reader(std::move(reader))
{
  if (!m_reader)
    throw std::invalid_argument("Missing EGB1 reader");
  CheckCancelled(stop);
  m_size = m_reader->Size();
  std::array<std::uint8_t, kHeader> header{};
  ReadExact(*m_reader, m_size, base, header, stop);
  if (ReadWord(std::span(header).first<4>()) != 0x45474231)
    throw std::runtime_error("Unknown EGB1 magic");
  m_rows = ReadWord(std::span(header).subspan<4, 4>());
  m_columns = ReadWord(std::span(header).subspan<8, 4>());
  ValidateDimensions(m_rows, m_columns);
  if (m_size - base > MaximumBytes(m_rows, m_columns))
    throw std::runtime_error("Oversized EGB1 payload");
  m_across = Blocks(m_columns);
  m_down = Blocks(m_rows);
  std::copy_n(header.begin() + kPrefix, kHash, m_indexHash.begin());

  std::vector<std::uint8_t> hashed(kPrefix + kEntry * m_across * m_down);
  std::copy_n(header.begin(), kPrefix, hashed.begin());
  ReadExact(*m_reader, m_size, base + kHeader, std::span(hashed).subspan(kPrefix), stop);
  if (Sha256(hashed) != m_indexHash)
    throw std::runtime_error("EGB1 index checksum mismatch");
  // The preceding bounded read established base + header + index <= size.
  std::uint64_t offset = base + kHeader + kEntry * m_across * m_down;
  m_entries.reserve(m_across * m_down);
  for (std::size_t i = 0; i < m_across * m_down; ++i)
  {
    CheckCancelled(stop);
    auto const bytes = std::span(hashed).subspan(kPrefix + i * kEntry, kEntry);
    auto const length = ReadWord(bytes.first<4>());
    auto const maximum = 1 + 2 * Extent(m_rows, i / m_across) * Extent(m_columns, i % m_across);
    if (length < 2 || length > maximum || length > m_size - offset)
      throw std::runtime_error("Invalid indexed EGB1 block length");
    Entry entry{offset, length, {}};
    std::copy_n(bytes.begin() + 4, kHash, entry.hash.begin());
    m_entries.push_back(entry);
    offset += length;
  }
  if (offset != m_size)
    throw std::runtime_error("EGB1 payload length mismatch");
  CheckCancelled(stop);
}

std::vector<std::uint16_t> HeightBlockFile::ReadBlock(std::size_t by, std::size_t bx,
                                                    std::stop_token stop) const
{
  if (by >= m_down || bx >= m_across)
    throw std::out_of_range("EGB1 block");
  CheckCancelled(stop);
  auto const & entry = m_entries.at(by * m_across + bx);
  std::vector<std::uint8_t> bytes(entry.length);
  ReadExact(*m_reader, m_size, entry.offset, bytes, stop);
  if (Sha256(bytes) != entry.hash)
    throw std::runtime_error("EGB1 block checksum mismatch");
  return DecompressHeightBlock(bytes, Extent(m_rows, by), Extent(m_columns, bx), stop);
}

void HeightBlockFile::VerifyAll(std::stop_token stop) const
{
  for (std::size_t y = 0; y < m_down; ++y)
    for (std::size_t x = 0; x < m_across; ++x)
      (void)ReadBlock(y, x, stop);
  CheckCancelled(stop);
}
}  // namespace terrain
