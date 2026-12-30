// SPDX-License-Identifier: GPL-3.0-or-later
#include "instruments/instrument_session.hpp"
#include "instruments/instrument_math.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <stdexcept>

namespace instruments
{
namespace
{
constexpr auto kMax = std::numeric_limits<std::int64_t>::max();
bool ValidDuration(std::int64_t duration)
{
  return duration >= 1000 && duration <= kMaxCountdownMs && duration % 1000 == 0;
}
std::int64_t SaturatingAdd(std::int64_t a, std::int64_t b)
{
  return kMax - a < b ? kMax : a + b;
}
}  // namespace

MonotonicTimer::MonotonicTimer(bool countdown, std::int64_t duration) : m_countdown(countdown)
{
  if (countdown) SetDuration(duration);
  else if (duration != 0) throw std::invalid_argument("Stopwatch duration");
}
std::int64_t MonotonicTimer::Value(std::int64_t now) const
{
  auto const elapsed = m_started < 0 || now < m_started ? 0 : now - m_started;
  return m_countdown ? std::max<std::int64_t>(0, m_base - elapsed) :
      SaturatingAdd(m_base, elapsed);
}
bool MonotonicTimer::Running(std::int64_t now) const
{
  return m_started >= 0 && (!m_countdown || Value(now) > 0);
}
bool MonotonicTimer::Finished(std::int64_t now) const
{
  return m_countdown && Value(now) == 0;
}
bool MonotonicTimer::Start(std::int64_t now)
{
  if (now < 0 || Running(now) || Finished(now)) return false;
  m_started = now;
  return true;
}
void MonotonicTimer::Pause(std::int64_t now)
{
  if (m_started < 0 || now < m_started) return;
  m_base = Value(now);
  m_started = -1;
}
void MonotonicTimer::Reset()
{
  m_started = -1;
  m_base = m_countdown ? m_duration : 0;
}
void MonotonicTimer::SetDuration(std::int64_t duration)
{
  if (!m_countdown || !ValidDuration(duration)) throw std::invalid_argument("Invalid countdown duration");
  m_duration = duration;
  Reset();
}

DeadlineCountdown::DeadlineCountdown(std::int64_t duration, std::int64_t remaining, std::int64_t deadline)
  : m_duration(duration), m_remaining(remaining), m_deadline(deadline)
{
  if (!ValidDuration(duration) || remaining < 0 || remaining > duration || deadline < 0 ||
      (deadline > 0 && (remaining == 0 || deadline < remaining)))
    throw std::invalid_argument("Invalid countdown snapshot");
}
DeadlineCountdown DeadlineCountdown::Reset(std::int64_t duration)
{
  return {duration,duration,0};
}
DeadlineCountdown DeadlineCountdown::Restore(std::int64_t duration,std::int64_t remaining,
    std::int64_t deadline,bool sameEpoch)
{
  DeadlineCountdown snapshot(duration,remaining,deadline);
  return deadline > 0 && !sameEpoch ? Reset(duration) : snapshot;
}
std::int64_t DeadlineCountdown::Value(std::int64_t now) const
{
  if (m_deadline == 0) return m_remaining;
  return std::clamp(m_deadline - std::max<std::int64_t>(0,now),std::int64_t{0},m_remaining);
}
bool DeadlineCountdown::Running(std::int64_t now) const { return m_deadline > 0 && Value(now) > 0; }
bool DeadlineCountdown::Due(std::int64_t now) const { return m_deadline > 0 && now >= m_deadline; }
DeadlineCountdown DeadlineCountdown::Start(std::int64_t now) const
{
  if (now < 0 || Running(now)) return *this;
  auto const value = Value(now);
  auto const remaining = value == 0 ? m_duration : value;
  if (now > kMax - remaining) throw std::invalid_argument("Countdown clock overflow");
  return {m_duration,remaining,now+remaining};
}
DeadlineCountdown DeadlineCountdown::Pause(std::int64_t now) const
{
  if (now < 0 || (m_deadline > 0 && now < m_deadline - m_remaining)) return *this;
  return {m_duration,Value(now),0};
}
std::optional<DeadlineCountdown> DeadlineCountdown::CompleteIfDue(std::int64_t now) const
{
  if (!Due(now)) return std::nullopt;
  return DeadlineCountdown(m_duration,0,0);
}

StepSession::StepSession(std::int64_t count) : m_count(count)
{
  if (count < 0) throw std::invalid_argument("Negative step count");
}
bool StepSession::Start(StepMode mode,std::int64_t now)
{
  if (now < 0 || (mode != StepMode::Cumulative && mode != StepMode::Detector) || Active())
    return false;
  m_mode = mode;
  m_baseline = m_lastEvent = -1;
  m_started = now;
  return true;
}
void StepSession::Pause()
{
  m_mode.reset();
  m_baseline = m_lastEvent = m_started = -1;
}
void StepSession::Reset() { Pause(); m_count = 0; }
bool StepSession::AcceptTime(StepMode mode,std::int64_t event,std::int64_t now) const
{
  return m_mode == mode && event > 0 && event >= m_started && event > m_lastEvent && event <= now;
}
void StepSession::Add(std::int64_t delta) { m_count = SaturatingAdd(m_count,delta); }
bool StepSession::AcceptCounter(double cumulative,std::int64_t event,std::int64_t now)
{
  if (!AcceptTime(StepMode::Cumulative,event,now) ||
      !(cumulative >= 0 && cumulative <= 9007199254740991.0) ||
      cumulative != std::floor(cumulative)) return false;
  auto const next = static_cast<std::int64_t>(cumulative);
  if (m_baseline >= 0 && next >= m_baseline) Add(next-m_baseline);
  // A falling hardware count establishes a new baseline, never a negative delta.
  m_baseline = next;
  m_lastEvent = event;
  return true;
}
bool StepSession::AcceptStep(std::int64_t event,std::int64_t now)
{
  if (!AcceptTime(StepMode::Detector,event,now)) return false;
  Add(1);
  m_lastEvent = event;
  return true;
}

void HeadingAnimation::Clear()
{
  m_start.reset(); m_target.reset(); m_started = 0; m_lastRetarget = -1;
}
bool HeadingAnimation::Retarget(double heading,std::int64_t now)
{
  if (now < 0 || now < m_lastRetarget) return false;
  m_lastRetarget = now;
  double const normalized = NormalizeHeading(heading);
  if (!std::isfinite(normalized))
  {
    m_start.reset(); m_target.reset();
    return true;
  }
  if (!m_target)
  {
    m_start = m_target = normalized;
    m_started = now;
  }
  else if (*m_target != normalized)
  {
    m_start = Value(now);
    m_target = normalized;
    m_started = now;
  }
  return true;
}
double HeadingAnimation::Value(std::int64_t now) const
{
  if (!m_target) return std::numeric_limits<double>::quiet_NaN();
  auto const elapsed = now < m_started ? 0 : std::min(now-m_started,kDurationMs);
  double f = static_cast<double>(elapsed)/static_cast<double>(kDurationMs);
  f = f*f*(3-2*f);
  double const delta = std::fmod(*m_target-*m_start+540.0,360.0)-180.0;
  return NormalizeHeading(*m_start+delta*f);
}
bool HeadingAnimation::Running(std::int64_t now) const
{
  return m_target && m_start != m_target && now >= m_started && now-m_started < kDurationMs;
}
}  // namespace instruments
