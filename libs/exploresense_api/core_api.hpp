// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/sensor_api.hpp"
#include "exploresense_api/task_api.hpp"

#include <optional>
#include <vector>

namespace exploresense::api
{
inline constexpr unsigned kApiMajor = 0, kApiMinor = 5;

struct PressureSource
{
  SourceToken token;
  SourceInfo info;
};
struct PressureStatus
{
  std::optional<PressureSource> selected;
  std::optional<PressureSample> pressure;
  std::optional<double> verticalSpeedMps;
};

class IPressureCore
{
public:
  virtual ~IPressureCore() = default;
  virtual std::vector<PressureSource> Sources() = 0;
  // nullopt explicitly clears selection. Unknown token leaves selection unchanged.
  virtual bool Select(std::optional<SourceToken> token) = 0;
  virtual PressureStatus Status() = 0;
};
}  // namespace exploresense::api
