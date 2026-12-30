// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstdint>
#include <optional>

namespace instruments
{
inline constexpr std::int64_t kMaxCountdownMs = (99 * 3600LL + 59 * 60LL + 59) * 1000;

// All time values are caller-supplied monotonic milliseconds in one clock
// epoch. No wall clock, background service, scheduler or persistent I/O.
class MonotonicTimer
{
public:
  explicit MonotonicTimer(bool countdown = false, std::int64_t durationMs = 0);
  std::int64_t Duration() const { return m_duration; }
  std::int64_t Value(std::int64_t now) const;
  bool Running(std::int64_t now) const;
  bool Finished(std::int64_t now) const;
  bool Start(std::int64_t now);
  void Pause(std::int64_t now);
  void Reset();
  void SetDuration(std::int64_t durationMs);
private:
  bool m_countdown;
  std::int64_t m_duration = 0, m_base = 0, m_started = -1;
};

// Immutable snapshot for an alarm adapter. A positive deadline belongs to
// the current boot/monotonic epoch. Restoration requires explicit epoch
// confirmation; otherwise reset active countdowns, never restart them.
class DeadlineCountdown
{
public:
  DeadlineCountdown(std::int64_t durationMs, std::int64_t remainingMs, std::int64_t deadlineMs);
  static DeadlineCountdown Reset(std::int64_t durationMs);
  static DeadlineCountdown Restore(std::int64_t durationMs, std::int64_t remainingMs,
                                   std::int64_t deadlineMs, bool sameClockEpoch);
  std::int64_t Duration() const { return m_duration; }
  std::int64_t Remaining() const { return m_remaining; }
  std::int64_t Deadline() const { return m_deadline; }
  std::int64_t Value(std::int64_t now) const;
  bool Running(std::int64_t now) const;
  bool Due(std::int64_t now) const;
  DeadlineCountdown Start(std::int64_t now) const;
  DeadlineCountdown Pause(std::int64_t now) const;
  // Caller atomically replaces the persisted state and verifies its
  // generation/token before delivering any notification.
  std::optional<DeadlineCountdown> CompleteIfDue(std::int64_t now) const;
private:
  std::int64_t m_duration, m_remaining, m_deadline;
};

enum class StepMode { Cumulative, Detector };

// Only one input mode per active session. Adapters serialize callbacks,
// establish a common local monotonic nanosecond clock and reject obsolete
// listener generations. No hidden restart, acquisition or persistence.
class StepSession
{
public:
  explicit StepSession(std::int64_t initialCount = 0);
  std::int64_t Count() const { return m_count; }
  bool Active() const { return m_mode.has_value(); }
  bool HasBaseline() const { return m_baseline >= 0; }
  bool Start(StepMode mode, std::int64_t nowNs);
  void Pause();
  void Reset();
  bool AcceptCounter(double cumulative, std::int64_t eventNs, std::int64_t nowNs);
  bool AcceptStep(std::int64_t eventNs, std::int64_t nowNs);
private:
  bool AcceptTime(StepMode mode, std::int64_t eventNs, std::int64_t nowNs) const;
  void Add(std::int64_t delta);
  std::int64_t m_count, m_baseline = -1, m_started = -1, m_lastEvent = -1;
  std::optional<StepMode> m_mode;
};

// Visual interpolation only: never use interpolated values as raw compass
// measurements. Retargeting takes the current interpolated value as start.
class HeadingAnimation
{
public:
  static constexpr std::int64_t kDurationMs = 250;
  void Clear();
  bool Retarget(double heading, std::int64_t nowMs);
  double Value(std::int64_t nowMs) const;
  bool Running(std::int64_t nowMs) const;
private:
  std::optional<double> m_start, m_target;
  std::int64_t m_started = 0, m_lastRetarget = -1;
};
}  // namespace instruments
