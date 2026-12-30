// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_block_file.hpp"

#include "terrain/terrain_surface.hpp"

#include <algorithm>
#include <limits>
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

void PutWord(std::span<std::uint8_t, 4> bytes, std::uint32_t value)
{
  for (std::size_t i = 0; i < bytes.size(); ++i)
    bytes[i] = static_cast<std::uint8_t>(value >> (24 - 8 * i));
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

Sha256Digest WriteHeightBlockFile(IHeightBlockStage & stage, IRegularNodeGrid const & grid,
                                  std::uint64_t base, std::stop_token stop)
{
  CheckCancelled(stop);
  auto const rows = grid.Rows(), columns = grid.Columns();
  ValidateDimensions(rows, columns);
  if (grid.GetDatum() != Datum::Egm2008)
    throw std::invalid_argument("EGM2008 grid required");
  if (base > std::numeric_limits<std::uint64_t>::max() - HeightBlockFile::MaximumBytes(rows, columns) ||
      stage.Size() != base)
    throw std::invalid_argument("Expected exclusive empty EGB1 stage");

  auto const across = Blocks(columns), down = Blocks(rows);
  std::vector<std::uint8_t> hashed(kPrefix + kEntry * across * down);
  PutWord(std::span(hashed).first<4>(), 0x45474231);
  PutWord(std::span(hashed).subspan<4, 4>(), static_cast<std::uint32_t>(rows));
  PutWord(std::span(hashed).subspan<8, 4>(), static_cast<std::uint32_t>(columns));

  // Keep the stage unrecognizable until all compressed blocks are written.
  std::vector<std::uint8_t> header(kHeader + kEntry * across * down, 0);
  stage.Write(base, header);
  std::uint64_t offset = base + header.size();
  for (std::size_t by = 0; by < down; ++by)
    for (std::size_t bx = 0; bx < across; ++bx)
    {
      CheckCancelled(stop);
      auto const nr = Extent(rows, by), nc = Extent(columns, bx);
      std::vector<std::uint16_t> codes(nr * nc);
      for (std::size_t row = 0; row < nr; ++row)
      {
        CheckCancelled(stop);
        for (std::size_t col = 0; col < nc; ++col)
          codes[row * nc + col] = QuantizeHeight(grid.HeightAt(
              by * kHeightBlockSide + row, bx * kHeightBlockSide + col));
      }
      auto const block = CompressHeightBlock(codes, nr, nc, stop);
      auto entry = std::span(hashed).subspan(kPrefix + (by * across + bx) * kEntry, kEntry);
      PutWord(entry.first<4>(), static_cast<std::uint32_t>(block.size()));
      auto const hash = Sha256(block);
      std::copy(hash.begin(), hash.end(), entry.begin() + 4);
      CheckCancelled(stop);
      stage.Write(offset, block);
      offset += block.size();
    }
  CheckCancelled(stop);
  if (grid.Rows() != rows || grid.Columns() != columns || grid.GetDatum() != Datum::Egm2008 ||
      stage.Size() != offset)
    throw std::runtime_error("EGB1 stage or source changed");
  auto const digest = Sha256(hashed);
  std::copy_n(hashed.begin(), kPrefix, header.begin());
  std::copy(digest.begin(), digest.end(), header.begin() + kPrefix);
  std::copy(hashed.begin() + kPrefix, hashed.end(), header.begin() + kHeader);
  stage.Write(base, header);
  CheckCancelled(stop);
  stage.Flush();
  CheckCancelled(stop);
  if (stage.Size() != offset)
    throw std::runtime_error("EGB1 stage length changed");
  return digest;
}

HeightBlockFile::HeightBlockFile(std::shared_ptr<IHeightBlockReader const> reader,
                                 std::uint64_t base, std::stop_token stop, BlockBoundary boundary)
  : m_reader(std::move(reader)), m_boundary(boundary)
{
  if (!m_reader || (boundary != BlockBoundary::Closed && boundary != BlockBoundary::CroppedSouthEast))
    throw std::invalid_argument("Invalid EGB1 reader or boundary policy");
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
  auto const nr = Extent(m_rows, by), nc = Extent(m_columns, bx);
  auto codes = DecompressHeightBlock(bytes, nr, nc, stop);
  if (m_boundary == BlockBoundary::CroppedSouthEast)
  {
    if (by + 1 == m_down)
      for (std::size_t c = 0; c < nc; ++c)
        if (codes[(nr - 1) * nc + c] != kMissingHeightCode)
          throw std::runtime_error("Invalid cropped south boundary");
    if (bx + 1 == m_across)
      for (std::size_t r = 0; r < nr; ++r)
        if (codes[r * nc + nc - 1] != kMissingHeightCode)
          throw std::runtime_error("Invalid cropped east boundary");
  }
  CheckCancelled(stop);
  return codes;
}

void HeightBlockFile::VerifyAll(std::stop_token stop) const
{
  for (std::size_t y = 0; y < m_down; ++y)
    for (std::size_t x = 0; x < m_across; ++x)
      (void)ReadBlock(y, x, stop);
  CheckCancelled(stop);
}
}  // namespace terrain
