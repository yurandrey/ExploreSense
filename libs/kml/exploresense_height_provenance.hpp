// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cmath>
#include <cstddef>

namespace kml
{
inline constexpr std::size_t kExploreSenseMeasurementFields = 14;

// Explicit EGM2008 observations have immutable source/derivation semantics.
// Legacy fields retain their original validation; they are never reinterpreted.
inline bool ValidExploreSenseHeightProvenance(int field, double value, double uncertainty,
                                             double offset, int source, bool derived)
{
  if (field == 13)
    return source == 2 && derived && offset == 0 && uncertainty == -1 &&
           value >= -32767 && value <= 32767;
  if (field == 14)
    return source == 1 && derived && std::abs(offset) <= 5000 &&
           value >= -500 && value <= 11000;
  return true;
}

}  // namespace kml
