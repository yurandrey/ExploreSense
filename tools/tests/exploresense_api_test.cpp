// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/pressure_runtime.hpp"
#include "../portable-core/test_clock.hpp"

#include <cmath>
#include <cstdlib>
#include <iostream>
#include <limits>
#include <string>

namespace
{
using namespace exploresense::api;
using exploresense::test::TestClock;
unsigned checks = 0;
void Check(bool ok, char const * message)
{
  ++checks;
  if (!ok) { std::cerr << "API failure: " << message << '\n'; std::exit(1); }
}
constexpr std::int64_t second = 1000000000;
PressureSample Sample(TestClock const & clock, double p = 101325.0)
{
  return {clock.now.epoch, clock.now.monotonicNs, p, 0.1};
}
void Scenario()
{
  TestClock clock;
  PressureRuntime runtime(clock);
  IPressureCore & ui = runtime;
  IPressureIngress & sensor = runtime;
  Check(ui.Sources().empty() && !ui.Status().pressure, "Initially empty");
  auto a = sensor.Attach({"barometer.phone", SourceKind::Simulated});
  auto b = sensor.Attach({"barometer.external", SourceKind::Replay});
  Check(a && b && *a != *b && ui.Sources().size() == 2, "Two sources");
  Check(!sensor.Attach({"barometer.phone", SourceKind::External}), "Duplicate source");
  Check(!sensor.Attach({"../invalid", SourceKind::BuiltIn}), "Invalid identity");
  Check(!sensor.Attach({"", SourceKind::BuiltIn}), "Empty identity");
  Check(!sensor.Attach({"bad", static_cast<SourceKind>(99)}), "Invalid kind");
  Check(ui.Select(a), "Select first source");
  Check(!ui.Select(SourceToken{9999}) && ui.Status().selected->token == *a, "Unknown selection");
  for (int i = 0; i < 5; ++i)
  {
    clock.now.monotonicNs = second * (i + 1);
    // Independent standard atmosphere inversion, altitude rises 2 m/s.
    double const p = 101325.0 * std::pow(1.0 - 2.0 * i / 44330.0, 5.255);
    auto sample = Sample(clock, p);
    Check(sensor.Offer(*a, sample) == IngressResult::Accepted, "Selected sample");
    Check(sensor.Offer(*b, Sample(clock, 100000.0)) == IngressResult::Accepted, "Other source sample");
    Check(sensor.Offer(*a, sample) == IngressResult::Stale, "Duplicate sample");
    auto status = ui.Status();
    Check(status.pressure && status.pressure->pascals == p, "Core exposes selected pressure");
    if (i < 2) Check(!status.verticalSpeedMps, "Regression warmup");
    else Check(status.verticalSpeedMps && std::abs(*status.verticalSpeedMps - 2.0) < 0.03, "Real vertical speed algorithm");
  }
  auto const before = ui.Status().verticalSpeedMps;
  clock.now.utcMs = -123456789;
  Check(ui.Status().verticalSpeedMps == before, "UTC jump irrelevant");
  auto invalid = Sample(clock);
  invalid.monotonicNs += second;
  Check(sensor.Offer(*a, invalid) == IngressResult::Invalid, "Future sample");
  invalid = Sample(clock);
  invalid.epoch = 9;
  Check(sensor.Offer(*a, invalid) == IngressResult::WrongEpoch, "Wrong epoch");
  invalid = Sample(clock, std::numeric_limits<double>::quiet_NaN());
  Check(sensor.Offer(*a, invalid) == IngressResult::Invalid, "NaN rejected");
  invalid = Sample(clock, -1.0);
  Check(sensor.Offer(*a, invalid) == IngressResult::Invalid, "Negative rejected");
  invalid = Sample(clock);
  invalid.uncertaintyPa = -1;
  Check(sensor.Offer(*a, invalid) == IngressResult::Invalid, "Invalid uncertainty");
  Check(ui.Select(a) && ui.Status().verticalSpeedMps == before, "Repeated select keeps filter");
  Check(ui.Select(b) && ui.Status().pressure->pascals == 100000.0 &&
        !ui.Status().verticalSpeedMps, "Switch clears filter");
  Check(sensor.Detach(*b) && !ui.Status().selected, "Disconnect clears selection");
  auto again = sensor.Attach({"barometer.external", SourceKind::Replay});
  Check(again && *again != *b, "Reconnect generation");
  Check(sensor.Offer(*b, Sample(clock)) == IngressResult::UnknownSource, "Late callback rejected");
  Check(ui.Select(a), "Select remaining");
  clock.now.monotonicNs += 4 * second;
  Check(ui.Status().pressure && !ui.Status().verticalSpeedMps, "Pressure outlives speed");
  clock.now.monotonicNs += 26 * second;
  Check(ui.Status().pressure.has_value(), "Exact 30 second boundary");
  ++clock.now.monotonicNs;
  Check(!ui.Status().pressure && !ui.Status().verticalSpeedMps, "Pressure expiry");
  auto stale = Sample(clock);
  stale.monotonicNs -= 30 * second + 1;
  Check(sensor.Offer(*a, stale) == IngressResult::Stale, "Old sample rejected");
  Check(sensor.Offer(*a, Sample(clock)) == IngressResult::Accepted, "Fresh recovery");
  Check(ui.Status().pressure && !ui.Status().verticalSpeedMps, "New warmup");
  clock.now.epoch = 2;
  clock.now.monotonicNs = second;
  Check(ui.Sources().empty() && !ui.Status().selected, "Epoch reset revokes sessions");
  Check(sensor.Offer(*a, Sample(clock)) == IngressResult::UnknownSource, "Old epoch token rejected");
  auto c = sensor.Attach({"new", SourceKind::Simulated});
  Check(c && ui.Select(c), "New epoch reattach");
  clock.now.monotonicNs += second;
  Check(sensor.Offer(*c, Sample(clock)) == IngressResult::Accepted, "New epoch data");
  clock.now.monotonicNs -= second;
  Check(!ui.Status().selected && !sensor.Attach({"late", SourceKind::Replay}), "Backwards clock closed");
  Check(sensor.Offer(*c, Sample(clock)) == IngressResult::ClockUnavailable, "Clock error");
  clock.now.monotonicNs += second;
  Check(ui.Sources().empty(), "No restoration of old sessions");
  for (std::size_t i = 0; i < PressureRuntime::kMaxSources; ++i)
    Check(sensor.Attach({"source_" + std::to_string(i), SourceKind::Simulated}).has_value(), "Capacity");
  Check(!sensor.Attach({"overflow", SourceKind::Simulated}), "Capacity bounded");
  clock.now.epoch = 0;
  Check(ui.Sources().empty() && !ui.Status().pressure, "Unavailable clock");
}
}
int main()
{
  Scenario();
  std::cout << checks << " ExploreSense API scenario checks passed\n";
}
