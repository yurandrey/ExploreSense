// SPDX-License-Identifier: GPL-3.0-or-later
#include "../portable-core/scenario_runner.hpp"

#include <array>
#include <cstdlib>
#include <iostream>
#include <stdexcept>

int main()
{
  using namespace exploresense::test;
  unsigned checks = 0;
  auto check = [&](bool ok, char const * message) {
    ++checks;
    if (!ok) { std::cerr << message << '\n'; std::exit(1); }
  };
  auto result = RunMultiDeviceScenario();
  if (!result.passed) std::cerr << result.failedStep << ": " << result.error << '\n';
  check(result.passed && result.completed == 8u,"Multi-device scenario");
  TestPlatform p;
  check(!p.AddDevice("",{}) && !p.AddDevice("bad/id",{}),"Invalid device identifiers");
  for (std::size_t i=0;i<TestPlatform::kMaxDevices;++i)
    check(p.AddDevice("device_"+std::to_string(i),{}),"Device capacity");
  check(!p.AddDevice("extra",{}),"Bounded devices");
  bool caught = false;
  try { (void)p.Device("missing"); }
  catch (std::out_of_range const &) { caught = true; }
  check(caught,"Unknown device");
  int calls = 0;
  std::array<ScenarioStep,3> const script{{
    {"first",[&](TestPlatform &){ ++calls; }},
    {"failure",[](TestPlatform &){ throw std::runtime_error("test fault"); }},
    {"must not execute",[&](TestPlatform &){ ++calls; }}
  }};
  result = RunScenario(p,script);
  check(!result.passed && result.completed == 1u && result.failedStep == "failure" &&
        result.error == "test fault" && calls == 1,"Failure stops execution");
  std::array<ScenarioStep,2> const invalid{{script[0],{"invalid",{}}}};
  result = RunScenario(p,invalid);
  check(!result.passed && result.completed == 0u && calls == 1,"Whole script validation");
  check(!RunScenario(p,{}).passed,"Empty script rejected");
  std::cout << checks << " ExploreSense test platform checks passed\n";
}
