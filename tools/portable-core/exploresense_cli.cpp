// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/pressure_runtime.hpp"
#include "test_clock.hpp"
#include "scenario_runner.hpp"

#include <cmath>
#include <iostream>
#include <string_view>

int main(int argc, char ** argv)
{
  using namespace exploresense::api;
  if (argc == 2 && std::string_view(argv[1]) == "multi-device-demo")
  {
    auto const result = exploresense::test::RunMultiDeviceScenario();
    if (!result.passed)
    {
      std::cerr << result.failedStep << ": " << result.error << '\n';
      return 1;
    }
    std::cout << "{\"passed\":true,\"completed_steps\":" << result.completed << "}\n";
    return 0;
  }
  if (argc != 2 || std::string_view(argv[1]) != "pressure-demo")
  {
    std::cerr << "Usage: exploresense-cli pressure-demo | multi-device-demo\n";
    return 2;
  }
  exploresense::test::TestClock clock;
  PressureRuntime runtime(clock);
  IPressureCore & core = runtime;
  IPressureIngress & ingress = runtime;
  auto source = ingress.Attach({"demo", SourceKind::Simulated});
  if (!source || !core.Select(source)) return 1;
  for (int i = 0; i < 5; ++i)
  {
    clock.now.monotonicNs = 1000000000LL * (i + 1);
    auto const p = 101325.0 * std::pow(1.0 - 2.0 * i / 44330.0, 5.255);
    if (ingress.Offer(*source, {clock.now.epoch, clock.now.monotonicNs, p, std::nullopt}) != IngressResult::Accepted)
      return 1;
  }
  auto status = core.Status();
  if (!status.pressure || !status.verticalSpeedMps || std::abs(*status.verticalSpeedMps - 2.0) >= 0.03)
    return 1;
  std::cout << "{\"pressure_pa\":" << status.pressure->pascals
            << ",\"vertical_speed_mps\":" << *status.verticalSpeedMps << "}\n";
  return 0;
}
