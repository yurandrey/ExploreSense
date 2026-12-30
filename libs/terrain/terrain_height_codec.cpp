// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_height_codec.hpp"

#include "terrain/terrain_surface.hpp"

#include <cmath>
#include <limits>
#include <stdexcept>

namespace terrain
{
namespace
{
std::size_t Count(std::size_t rows, std::size_t columns, HeightPayload payload)
{
  if (rows < 1 || rows > kHeightBlockSide || columns < 1 || columns > kHeightBlockSide ||
      (payload != HeightPayload::Raw && payload != HeightPayload::RowDelta))
    throw std::invalid_argument("Invalid height payload");
  return rows * columns;
}
}  // namespace

std::uint16_t QuantizeHeight(double height)
{
  if (std::isnan(height))
    return kMissingHeightCode;
  if (!(height >= kMinEncodedHeight && height <= kMaxEncodedHeight))
    throw std::invalid_argument("Elevation outside canonical range");
  // Java Math.round for the nonnegative scaled value: compare the
  // fractional part directly, avoiding an extra rounded addition of 0.5.
  double integer = 0.0;
  double const fraction = std::modf((height + 1000.0) * 5.0, &integer);
  return static_cast<std::uint16_t>(integer + (fraction >= 0.5 ? 1.0 : 0.0));
}

double DecodeHeight(std::uint16_t code)
{
  return code == kMissingHeightCode ? std::numeric_limits<double>::quiet_NaN() :
      (static_cast<double>(code) - 5000.0) / 5.0;
}

std::vector<std::uint8_t> PackHeightPayload(std::span<std::uint16_t const> codes,
    std::size_t rows, std::size_t columns, HeightPayload payload, std::stop_token stop)
{
  auto const count = Count(rows, columns, payload);
  if (codes.size() != count)
    throw std::invalid_argument("Wrong height code count");
  CheckCancelled(stop);
  std::vector<std::uint8_t> bytes(count * 2);
  for (std::size_t row = 0; row < rows; ++row)
  {
    CheckCancelled(stop);
    std::uint16_t previous = 0;
    for (std::size_t col = 0; col < columns; ++col)
    {
      auto const i = row * columns + col;
      auto const value = codes[i];
      auto const word = payload == HeightPayload::Raw ? value :
          static_cast<std::uint16_t>(static_cast<std::uint32_t>(value) - previous);
      bytes[2 * i] = static_cast<std::uint8_t>(word >> 8);
      bytes[2 * i + 1] = static_cast<std::uint8_t>(word & 255);
      previous = value;
    }
  }
  CheckCancelled(stop);
  return bytes;
}

std::vector<std::uint16_t> UnpackHeightPayload(std::span<std::uint8_t const> bytes,
    std::size_t rows, std::size_t columns, HeightPayload payload, std::stop_token stop)
{
  auto const count = Count(rows, columns, payload);
  if (bytes.size() != count * 2)
    throw std::invalid_argument("Wrong height payload length");
  CheckCancelled(stop);
  std::vector<std::uint16_t> codes(count);
  for (std::size_t row = 0; row < rows; ++row)
  {
    CheckCancelled(stop);
    std::uint16_t previous = 0;
    for (std::size_t col = 0; col < columns; ++col)
    {
      auto const i = row * columns + col;
      auto const word = static_cast<std::uint16_t>((static_cast<std::uint16_t>(bytes[2 * i]) << 8) |
                                                   bytes[2 * i + 1]);
      previous = payload == HeightPayload::Raw ? word :
          static_cast<std::uint16_t>(static_cast<std::uint32_t>(previous) + word);
      codes[i] = previous;
    }
  }
  CheckCancelled(stop);
  return codes;
}
}  // namespace terrain
