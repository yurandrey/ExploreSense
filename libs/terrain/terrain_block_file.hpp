// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_height_block.hpp"
#include "terrain/terrain_sha256.hpp"
#include "terrain/terrain_grid.hpp"

#include <memory>

namespace terrain
{
// Exact positional I/O. Implementations must fill the entire span or throw.
// Owns an immutable opened resource, not a path that can be replaced.
// Platform adapters can use native readers or Android file descriptors.
class IHeightBlockReader
{
public:
  virtual ~IHeightBlockReader() = default;
  virtual std::uint64_t Size() const = 0;
  virtual void Read(std::uint64_t offset, std::span<std::uint8_t> destination) const = 0;
};

// Exclusive private staging resource. Write must fill the entire span at
// the supplied offset or throw. Flush is the adapter's file flush, not a
// promise of directory durability. Never pass a published record here.
class IHeightBlockStage
{
public:
  virtual ~IHeightBlockStage() = default;
  virtual std::uint64_t Size() const = 0;
  virtual void Write(std::uint64_t offset, std::span<std::uint8_t const> bytes) = 0;
  virtual void Flush() = 0;
};

// Append EGB1 to a stage whose current size equals base. Only one block
// and its index are held in memory. Caller owns exclusive stage access,
// cleanup on ANY failure and reopen/readback before atomic publication.
// Grid contents must remain immutable for the duration of this operation.
Sha256Digest WriteHeightBlockFile(IHeightBlockStage & stage, IRegularNodeGrid const & grid,
                                  std::uint64_t base = 0, std::stop_token stop = {});

enum class BlockBoundary { Closed, CroppedSouthEast };

// EGB1 payload reader. The surrounding record still owns provenance and
// file publication. Header/index SHA-256 verified at open; block SHA-256
// checked on every read before decoding. No eager loading of tile samples.
class HeightBlockFile
{
public:
  explicit HeightBlockFile(std::shared_ptr<IHeightBlockReader const> reader,
                           std::uint64_t base = 0, std::stop_token stop = {},
                           BlockBoundary boundary = BlockBoundary::Closed);
  static std::uint64_t MaximumBytes(std::size_t rows, std::size_t columns);

  std::size_t Rows() const { return m_rows; }
  std::size_t Columns() const { return m_columns; }
  std::size_t BlockRows() const { return m_down; }
  std::size_t BlockColumns() const { return m_across; }
  Sha256Digest const & IndexHash() const { return m_indexHash; }
  std::vector<std::uint16_t> ReadBlock(std::size_t by, std::size_t bx,
                                      std::stop_token stop = {}) const;
  void VerifyAll(std::stop_token stop = {}) const;

private:
  struct Entry
  {
    std::uint64_t offset;
    std::uint32_t length;
    Sha256Digest hash;
  };
  std::shared_ptr<IHeightBlockReader const> m_reader;
  std::uint64_t m_size = 0;
  std::size_t m_rows = 0, m_columns = 0, m_across = 0, m_down = 0;
  BlockBoundary m_boundary;
  Sha256Digest m_indexHash{};
  std::vector<Entry> m_entries;
};
}  // namespace terrain
