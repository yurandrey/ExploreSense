// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/pressure_runtime.hpp"
#include <set>

namespace exploresense::api
{
enum class ReplayStep { Waiting, Applied, Complete, Failed };

// Isolated runtime: live sensor ingress is never exposed. The owner drives
// the provided clock to each NextDeadline (1x recorded arrival timing).
// Recorded measurement age is preserved, absolute clock epoch remapped.
// No file parser or physical scheduler in this first implementation.
class MeasurementReplay final
{
public:
  MeasurementReplay(IClock const & clock, CaptureLog log);
  MeasurementReplay(MeasurementReplay const &) = delete;
  MeasurementReplay & operator=(MeasurementReplay const &) = delete;
  IMeasurementCore & Core() { return m_runtime; }
  IPressureCore & PressureCore() { return m_runtime; }
  std::optional<std::int64_t> NextDeadline() const;
  ReplayStep Step();
  std::size_t Completed() const { return m_index; }
  bool Failed() const { return m_failed; }
private:
  struct Session { SourceToken replay; SourceInfo original; };
  ReplayStep Fail();
  IClock const & m_clock;
  CaptureLog m_log;
  ClockReading m_start;
  PressureRuntime m_runtime;
  std::map<std::uint64_t,Session> m_active;
  std::set<std::uint64_t> m_closed;
  std::size_t m_index = 0;
  bool m_failed = false;
};
}  // namespace exploresense::api
