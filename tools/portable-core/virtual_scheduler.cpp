// SPDX-License-Identifier: GPL-3.0-or-later
#include "virtual_scheduler.hpp"

#include <limits>
#include <stdexcept>

namespace exploresense::test
{
namespace
{
constexpr std::int64_t kNsPerMs = 1000000;
}
VirtualScheduler::VirtualScheduler(std::size_t capacity) : m_capacity(capacity)
{
  if (capacity == 0 || capacity > 65536)
    throw std::invalid_argument("Invalid virtual event capacity");
}

std::optional<api::EventId> VirtualScheduler::ScheduleAfter(std::int64_t delayNs,
                                                           std::function<void()> callback)
{
  if (delayNs < 0 || !callback || m_events.size() >= m_capacity || m_next == 0 ||
      delayNs > std::numeric_limits<std::int64_t>::max() - m_now.monotonicNs)
    return std::nullopt;
  auto const id = m_next++;
  m_events.emplace(Key{m_now.monotonicNs + delayNs, id}, std::move(callback));
  return id;
}

bool VirtualScheduler::CancelEvent(api::EventId id)
{
  for (auto it = m_events.begin(); it != m_events.end(); ++it)
    if (it->first.second == id)
    {
      m_events.erase(it);
      return true;
    }
  return false;
}

bool VirtualScheduler::CanMoveTo(std::int64_t targetNs) const
{
  if (targetNs < m_now.monotonicNs)
    return false;
  auto const delta = targetNs - m_now.monotonicNs;
  auto const ms = delta / kNsPerMs + (delta % kNsPerMs + m_remainderNs) / kNsPerMs;
  return m_now.utcMs <= std::numeric_limits<std::int64_t>::max() - ms;
}

void VirtualScheduler::MoveTo(std::int64_t targetNs)
{
  auto const delta = targetNs - m_now.monotonicNs;
  auto const remainder = delta % kNsPerMs + m_remainderNs;
  m_now.utcMs += delta / kNsPerMs + remainder / kNsPerMs;
  m_remainderNs = remainder % kNsPerMs;
  m_now.monotonicNs = targetNs;
}

VirtualScheduler::AdvanceResult VirtualScheduler::AdvanceTo(std::int64_t targetNs, std::size_t eventBudget)
{
  if (m_advancing)
    return AdvanceResult::Busy;
  if (!CanMoveTo(targetNs) || eventBudget == 0)
    return AdvanceResult::Invalid;
  struct Guard
  {
    bool & flag;
    explicit Guard(bool & value) : flag(value) { flag = true; }
    ~Guard() { flag = false; }
  } guard(m_advancing);

  while (!m_events.empty() && m_events.begin()->first.first <= targetNs)
  {
    if (eventBudget == 0)
      return AdvanceResult::BudgetExhausted;
    auto it = m_events.begin();
    auto const due = it->first.first;
    // A preceding callback may have changed UTC since the initial check.
    if (!CanMoveTo(due))
      return AdvanceResult::Invalid;
    MoveTo(due);
    auto callback = std::move(it->second);
    m_events.erase(it);
    --eventBudget;
    callback();
  }
  if (!CanMoveTo(targetNs))
    return AdvanceResult::Invalid;
  MoveTo(targetNs);
  return AdvanceResult::Reached;
}

void VirtualScheduler::SetUtc(std::int64_t utcMs)
{
  m_now.utcMs = utcMs;
  m_remainderNs = 0;
}

bool VirtualScheduler::Reset(std::int64_t initialNs)
{
  if (m_advancing || initialNs <= 0 || m_now.epoch == std::numeric_limits<std::uint64_t>::max())
    return false;
  m_events.clear();
  ++m_now.epoch;
  m_now.monotonicNs = initialNs;
  m_remainderNs = 0;
  return true;
}
}  // namespace exploresense::test
