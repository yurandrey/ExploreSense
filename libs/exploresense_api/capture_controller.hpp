// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/capture_journal.hpp"

namespace exploresense::api
{
enum class CaptureRunState { Idle, Recording, Stopping, Sealed };
struct CaptureRunStatus
{
  CaptureRunState state;
  std::size_t committedSegments;
  std::size_t pendingSegments;
  bool incomplete;
  RecordStatus lastWrite;
};

// One exclusive owner of a capture core and journal. The platform calls
// Pump on its serialized executor (may block on storage), not from sensor
// ingress or the UI thread. No internal thread or implicit scheduler.
// Retains one pending segment plus the active buffer (or final tail).
// Failed/unknown writes retain exact bytes logically; retry via Pump.
// Stop stops input recording immediately, even while a write is blocked.
// Destroying the controller does not implicitly flush pending data.
class CaptureController final
{
public:
  CaptureController(ICaptureCore & core,CaptureJournal & journal)
    : m_core(core),m_journal(journal) {}
  CaptureController(CaptureController const &)=delete;
  CaptureController & operator=(CaptureController const &)=delete;
  // A unique unused journal ID is required for every recording.
  bool Start(std::size_t rotateAt=1024);
  bool Stop();
  RecordStatus Pump();
  CaptureRunStatus Status() const;
private:
  bool StopInternal(bool incomplete);
  RecordStatus Publish();
  RecordStatus Result(RecordStatus status);
  ICaptureCore & m_core;
  CaptureJournal & m_journal;
  CaptureRunState m_state=CaptureRunState::Idle;
  std::size_t m_rotateAt=0,m_next=0;
  bool m_incomplete=false;
  std::optional<CaptureLog> m_pending,m_tail;
  RecordStatus m_last=RecordStatus::Ok;
};
}  // namespace exploresense::api
