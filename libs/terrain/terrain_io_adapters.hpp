// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_block_file.hpp"

#include <mutex>
#include <stdexcept>
#include <utility>

namespace terrain
{
// Adapts the existing coding/Reader (including FileReader). The concrete
// type is supplied at the integration boundary; no platform header or
// filesystem implementation belongs in this module.
template <typename ReaderT>
class ReaderAdapter final : public IHeightBlockReader
{
public:
  explicit ReaderAdapter(std::unique_ptr<ReaderT> reader) : m_reader(std::move(reader))
  {
    if (!m_reader) throw std::invalid_argument("Missing native DEM reader");
  }
  std::uint64_t Size() const override
  {
    std::lock_guard lock(m_mutex);
    return m_reader->Size();
  }
  void Read(std::uint64_t offset, std::span<std::uint8_t> bytes) const override
  {
    std::lock_guard lock(m_mutex);
    auto const size = m_reader->Size();
    if (offset > size || bytes.size() > size - offset)
      throw std::runtime_error("Native DEM read outside resource");
    if (!bytes.empty()) m_reader->Read(offset, bytes.data(), bytes.size());
  }
private:
  std::unique_ptr<ReaderT> m_reader;
  mutable std::mutex m_mutex;
};

// Borrows an exclusively opened FileWriter-like stage; does not open,
// truncate, publish or destroy it. In particular, FileWriter has a
// potentially throwing destructor, so ownership stays with the caller.
template <typename WriterT>
class StageAdapter final : public IHeightBlockStage
{
public:
  explicit StageAdapter(WriterT & writer) : m_writer(writer) {}
  std::uint64_t Size() const override { return m_writer.Size(); }
  void Write(std::uint64_t offset, std::span<std::uint8_t const> bytes) override
  {
    if (offset > Size()) throw std::runtime_error("Native DEM stage write would create a gap");
    m_writer.Seek(offset);
    m_writer.Write(bytes.data(), bytes.size());
  }
  void Flush() override { m_writer.Flush(); }
private:
  WriterT & m_writer;
};
}  // namespace terrain
