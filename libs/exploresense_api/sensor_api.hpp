// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstdint>
#include <optional>
#include <string>

namespace exploresense::api
{
enum class SourceKind { BuiltIn, External, Simulated, Replay, Derived };
struct SourceInfo
{
  std::string id; // Stable logical source identity, not a transport address.
  SourceKind kind;
};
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
enum class IngressResult { Accepted, UnknownSource, ClockUnavailable, WrongEpoch, Invalid, Stale };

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
}  // namespace exploresense::api
