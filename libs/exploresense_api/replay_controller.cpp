// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/replay_controller.hpp"
#include "exploresense_api/capture_journal.hpp"

#include <limits>
#include <utility>

namespace exploresense::api
{
ReplayController::ReplayController(IClock const & host,CaptureJournal const & journal,
                                   SelectionPolicy pressurePolicy,bool allowIncomplete)
  : m_host(host),m_journal(journal),m_policy(std::move(pressurePolicy)),
    m_allowIncomplete(allowIncomplete),m_hostLast(host.Read())
{
  // This controller is exclusively for the isolated replay runtime.
  m_policy.allowTestSources=true;
  if(m_hostLast.epoch==0 || m_hostLast.monotonicNs<=0 || !ResetReplay()) Fail();
}
bool ReplayController::Fail()
{
  m_state=PlaybackState::Failed;
  m_pressure.reset();
  return false;
}
bool ReplayController::ObserveHost()
{
  auto const now=m_host.Read();
  if(now.epoch==0 || now.epoch!=m_hostLast.epoch || now.monotonicNs<m_hostLast.monotonicNs)
    return Fail();
  m_elapsedHost=now.monotonicNs-m_hostLast.monotonicNs;
  m_hostLast=now;
  return true;
}
bool ReplayController::ResetReplay()
{
  if(m_generation==std::numeric_limits<std::uint64_t>::max()) return Fail();
  m_replay.reset();
  m_eventClock.now={1,kOrigin,0};
  auto replay=std::make_unique<MeasurementReplay>(m_eventClock,m_journal,m_allowIncomplete);
  m_incomplete=replay->Incomplete();
  if(replay->Failed() || (m_generation!=0 && replay->SegmentVersions()!=m_versions) ||
     !replay->Core().ConfigureSelection(MeasurementKind::Pressure,m_policy)) return Fail();
  if(m_generation==0) m_versions=replay->SegmentVersions();
  ++m_generation;
  m_replay=std::move(replay);
  m_position=0;
  m_target=0;
  m_remainder=0;
  m_pressure.reset();
  m_state=m_replay->NextDeadline() ? PlaybackState::Paused : PlaybackState::Complete;
  return true;
}
bool ReplayController::Resume()
{
  if(m_state!=PlaybackState::Paused || !ObserveHost()) return false;
  m_target=m_position;
  m_remainder=0;
  m_state=PlaybackState::Playing;
  return true;
}
bool ReplayController::Pause()
{
  if(m_state!=PlaybackState::Playing || !ObserveHost()) return false;
  m_target=m_position;
  m_remainder=0;
  m_state=PlaybackState::Paused;
  return true;
}
bool ReplayController::SetSpeed(unsigned permille)
{
  if(permille<250 || permille>8000 || m_state==PlaybackState::Failed ||
     m_state==PlaybackState::Seeking || !ObserveHost()) return false;
  m_target=m_position;
  m_remainder=0;
  m_speed=permille;
  return true;
}
bool ReplayController::BeginSeek(std::int64_t offsetNs)
{
  if(offsetNs<0 || offsetNs>std::numeric_limits<std::int64_t>::max()-kOrigin ||
     m_state==PlaybackState::Failed || !ObserveHost() || !ResetReplay()) return false;
  if(m_state!=PlaybackState::Complete)
  {
    m_target=offsetNs;
    m_state=PlaybackState::Seeking;
  }
  return true;
}
bool ReplayController::AdvanceTarget()
{
  // Exact integer scale with fractional carry; never multiply the full
  // elapsed nanosecond interval before checking the range.
  auto const whole=m_elapsedHost/1000;
  auto const fraction=(m_elapsedHost%1000)*static_cast<std::int64_t>(m_speed)+m_remainder;
  auto const extra=fraction/1000;
  auto const room=std::numeric_limits<std::int64_t>::max()-kOrigin-m_target;
  if(extra>room || whole>(room-extra)/static_cast<std::int64_t>(m_speed)) return Fail();
  m_target+=whole*static_cast<std::int64_t>(m_speed)+extra;
  m_remainder=fraction%1000;
  return true;
}
bool ReplayController::Pump(std::size_t eventBudget)
{
  if(eventBudget==0 || eventBudget>4096 || m_state==PlaybackState::Failed || !ObserveHost())
    return false;
  if(m_state!=PlaybackState::Playing && m_state!=PlaybackState::Seeking) return true;
  if(m_state==PlaybackState::Playing && !AdvanceTarget()) return false;
  while(auto deadline=m_replay->NextDeadline())
  {
    auto const offset=*deadline-kOrigin;
    if(offset>m_target)
    {
      m_position=m_target;
      if(m_state==PlaybackState::Seeking) m_state=PlaybackState::Paused;
      return true;
    }
    if(eventBudget==0) return true;
    --eventBudget;
    m_eventClock.now.monotonicNs=*deadline;
    if(m_replay->Step()!=ReplayStep::Applied) return Fail();
    m_position=offset;
    // Evaluate at deterministic event boundaries, not at UI polling times.
    m_pressure=PlaybackPressure{offset,m_generation,m_replay->PressureCore().Status()};
  }
  m_target=m_position;
  m_state=PlaybackState::Complete;
  return true;
}
PlaybackStatus ReplayController::Status() const
{
  return {m_state,m_position,m_target,m_speed,m_replay ? m_replay->Completed() : std::size_t{0},
          m_generation,m_incomplete};
}
std::optional<PlaybackPressure> ReplayController::PressureAtEvent() const
{
  if(m_state==PlaybackState::Seeking || m_state==PlaybackState::Failed) return {};
  return m_pressure;
}
}  // namespace exploresense::api
