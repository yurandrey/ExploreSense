// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/measurement_replay.hpp"

#include <algorithm>
#include <limits>
#include <utility>

namespace exploresense::api
{
namespace
{
bool SameSource(SourceInfo const & a, SourceInfo const & b)
{
  return a.id == b.id && a.kind == b.kind && a.streams == b.streams;
}
}
MeasurementReplay::MeasurementReplay(IClock const & clock,CaptureLog log)
  : m_clock(clock),m_log(std::move(log)),m_start(clock.Read()),m_runtime(clock)
{
  if (m_start.epoch == 0 || m_start.monotonicNs <= 0 ||
      m_log.epoch == 0 || m_log.startNs <= 0 || m_log.events.size() > kMaxCaptureEvents ||
      (m_log.state != CaptureState::Stopped && m_log.state != CaptureState::Limit &&
       m_log.state != CaptureState::ClockReset))
  {
    m_failed = true;
    return;
  }
  auto previous = m_log.startNs;
  for (auto const & event : m_log.events)
  {
    if (event.session.value == 0 || event.receiptNs < previous ||
        event.receiptNs-m_log.startNs > std::numeric_limits<std::int64_t>::max()-m_start.monotonicNs)
    {
      m_failed = true;
      return;
    }
    previous = event.receiptNs;
    if (event.sample)
    {
      auto const & sample = *event.sample;
      if (!ValidMeasurement(sample) || sample.epoch != m_log.epoch || sample.monotonicNs > event.receiptNs ||
          event.receiptNs-sample.monotonicNs > MeasurementFreshnessNs(KindOf(sample.value)) ||
          event.receiptNs-sample.monotonicNs >= m_start.monotonicNs+(event.receiptNs-m_log.startNs))
      {
        m_failed = true;
        return;
      }
    }
  }
}

std::optional<std::int64_t> MeasurementReplay::NextDeadline() const
{
  if (m_failed || m_index >= m_log.events.size()) return std::nullopt;
  return m_start.monotonicNs+(m_log.events[m_index].receiptNs-m_log.startNs);
}

ReplayStep MeasurementReplay::Fail()
{
  m_failed = true;
  for (auto const & [id,session] : m_active)
  {
    (void)id;
    m_runtime.Detach(session.replay);
  }
  m_active.clear();
  return ReplayStep::Failed;
}

ReplayStep MeasurementReplay::Step()
{
  if (m_failed) return ReplayStep::Failed;
  auto const now = m_clock.Read();
  if (now.epoch != m_start.epoch || now.monotonicNs < m_start.monotonicNs) return Fail();
  auto const due = NextDeadline();
  if (!due) return ReplayStep::Complete;
  if (now.monotonicNs < *due) return ReplayStep::Waiting;
  if (now.monotonicNs != *due) return Fail();
  auto const & event = m_log.events[m_index];
  auto const id = event.session.value;
  auto it = m_active.find(id);
  if (m_closed.contains(id) || (it != m_active.end() && !SameSource(it->second.original,event.source)))
    return Fail();
  if (!event.sample)
  {
    // Capture may have started after connection, with no samples yet.
    if (it != m_active.end())
    {
      if (!m_runtime.Detach(it->second.replay)) return Fail();
      m_active.erase(it);
    }
    m_closed.insert(id);
  }
  else
  {
    if (it == m_active.end())
    {
      auto info = event.source;
      info.kind = SourceKind::Replay;
      auto token = m_runtime.Attach(std::move(info));
      if (!token) return Fail();
      it = m_active.emplace(id,Session{*token,event.source}).first;
    }
    auto sample = *event.sample;
    auto const age = event.receiptNs-sample.monotonicNs;
    sample.epoch = now.epoch;
    sample.monotonicNs = *due-age;
    if (m_runtime.OfferMeasurement(it->second.replay,std::move(sample)) != IngressResult::Accepted)
      return Fail();
  }
  ++m_index;
  return ReplayStep::Applied;
}
}  // namespace exploresense::api
