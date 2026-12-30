// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/pressure_runtime.hpp"
#include "exploresense_api/record_storage.hpp"
#include <set>

namespace exploresense::api
{
class CaptureJournal;
enum class ReplayStep { Waiting, Applied, Complete, Failed };

// Isolated runtime: live sensor ingress is never exposed. Owner drives
// the clock to exact NextDeadline values (1x recorded arrival timing).
// Recorded measurement age is preserved, absolute clock epoch remapped.
// Journal constructor verifies the sealed snapshot before playing; only
// one decoded segment plus the bounded version/session index is retained.
// Journal and its store must outlive replay. Constructor/Step may block
// on local storage. No competing writer; changed segment versions fail.
class MeasurementReplay final
{
public:
  MeasurementReplay(IClock const & clock, CaptureLog log);
  MeasurementReplay(IClock const & clock, CaptureJournal const & journal,
                    bool allowIncomplete = false);
  MeasurementReplay(MeasurementReplay const &) = delete;
  MeasurementReplay & operator=(MeasurementReplay const &) = delete;
  IMeasurementCore & Core() { return m_runtime; }
  IPressureCore & PressureCore() { return m_runtime; }
  std::optional<std::int64_t> NextDeadline() const;
  ReplayStep Step();
  std::size_t Completed() const { return m_completed; }
  bool Failed() const { return m_failed; }
  std::vector<RecordVersion> const & SegmentVersions() const { return m_versions; }
  // True if the source trace was explicitly known to be incomplete.
  bool Incomplete() const { return m_incomplete; }
private:
  struct Session { SourceToken replay; SourceInfo original; };
  static constexpr std::size_t kMaxClosedSessions = 65536;
  bool ValidateSegment(CaptureLog const & log) const;
  bool LoadSegment(std::size_t index);
  ReplayStep Fail();
  IClock const & m_clock;
  CaptureLog m_log{};
  ClockReading m_start;
  PressureRuntime m_runtime;
  CaptureJournal const * m_journal = nullptr;
  std::vector<RecordVersion> m_versions;
  std::size_t m_segment = 0;
  std::uint64_t m_originEpoch = 0;
  std::int64_t m_originNs = 0;
  std::int64_t m_lastNow = 0;
  std::map<std::uint64_t,Session> m_active;
  std::set<std::uint64_t> m_closed;
  std::size_t m_index = 0;
  std::size_t m_completed = 0;
  bool m_failed = false;
  bool m_incomplete = false;
};
}  // namespace exploresense::api
