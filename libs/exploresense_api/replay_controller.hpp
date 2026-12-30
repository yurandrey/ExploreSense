// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/measurement_replay.hpp"

#include <memory>

namespace exploresense::api
{
enum class PlaybackState { Paused, Playing, Seeking, Complete, Failed };
struct PlaybackStatus
{
  PlaybackState state;
  std::int64_t positionNs;
  std::int64_t targetNs;
  unsigned speedPermille;
  std::size_t completedEvents;
  std::uint64_t generation;
  bool incomplete;
};
struct PlaybackPressure
{
  std::int64_t eventOffsetNs;
  std::uint64_t generation;
  PressureStatus pressure;
};

// Serialized, caller-driven playback controller. Host clock controls only
// pacing. The isolated instrument runtime sees original event timing at
// every applied event, irrespective of speed, pause or pump cadence.
// Journal/store and host clock outlive the controller. No internal thread.
// Constructor, BeginSeek and Pump may block on local storage. Do not call
// on a UI thread. Controls act at the last processed playhead, not at an
// unobserved host-time deadline. No source/core references escape.
class ReplayController final
{
public:
  ReplayController(IClock const & host,CaptureJournal const & journal,
                   SelectionPolicy pressurePolicy = {},bool allowIncomplete = false);
  ReplayController(ReplayController const &)=delete;
  ReplayController & operator=(ReplayController const &)=delete;
  bool Resume();
  bool Pause();
  // 250..8000 permille (0.25x..8x).
  bool SetSpeed(unsigned permille);
  // Rebuild state from the beginning with the same selection policy.
  // Pump processes at most eventBudget events per call, then pauses at
  // target or stops at end. Reject negative/out-of-domain offsets.
  bool BeginSeek(std::int64_t offsetNs);
  bool Pump(std::size_t eventBudget=1024);
  PlaybackStatus Status() const;
  // Snapshot at last processed event, not an extrapolation to playhead.
  // Hidden while seeking or failed. Generation changes after reconstruction.
  std::optional<PlaybackPressure> PressureAtEvent() const;
private:
  class EventClock final : public IClock
  {
  public:
    ClockReading now{1,60000000001LL,0};
    ClockReading Read() const override { return now; }
  };
  static constexpr std::int64_t kOrigin=60000000001LL;
  bool ObserveHost();
  bool ResetReplay();
  bool Fail();
  bool AdvanceTarget();
  IClock const & m_host;
  CaptureJournal const & m_journal;
  SelectionPolicy m_policy;
  bool m_allowIncomplete;
  ClockReading m_hostLast;
  EventClock m_eventClock;
  std::unique_ptr<MeasurementReplay> m_replay;
  std::vector<RecordVersion> m_versions;
  PlaybackState m_state=PlaybackState::Paused;
  std::uint64_t m_generation=0;
  bool m_incomplete=false;
  std::int64_t m_position=0,m_target=0,m_elapsedHost=0,m_remainder=0;
  unsigned m_speed=1000;
  std::optional<PlaybackPressure> m_pressure;
};
}  // namespace exploresense::api
