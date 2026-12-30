// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstdint>

namespace exploresense::api
{
struct ClockReading
{
  std::uint64_t epoch = 0; // Nonzero identity of the local monotonic clock domain.
  std::int64_t monotonicNs = 0;
  std::int64_t utcMs = 0; // Unix milliseconds; not used for elapsed time.
};

class IClock
{
public:
  virtual ~IClock() = default;
  // Epoch must change on reset; monotonicNs must be positive and nondecreasing
  // within an epoch. Zero epoch/ticks means unavailable. UTC may jump.
  virtual ClockReading Read() const = 0;
};
}  // namespace exploresense::api
