// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/capture_controller.hpp"

#include <utility>

namespace exploresense::api
{
bool CaptureController::Start(std::size_t rotateAt)
{
  if(m_state!=CaptureRunState::Idle || rotateAt==0 || rotateAt>=kMaxSegmentEvents)
    return false;
  auto const inspection=m_journal.Inspect();
  m_last=inspection.status;
  if(inspection.status!=RecordStatus::Ok) return false;
  if(inspection.sealed || inspection.nextIndex!=0)
  {
    m_last=RecordStatus::Conflict;
    return false;
  }
  if(!m_core.StartCapture(kMaxSegmentEvents)) return false;
  m_rotateAt=rotateAt;
  m_state=CaptureRunState::Recording;
  return true;
}
bool CaptureController::StopInternal(bool incomplete)
{
  if(m_state!=CaptureRunState::Recording) return false;
  auto tail=m_core.TakeCapture();
  m_incomplete=m_incomplete || incomplete || !tail ||
      tail->state==CaptureState::Limit || tail->state==CaptureState::ClockReset;
  if(tail && !tail->events.empty()) m_tail=std::move(tail);
  m_state=CaptureRunState::Stopping;
  return true;
}
bool CaptureController::Stop() { return StopInternal(false); }
RecordStatus CaptureController::Result(RecordStatus status)
{
  m_last=status;
  return status;
}
RecordStatus CaptureController::Publish()
{
  if(!m_pending) return Result(RecordStatus::Invalid);
  auto const status=m_journal.Append(m_next,*m_pending);
  if(status==RecordStatus::Ok)
  {
    ++m_next;
    m_pending.reset();
  }
  return Result(status);
}
RecordStatus CaptureController::Pump()
{
  if(m_state==CaptureRunState::Sealed) return Result(RecordStatus::Ok);
  if(m_state==CaptureRunState::Idle) return Result(RecordStatus::Invalid);
  if(m_state==CaptureRunState::Recording)
  {
    auto const status=m_core.CaptureStatus();
    // Reserve the last slot for the final buffer. Never silently lose
    // a segment due to an exhausted ordinal range.
    if(status.state!=CaptureState::Recording ||
       m_next+(m_pending ? std::size_t{1} : std::size_t{0})>=kMaxJournalSegments-1)
      StopInternal(true);
  }
  if(m_pending) return Publish();
  if(m_state==CaptureRunState::Stopping)
  {
    if(m_tail)
    {
      m_pending=std::move(m_tail);
      m_tail.reset();
      return Publish();
    }
    auto const status=m_journal.Seal(m_next,m_incomplete);
    if(status==RecordStatus::Ok) m_state=CaptureRunState::Sealed;
    return Result(status);
  }
  if(m_core.CaptureStatus().events<m_rotateAt) return Result(RecordStatus::Ok);
  m_pending=m_core.RotateCapture();
  if(!m_pending) return Result(RecordStatus::Invalid);
  if(m_pending->state==CaptureState::Limit) m_incomplete=true;
  return Publish();
}
CaptureRunStatus CaptureController::Status() const
{
  return {m_state,m_next,
          (m_pending ? std::size_t{1} : std::size_t{0})+(m_tail ? std::size_t{1} : std::size_t{0}),
          m_incomplete,m_last};
}
}  // namespace exploresense::api
