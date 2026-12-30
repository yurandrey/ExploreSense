#pragma once

namespace ms
{
class LatLon;
}  // namespace ms

namespace oblate_spheroid
{
struct GeodesicInverse
{
  double distanceM;
  double initialDeg;
  double finalDeg; // Forward bearing at destination, not back bearing.
  bool approximate;
};
struct GeodesicPoint
{
  double lat, lon;
};

// WGS84 Vincenty inverse, with explicit mean-radius spherical fallback.
// Angles in degrees, clockwise from true north. Coincident points have
// zero distance and undefined (NaN) bearings. A pole's bearing is undefined;
// antipodal ambiguity and nonconvergence are not hidden.
GeodesicInverse GetInverse(double lat1, double lon1, double lat2, double lon2);

// WGS84 direct, 0..20,000 km. Nonzero distance from an exact pole is
// rejected since the instrument heading there is undefined.
GeodesicPoint GetDestination(double lat, double lon, double azimuthDeg, double distanceM);

// Existing engine distance API: keeps the legacy iteration budget and
// spherical fallback radius for map callers.
double GetDistance(ms::LatLon const & point1, ms::LatLon const & point2);

namespace detail
{
// Shared scalar kernel for the existing LatLon adapter and portable tests.
double LegacyDistance(double lat1, double lon1, double lat2, double lon2);
}  // namespace detail
}  // namespace oblate_spheroid
