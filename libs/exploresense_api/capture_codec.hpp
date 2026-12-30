// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "exploresense_api/capture_api.hpp"
#include "exploresense_api/record_storage.hpp"

namespace exploresense::api
{
inline constexpr std::size_t kMaxCaptureBytes = 8 * 1024 * 1024;
// ESC1 canonical big-endian envelope plus SHA-256 of all preceding bytes.
// Invalid structure or digest throws std::invalid_argument. The digest is
// not authentication or encryption; logs may contain sensitive positions.
std::vector<std::uint8_t> EncodeCapture(CaptureLog const & log);
CaptureLog DecodeCapture(std::span<std::uint8_t const> bytes);

struct CaptureReadResult
{
  RecordStatus status;
  std::optional<RecordVersion> version;
  std::optional<CaptureLog> log;
};
// Explicit local private-record persistence. Provider limits may be lower
// than kMaxCaptureBytes. UnknownOutcome requires read/reconciliation.
WriteRecordResult SaveCapture(IRecordStorage & storage, std::string_view key,
                              RecordVersion expected, CaptureLog const & log);
CaptureReadResult LoadCapture(IRecordStorage const & storage, std::string_view key);
}  // namespace exploresense::api
