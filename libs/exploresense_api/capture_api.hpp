// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/sensor_api.hpp"
#include <cstddef>

namespace exploresense::api
{
enum class CaptureState { Off, Recording, Stopped, Limit, ClockReset };
struct CapturedEvent
{
  SourceToken session;
  SourceInfo source;
  std::int64_t receiptNs;
  std::int64_t receiptUtcMs;
  // No sample means detach. Raw accepted samples retain their original
  // measurement timestamp, quality, calibration status and value.
  std::optional<MeasurementSample> sample;
};
struct CaptureLog
{
  std::uint64_t epoch;
  std::int64_t startNs;
  std::int64_t startUtcMs;
  CaptureState state;
  std::vector<CapturedEvent> events;
};
struct CaptureInfo
{
  CaptureState state;
  std::size_t events;
  std::size_t limit;
};
inline constexpr std::size_t kMaxCaptureEvents = 16384;

// One explicitly started local in-memory capture. No automatic file writes
// or network access. A completed/full log must be taken before restarting.
class ICaptureCore
{
public:
  virtual ~ICaptureCore() = default;
  virtual bool StartCapture(std::size_t eventLimit = 4096) = 0;
  virtual CaptureInfo CaptureStatus() = 0;
  virtual std::optional<CaptureLog> TakeCapture() = 0;
  // Rotate a nonempty current buffer into an owned segment and immediately
  // start a new one in the same epoch. Limit is preserved on the old segment
  // (possible lost inputs); reset requires explicit new capture. Caller
  // retains returned segment until confirmed durable; no I/O here.
  virtual std::optional<CaptureLog> RotateCapture() = 0;
};
}  // namespace exploresense::api
