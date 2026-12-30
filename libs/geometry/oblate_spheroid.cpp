#include "geometry/oblate_spheroid.hpp"
#include "geometry/latlon.hpp"

namespace oblate_spheroid
{
double GetDistance(ms::LatLon const & point1, ms::LatLon const & point2)
{
  return detail::LegacyDistance(point1.m_lat, point1.m_lon, point2.m_lat, point2.m_lon);
}
}  // namespace oblate_spheroid
