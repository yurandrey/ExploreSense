// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

namespace terrain
{
// IUGG mean Earth radius. These are horizontal spherical approximations,
// not ellipsoidal survey/geodesic distances.
double constexpr kEarthRadiusMeters = 6371008.8;

class Point
{
public:
  Point(double latitude, double longitude);

  double latitude() const { return m_latitude; }
  double longitude() const { return m_longitude; }

  friend bool operator==(Point const &, Point const &) = default;

private:
  double m_latitude;
  double m_longitude;
};

// Earth-centered, Earth-fixed WGS84 Cartesian coordinates in metres.
// Height here is ellipsoidal h, NOT EGM2008 orthometric H.
// No GPU floats, map projection or visual exaggeration in this conversion.
struct EarthPosition
{
  double x,y,z;
};
EarthPosition ToEarthPosition(Point const & point,double ellipsoidalMeters);

double Distance(Point const & from, Point const & to);

// Bearing is clockwise from true north. Exact-pole initial bearings are
// undefined and rejected rather than assigned an arbitrary direction.
Point Destination(Point const & origin, double bearingDegrees, double distanceMeters);

// Unique shortest great-circle arc. Antipodal or numerically ambiguous
// endpoints require an intermediate point.
class Arc
{
public:
  Arc(Point from, Point to);

  double DistanceMeters() const { return kEarthRadiusMeters * m_angle; }
  Point At(double fraction) const;

private:
  Point m_from;
  Point m_to;
  double m_start[3];
  double m_tangent[3];
  double m_angle;
};
}  // namespace terrain
