// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "test_platform.hpp"

#include <functional>
#include <span>

namespace exploresense::test
{
struct ScenarioStep
{
  std::string name;
  std::function<void(TestPlatform &)> action;
};
struct ScenarioResult
{
  bool passed = false;
  std::size_t completed = 0;
  std::string failedStep;
  std::string error;
};
// Executes a bounded typed script in order. Each step explicitly drives the
// clock of the relevant device. No global concurrent timeline or rollback.
// Stops on first failure, including thrown assertions.
ScenarioResult RunScenario(TestPlatform & platform, std::span<ScenarioStep const> steps);
ScenarioResult RunMultiDeviceScenario();
}  // namespace exploresense::test
