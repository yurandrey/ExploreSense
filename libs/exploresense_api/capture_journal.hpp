// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/capture_codec.hpp"

namespace exploresense::api
{
inline constexpr std::size_t kMaxJournalSegments = 4096;
inline constexpr std::size_t kMaxSegmentEvents = 2048;
inline constexpr std::size_t kMaxSegmentBytes = 512 * 1024;

struct JournalRecovery
{
  RecordStatus status;
  std::size_t nextIndex;
};

struct JournalInspection
{
  RecordStatus status;
  std::size_t nextIndex;
  bool sealed;
  bool complete; // Cleanly sealed with no known loss; not proof of sensor delivery.
};

// Private append-only sequence of ESC1 segments. One serialized owner, one
// unique journal ID per recording session. IDs are logical ASCII, not paths.
// Slots are immutable through this API. Append retries must use exactly the
// same index and segment, including metadata. No automatic truncation,
// overwrite, deletion, or search for records beyond a missing slot.
class CaptureJournal final
{
public:
  CaptureJournal(IRecordStorage & storage, std::string id);
  RecordStatus Append(std::size_t index, CaptureLog const & segment);
  CaptureReadResult Read(std::size_t index) const;
  // Validate contiguous prefix, one segment at a time. Ok means prefix
  // inspected, NOT proof of clean shutdown or absence of a missing tail.
  // An invalid/unreadable segment stops recovery, without deleting it.
  JournalRecovery Recover() const;
  // Immutable final manifest binds the exact ordered segment contents.
  // Only an explicit seal is evidence of normal finalization. No append
  // after seal, except an identical retry of an existing segment.
  RecordStatus Seal(std::size_t expectedSegments, bool incomplete);
  // Optional snapshot contains the exact store versions of the segments
  // verified against the seal, only on successful sealed inspection.
  JournalInspection Inspect(std::vector<RecordVersion> * versions = nullptr) const;

private:
  std::string Key(std::size_t index) const;
  std::string SealKey() const;
  RecordStatus BuildSeal(std::size_t count, bool incomplete, std::vector<std::uint8_t> & bytes,
                         std::vector<RecordVersion> * versions = nullptr) const;
  IRecordStorage & m_storage;
  std::string m_id;
};
}  // namespace exploresense::api
