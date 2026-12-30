// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "exploresense_api/sensor_api.hpp"

namespace exploresense::api
{
enum class SelectionMode { Manual, Automatic };
struct SelectionPolicy
{
  SelectionMode mode = SelectionMode::Automatic;
  // Stable logical IDs, ordered preferred first. Manual requires one
  // primary ID; others are fallback preferences.
  std::vector<std::string> preferred;
  bool fallback = false; // Manual only.
  bool allowDerived = false;
  bool allowTestSources = false; // Explicit opt-in; not a production permission.
  std::int64_t recoveryNs = 2000000000;
};
struct SelectedMeasurement
{
  SourceToken token;
  SourceInfo source;
  MeasurementSample sample;
};
}  // namespace exploresense::api
