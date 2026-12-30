// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/platform_api.hpp"

#include <cstddef>
#include <map>
#include <utility>

namespace exploresense::test
{
// Deterministic serialized adapter. No real clock, sleep or thread.
// AdvanceTo executes one-shot callbacks in (deadline, ID) order. A callback
// may schedule or cancel events, but cannot recursively advance/reset time.
// Callback exceptions propagate after removing the event; remaining events
// are retained. The test owner must outlive all callbacks.
class VirtualScheduler final : public api::IClock, public api::IEventScheduler
{
public:
  enum class AdvanceResult { Reached, BudgetExhausted, Invalid, Busy };
  explicit VirtualScheduler(std::size_t capacity = 4096);
  VirtualScheduler(VirtualScheduler const &) = delete;
  VirtualScheduler & operator=(VirtualScheduler const &) = delete;

  api::ClockReading Read() const override { return m_now; }
  std::optional<api::EventId> ScheduleAfter(std::int64_t delayNs, std::function<void()> callback) override;
  bool CancelEvent(api::EventId id) override;
  AdvanceResult AdvanceTo(std::int64_t targetNs, std::size_t eventBudget = 4096);
  // Wall clock can jump independently. Reset advances the epoch, cancels
  // every pending event, and preserves UTC. No ID reuse across reset.
  void SetUtc(std::int64_t utcMs);
  bool Reset(std::int64_t initialNs = 1);
  std::size_t Pending() const { return m_events.size(); }

private:
  using Key = std::pair<std::int64_t, api::EventId>;
  bool CanMoveTo(std::int64_t targetNs) const;
  void MoveTo(std::int64_t targetNs);
  std::size_t m_capacity;
  api::ClockReading m_now{1, 1, 0};
  std::int64_t m_remainderNs = 0;
  api::EventId m_next = 1;
  bool m_advancing = false;
  std::map<Key, std::function<void()>> m_events;
};
}  // namespace exploresense::test
