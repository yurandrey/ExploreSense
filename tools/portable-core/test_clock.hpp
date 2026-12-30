// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "exploresense_api/platform_api.hpp"

namespace exploresense::test
{
// Scripted clock: no sleeps or wall-clock dependency.
class TestClock final : public api::IClock
{
public:
  api::ClockReading now{1, 1000000000, 0};
  api::ClockReading Read() const override { return now; }
};
}
