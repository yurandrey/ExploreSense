// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_height_block.hpp"

#include "terrain/terrain_surface.hpp"

#include <algorithm>
#include <stdexcept>
#include <zlib.h>

namespace terrain
{
namespace
{
std::size_t PayloadSize(std::size_t rows, std::size_t columns)
{
  if (rows < 1 || rows > kHeightBlockSide || columns < 1 || columns > kHeightBlockSide)
    throw std::invalid_argument("Invalid height block dimensions");
  return 2 * rows * columns;
}

// RAII owns the inflater even when a corrupt block or cancellation throws.
class Inflater
{
public:
  Inflater()
  {
    if (inflateInit(&m_stream) != Z_OK)
      throw std::runtime_error("Cannot initialize height inflater");
  }
  ~Inflater() { inflateEnd(&m_stream); }
  Inflater(Inflater const &) = delete;
  Inflater & operator=(Inflater const &) = delete;
  z_stream & Stream() { return m_stream; }
private:
  z_stream m_stream{};
};
}  // namespace

std::vector<std::uint8_t> CompressHeightBlock(std::span<std::uint16_t const> codes,
    std::size_t rows, std::size_t columns, std::stop_token stop)
{
  auto const size = PayloadSize(rows, columns);
  auto const raw = PackHeightPayload(codes, rows, columns, HeightPayload::Raw, stop);
  auto const delta = PackHeightPayload(codes, rows, columns, HeightPayload::RowDelta, stop);
  std::vector<std::uint8_t> block(size + 1);
  // No reason to allocate more than raw size. The bounded one-shot operation
  // is limited to 32 KiB of input, and is cancellation-checked on both sides.
  uLongf compressedSize = static_cast<uLongf>(size);
  CheckCancelled(stop);
  int const result = compress2(block.data() + 1, &compressedSize, delta.data(),
                               static_cast<uLong>(delta.size()), Z_DEFAULT_COMPRESSION);
  CheckCancelled(stop);
  if (result == Z_OK && compressedSize < size)
  {
    block[0] = 1;
    block.resize(static_cast<std::size_t>(compressedSize) + 1);
  }
  else if (result == Z_BUF_ERROR || result == Z_OK)
  {
    block[0] = 0;
    std::copy(raw.begin(), raw.end(), block.begin() + 1);
  }
  else
    throw std::runtime_error("Height compression failed");
  CheckCancelled(stop);
  return block;
}

std::vector<std::uint16_t> DecompressHeightBlock(std::span<std::uint8_t const> block,
    std::size_t rows, std::size_t columns, std::stop_token stop)
{
  auto const size = PayloadSize(rows, columns);
  CheckCancelled(stop);
  if (block.size() < 2 || block.size() > size + 1)
    throw std::runtime_error("Invalid height block length");
  if (block[0] == 0)
  {
    if (block.size() != size + 1)
      throw std::runtime_error("Wrong raw height block length");
    return UnpackHeightPayload(block.subspan(1), rows, columns, HeightPayload::Raw, stop);
  }
  if (block[0] != 1)
    throw std::runtime_error("Unknown height block encoding");

  // One extra byte detects expansion beyond the declared block dimensions.
  // Never grow the buffer, accept a partial result, or ignore trailing bytes.
  std::vector<std::uint8_t> delta(size + 1);
  Inflater inflater;
  auto & stream = inflater.Stream();
  stream.next_in = const_cast<Bytef *>(block.data() + 1);
  stream.avail_in = static_cast<uInt>(block.size() - 1);
  stream.next_out = delta.data();
  stream.avail_out = static_cast<uInt>(delta.size());
  int const status = inflate(&stream, Z_FINISH);
  CheckCancelled(stop);
  if (status != Z_STREAM_END || stream.total_out != size || stream.avail_in != 0)
    throw std::runtime_error("Invalid or oversized height compression stream");
  return UnpackHeightPayload(std::span<std::uint8_t const>(delta.data(), size),
      rows, columns, HeightPayload::RowDelta, stop);
}
}  // namespace terrain
