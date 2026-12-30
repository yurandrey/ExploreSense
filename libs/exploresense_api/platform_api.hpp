// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/record_storage.hpp"
#include "exploresense_api/reference_network.hpp"

#include <cstdint>
#include <functional>
#include <optional>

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
using EventId = std::uint64_t;
class IEventScheduler
{
public:
  virtual ~IEventScheduler() = default;
  // Serialized executor contract. Nonnegative local monotonic delay.
  // Never invoke a callback inline. IDs are local to the scheduler instance,
  // never reused; nullopt means not scheduled. A reset invalidates all pending
  // events. Cancel returns true only for a still-pending event.
  virtual std::optional<EventId> ScheduleAfter(std::int64_t delayNs, std::function<void()> callback) = 0;
  virtual bool CancelEvent(EventId id) = 0;
};
}  // namespace exploresense::api
