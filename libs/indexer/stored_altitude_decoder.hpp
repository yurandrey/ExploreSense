// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <limits>
#include <vector>

namespace feature::stored_altitude
{
// Independent bounded decoder of version-0 MWM altitude records. The
// generator uses Elias delta of ZigZag(height - previous) + 1, bit order
// matching BitWriter (least-significant bit first within each field).
inline constexpr std::size_t kMaxPoints = 200000;
inline constexpr int16_t kInvalid = std::numeric_limits<int16_t>::min();

inline constexpr std::size_t MaxBytes(std::size_t count)
{
  return count * 4 + 7;
}

inline std::vector<int16_t> Decode(std::vector<uint8_t> const & bytes, std::size_t count,
                                   int16_t minimum, bool last)
{
  if (count == 0 || count > kMaxPoints || minimum == kInvalid ||
      bytes.empty() || bytes.size() > MaxBytes(count))
    return {};

  std::size_t bit = 0;
  auto read = [&](unsigned n, uint32_t & value)
  {
    value = 0;
    if (n > 17 || n > bytes.size() * 8 - bit)
      return false;
    for (unsigned i = 0; i < n; ++i, ++bit)
      value |= static_cast<uint32_t>((bytes[bit / 8] >> (bit % 8)) & 1U) << i;
    return true;
  };

  std::vector<int16_t> result;
  result.reserve(count);
  int32_t previous = minimum;
  for (std::size_t i = 0; i < count; ++i)
  {
    uint32_t value = 0;
    unsigned zeros = 0;
    // For valid int16 deltas the outer gamma encodes a value <=17.
    for (;;)
    {
      if (!read(1, value))
        return {};
      if (value != 0)
        break;
      if (++zeros > 4)
        return {};
    }
    if (!read(zeros, value))
      return {};
    unsigned const width = (1U << zeros) + value;
    if (width == 0 || width > 17 || !read(width - 1, value))
      return {};
    uint32_t const zigzag = ((1U << (width - 1)) | value) - 1U;
    int32_t const delta = (zigzag & 1U) ?
        -static_cast<int32_t>((zigzag + 1U) / 2U) : static_cast<int32_t>(zigzag / 2U);
    int32_t const height = previous + delta;
    if (height < minimum || height > std::numeric_limits<int16_t>::max())
      return {};
    result.push_back(static_cast<int16_t>(height));
    previous = height;
  }

  // Every feature record is byte-aligned; the final record alone may be
  // followed by up to seven zero bytes of section alignment.
  std::size_t const consumed = (bit + 7) / 8;
  if (bytes.size() - consumed > (last ? 7U : 0U))
    return {};
  for (; bit < bytes.size() * 8; ++bit)
    if ((bytes[bit / 8] >> (bit % 8)) & 1U)
      return {};
  return result;
}
}  // namespace feature::stored_altitude
