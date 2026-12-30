// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/measurement.hpp"

#include <cstdint>
#include <optional>
#include <string>
#include <vector>

namespace exploresense::api
{
enum class SourceKind { BuiltIn, External, Simulated, Replay, Derived };
struct SourceInfo
{
  std::string id; // Stable logical source identity, not a transport address.
  SourceKind kind;
  // Declared streams, unique and nonempty. Default is the existing barometer.
  std::vector<MeasurementKind> streams{MeasurementKind::Pressure};
};
bool ValidSourceInfo(SourceInfo const & info);
struct SourceToken
{
  std::uint64_t value = 0; // Runtime-local connection generation; 0 is invalid.
  bool operator==(SourceToken const &) const = default;
};
struct PressureSample
{
  std::uint64_t epoch = 0;
  std::int64_t monotonicNs = 0;
  double pascals = 0;
  std::optional<double> uncertaintyPa;
};
enum class IngressResult { Accepted, UnknownSource, ClockUnavailable, WrongEpoch, Invalid, Stale, Unsupported };

class IPressureIngress
{
public:
  virtual ~IPressureIngress() = default;
  // Duplicate active IDs, invalid source information and capacity exhaustion
  // return nullopt. The runtime owns connection generations.
  virtual std::optional<SourceToken> Attach(SourceInfo info) = 0;
  virtual bool Detach(SourceToken token) = 0;
  virtual IngressResult Offer(SourceToken token, PressureSample sample) = 0;
};
class IMeasurementIngress
{
public:
  virtual ~IMeasurementIngress() = default;
  virtual std::optional<SourceToken> Attach(SourceInfo info) = 0;
  virtual bool Detach(SourceToken token) = 0;
  virtual IngressResult OfferMeasurement(SourceToken token, MeasurementSample sample) = 0;
};
}  // namespace exploresense::api
