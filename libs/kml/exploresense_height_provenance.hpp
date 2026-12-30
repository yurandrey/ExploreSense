// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cmath>
#include <cstddef>
#include <string_view>

namespace kml
{
inline constexpr std::size_t kExploreSenseMeasurementFields = 14;
inline constexpr char kExploreSenseGeometryHeightReferenceProperty[] =
    "exploresense_geometry_height_reference_v1";

enum class ExploreSenseHeightReference : int
{
  Unknown=0, Wgs84Ellipsoid=1, Egm2008=2, Egm96=3
};

inline ExploreSenseHeightReference ParseExploreSenseGeometryHeightReference(std::string_view value)
{
  if(value=="WGS84_ELLIPSOID") return ExploreSenseHeightReference::Wgs84Ellipsoid;
  if(value=="EGM2008") return ExploreSenseHeightReference::Egm2008;
  if(value=="EGM96") return ExploreSenseHeightReference::Egm96;
  return ExploreSenseHeightReference::Unknown;
}

inline std::string_view ExploreSenseHeightReferenceName(ExploreSenseHeightReference reference)
{
  switch(reference)
  {
  case ExploreSenseHeightReference::Wgs84Ellipsoid: return "WGS84_ELLIPSOID";
  case ExploreSenseHeightReference::Egm2008: return "EGM2008";
  case ExploreSenseHeightReference::Egm96: return "EGM96";
  case ExploreSenseHeightReference::Unknown: return {};
  }
  return {};
}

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
