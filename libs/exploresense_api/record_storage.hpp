// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstdint>
#include <optional>
#include <span>
#include <string_view>
#include <vector>

namespace exploresense::api
{
using RecordVersion = std::uint64_t;
enum class RecordStatus { Ok, Missing, Conflict, NoSpace, Invalid, Io, UnknownOutcome };
struct Record
{
  RecordVersion version;
  std::vector<std::uint8_t> bytes;
};
struct ReadRecordResult
{
  RecordStatus status;
  std::optional<Record> record;
};
struct WriteRecordResult
{
  RecordStatus status;
  std::optional<RecordVersion> version;
};

// A deliberately small private-record store, not a bulk file or cloud API.
// Calls are serialized. Keys are logical ASCII identifiers (1..128 bytes,
// letters/digits/underscore/dash/dot, excluding "." and ".."), never paths.
// Read returns an independent snapshot. Version 0 means expected absence;
// nonzero versions are scoped to one store and never reused in its lifetime,
// including recovery/reopen. Replace atomically compares the expected version
// and publishes the new complete bytes. Ok means durable publication by the
// provider's contract. UnknownOutcome means publication may have happened:
// read and reconcile, do not blindly retry. All other write failure statuses
// mean no publication. No deletion, listing, streaming or multi-record atomicity.
class IRecordStorage
{
public:
  virtual ~IRecordStorage() = default;
  virtual ReadRecordResult ReadRecord(std::string_view key) const = 0;
  virtual WriteRecordResult ReplaceRecord(std::string_view key, RecordVersion expected,
                                          std::span<std::uint8_t const> bytes) = 0;
};
}  // namespace exploresense::api
