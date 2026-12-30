// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/measurement_replay.hpp"
#include "exploresense_api/capture_journal.hpp"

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
  : m_clock(clock),m_log(std::move(log)),m_start(clock.Read()),m_runtime(clock),
    m_originEpoch(m_log.epoch),m_originNs(m_log.startNs),m_lastNow(m_start.monotonicNs)
{
  m_incomplete=m_log.state==CaptureState::Limit || m_log.state==CaptureState::ClockReset;
  m_failed=!ValidateSegment(m_log);
}
MeasurementReplay::MeasurementReplay(IClock const & clock,CaptureJournal const & journal,
                                     bool allowIncomplete)
  : m_clock(clock),m_start(clock.Read()),m_runtime(clock),m_journal(&journal),
    m_lastNow(m_start.monotonicNs)
{
  auto const inspection=journal.Inspect(&m_versions);
  m_incomplete=!inspection.complete;
  if(m_start.epoch==0 || m_start.monotonicNs<=0 ||
     inspection.status!=RecordStatus::Ok || !inspection.sealed ||
     (!inspection.complete && !allowIncomplete) ||
     m_versions.size()!=inspection.nextIndex)
  {
    m_failed=true;
    return;
  }
  if(!m_versions.empty() && !LoadSegment(0)) m_failed=true;
}
bool MeasurementReplay::ValidateSegment(CaptureLog const & log) const
{
  if(m_start.epoch==0 || m_start.monotonicNs<=0 ||
     m_originEpoch==0 || m_originNs<=0 || log.epoch!=m_originEpoch ||
     log.startNs<m_originNs || log.events.size()>kMaxCaptureEvents ||
     (log.state!=CaptureState::Stopped && log.state!=CaptureState::Limit &&
      log.state!=CaptureState::ClockReset)) return false;
  auto previous=log.startNs;
  for(auto const & event:log.events)
  {
    if(event.session.value==0 || !ValidSourceInfo(event.source) || event.receiptNs<previous ||
       event.receiptNs-m_originNs>std::numeric_limits<std::int64_t>::max()-m_start.monotonicNs)
      return false;
    previous=event.receiptNs;
    if(event.sample)
    {
      auto const & sample=*event.sample;
      auto const kind=KindOf(sample.value);
      if(!ValidMeasurement(sample) || sample.epoch!=m_originEpoch || sample.monotonicNs>event.receiptNs ||
         event.receiptNs-sample.monotonicNs>MeasurementFreshnessNs(kind) ||
         event.receiptNs-sample.monotonicNs>=m_start.monotonicNs+(event.receiptNs-m_originNs) ||
         std::find(event.source.streams.begin(),event.source.streams.end(),kind)==event.source.streams.end())
        return false;
    }
  }
  return true;
}
bool MeasurementReplay::LoadSegment(std::size_t index)
{
  auto result=m_journal->Read(index);
  if(result.status!=RecordStatus::Ok || !result.log || result.version!=m_versions[index]) return false;
  auto & next=*result.log;
  if(index==0)
  {
    m_originEpoch=next.epoch;
    m_originNs=next.startNs;
  }
  else if(m_log.state!=CaptureState::Stopped ||
          next.startNs<m_log.events.back().receiptNs)
  {
    // Limit may have lost disconnect or sample events. Never silently
    // bridge across a known potentially missing interval.
    return false;
  }
  if(!ValidateSegment(next) || next.events.empty()) return false;
  m_log=std::move(next);
  m_segment=index;
  m_index=0;
  return true;
}

std::optional<std::int64_t> MeasurementReplay::NextDeadline() const
{
  if(m_failed || m_index>=m_log.events.size()) return std::nullopt;
  return m_start.monotonicNs+(m_log.events[m_index].receiptNs-m_originNs);
}

ReplayStep MeasurementReplay::Fail()
{
  m_failed=true;
  for(auto const & [id,session]:m_active)
  {
    (void)id;
    m_runtime.Detach(session.replay);
  }
  m_active.clear();
  return ReplayStep::Failed;
}

ReplayStep MeasurementReplay::Step()
{
  if(m_failed) return ReplayStep::Failed;
  auto const now=m_clock.Read();
  if(now.epoch!=m_start.epoch || now.monotonicNs<m_lastNow) return Fail();
  m_lastNow=now.monotonicNs;
  auto const due=NextDeadline();
  if(!due) return ReplayStep::Complete;
  if(now.monotonicNs<*due) return ReplayStep::Waiting;
  if(now.monotonicNs!=*due) return Fail();
  auto const & event=m_log.events[m_index];
  auto const id=event.session.value;
  auto it=m_active.find(id);
  if(m_closed.contains(id) || (it!=m_active.end() && !SameSource(it->second.original,event.source)))
    return Fail();
  if(!event.sample)
  {
    if(m_closed.size()>=kMaxClosedSessions) return Fail();
    if(it!=m_active.end())
    {
      if(!m_runtime.Detach(it->second.replay)) return Fail();
      m_active.erase(it);
    }
    m_closed.insert(id);
  }
  else
  {
    if(it==m_active.end())
    {
      auto info=event.source;
      info.kind=SourceKind::Replay;
      auto token=m_runtime.Attach(std::move(info));
      if(!token) return Fail();
      it=m_active.emplace(id,Session{*token,event.source}).first;
    }
    auto sample=*event.sample;
    auto const age=event.receiptNs-sample.monotonicNs;
    sample.epoch=now.epoch;
    sample.monotonicNs=*due-age;
    if(m_runtime.OfferMeasurement(it->second.replay,std::move(sample))!=IngressResult::Accepted)
      return Fail();
  }
  ++m_index;
  ++m_completed;
  if(m_journal && m_index==m_log.events.size() && m_segment+1<m_versions.size())
    if(!LoadSegment(m_segment+1)) return Fail();
  return ReplayStep::Applied;
}
}  // namespace exploresense::api
