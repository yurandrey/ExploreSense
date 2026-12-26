#pragma once

#include "kml/types.hpp"

namespace kml
{
// Legacy route geometry can use default zero for missing elevation. Only
// provenance-aware input may explicitly identify an entirely zero profile.
inline constexpr char kExploreSenseExplicitZeroAltitude[] = "exploresense_explicit_zero_altitude_v1";
inline bool AllExploreSenseAltitudesZero(MultiGeometry const & g)
{
  bool any = false;
  for (auto const & line : g.m_lines)
    for (auto const & p : line)
    {
      if (p.GetAltitude() != 0) return false;
      any = true;
    }
  return any;
}
inline bool HasExploreSenseExplicitZeroAltitude(TrackData const & data)
{
  auto const it = data.m_properties.find(kExploreSenseExplicitZeroAltitude);
  return it != data.m_properties.end() && it->second == "1";
}
}  // namespace kml
