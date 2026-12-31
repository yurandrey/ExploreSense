// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_geometry.hpp"

#include <cmath>
#include <numbers>
#include <stdexcept>
#include <utility>

namespace terrain
{
namespace
{
struct Vector
{
  double x, y, z;

  Vector Cross(Vector const & b) const
  {
    return {y * b.z - z * b.y, z * b.x - x * b.z, x * b.y - y * b.x};
  }
  double Dot(Vector const & b) const { return x * b.x + y * b.y + z * b.z; }
  double Norm() const { return std::hypot(std::hypot(x, y), z); }
  Vector Scale(double n) const { return {x * n, y * n, z * n}; }
  Vector Plus(Vector const & b) const { return {x + b.x, y + b.y, z + b.z}; }
};

Vector ToVector(Point const & p)
{
  if (p.latitude() == 90.0)
    return {0.0, 0.0, 1.0};
  if (p.latitude() == -90.0)
    return {0.0, 0.0, -1.0};
  double const lat = std::numbers::pi_v<double> * p.latitude() / 180.0;
  double const lon = std::numbers::pi_v<double> * p.longitude() / 180.0;
  return {std::cos(lat) * std::cos(lon), std::cos(lat) * std::sin(lon), std::sin(lat)};
}

Point FromVector(Vector const & p)
{
  return {std::atan2(p.z, std::hypot(p.x, p.y)) * 180.0 / std::numbers::pi_v<double>,
          std::atan2(p.y, p.x) * 180.0 / std::numbers::pi_v<double>};
}
}  // namespace

Point::Point(double latitude, double longitude)
  : m_latitude(latitude), m_longitude(longitude)
{
  if (!std::isfinite(latitude) || latitude < -90.0 || latitude > 90.0)
    throw std::invalid_argument("Invalid latitude");
  if (!std::isfinite(longitude) || longitude < -180.0 || longitude > 180.0)
    throw std::invalid_argument("Invalid longitude");

  if (m_longitude == 180.0)
    m_longitude = -180.0;
  if (std::abs(m_latitude) == 90.0)
    m_longitude = 0.0;
  // Canonicalize signed zero so equality and serialized coordinates agree.
  if (m_latitude == 0.0)
    m_latitude = 0.0;
  if (m_longitude == 0.0)
    m_longitude = 0.0;
}

EarthPosition ToEarthPosition(Point const & point,double ellipsoidalMeters)
{
  // Domain deliberately covers terrestrial mapping and orbital cameras,
  // not ambiguous points near the ellipsoid center.
  if(!(ellipsoidalMeters>=-100000.0 && ellipsoidalMeters<=1000000000.0))
    throw std::invalid_argument("Invalid ellipsoidal height for Earth position");
  double constexpr axis=6378137.0;
  double constexpr flattening=1.0/298.257223563;
  double constexpr e2=flattening*(2-flattening);
  if(std::abs(point.latitude())==90.0)
    return {0,0,std::copysign(axis*(1-flattening)+ellipsoidalMeters,point.latitude())};
  double constexpr rad=std::numbers::pi_v<double>/180.0;
  double const latitude=point.latitude()*rad,longitude=point.longitude()*rad;
  double const sine=std::sin(latitude),cosine=std::cos(latitude);
  double const normal=axis/std::sqrt(1-e2*sine*sine);
  return {(normal+ellipsoidalMeters)*cosine*std::cos(longitude),
          (normal+ellipsoidalMeters)*cosine*std::sin(longitude),
          (normal*(1-e2)+ellipsoidalMeters)*sine};
}

double Distance(Point const & from, Point const & to)
{
  // Identical coordinates have exactly zero distance, irrespective of
  // floating-point contraction in a.Cross(a).
  if (from == to)
    return 0.0;
  Vector const a = ToVector(from);
  Vector const b = ToVector(to);
  return kEarthRadiusMeters * std::atan2(a.Cross(b).Norm(), a.Dot(b));
}

Point Destination(Point const & origin, double bearingDegrees, double distanceMeters)
{
  if (std::abs(origin.latitude()) == 90.0 || !(bearingDegrees >= 0.0 && bearingDegrees <= 360.0) ||
      !(distanceMeters >= 0.0 && distanceMeters < std::numbers::pi_v<double> * kEarthRadiusMeters))
    throw std::invalid_argument("Invalid geographic destination");
  if (distanceMeters == 0.0)
    return origin;

  double const lat = std::numbers::pi_v<double> * origin.latitude() / 180.0;
  double const lon = std::numbers::pi_v<double> * origin.longitude() / 180.0;
  double const azimuth = std::numbers::pi_v<double> * (bearingDegrees == 360.0 ? 0.0 : bearingDegrees) / 180.0;
  Vector const north{-std::sin(lat) * std::cos(lon), -std::sin(lat) * std::sin(lon), std::cos(lat)};
  Vector const east{-std::sin(lon), std::cos(lon), 0.0};
  Vector const direction = north.Scale(std::cos(azimuth)).Plus(east.Scale(std::sin(azimuth)));
  double const theta = distanceMeters / kEarthRadiusMeters;
  Vector const point = ToVector(origin).Scale(std::cos(theta)).Plus(direction.Scale(std::sin(theta)));
  return FromVector(point);
}

Arc::Arc(Point from, Point to)
  : m_from(std::move(from)), m_to(std::move(to)), m_start{}, m_tangent{}, m_angle(0.0)
{
  // Equality is canonicalized by Point (including date line and poles).
  // Do not normalize a residual cross product of identical vectors.
  if (m_from == m_to)
    return;
  Vector const start = ToVector(m_from);
  Vector const end = ToVector(m_to);
  Vector const cross = start.Cross(end);
  double const sine = cross.Norm();
  double const cosine = start.Dot(end);
  m_angle = std::atan2(sine, cosine);
  if (cosine < 0.0 && sine < 1e-12)
    throw std::invalid_argument("Ambiguous antipodal arc");

  Vector tangent{0.0, 0.0, 0.0};
  if (sine != 0.0)
    tangent = cross.Scale(1.0 / sine).Cross(start);
  m_start[0] = start.x;
  m_start[1] = start.y;
  m_start[2] = start.z;
  m_tangent[0] = tangent.x;
  m_tangent[1] = tangent.y;
  m_tangent[2] = tangent.z;
}

Point Arc::At(double fraction) const
{
  if (!std::isfinite(fraction) || fraction < 0.0 || fraction > 1.0)
    throw std::invalid_argument("Invalid arc fraction");
  if (fraction == 0.0 || m_angle == 0.0)
    return m_from;
  if (fraction == 1.0)
    return m_to;

  double const theta = m_angle * fraction;
  Vector const start{m_start[0], m_start[1], m_start[2]};
  Vector const tangent{m_tangent[0], m_tangent[1], m_tangent[2]};
  Vector const point = start.Scale(std::cos(theta)).Plus(tangent.Scale(std::sin(theta)));
  return FromVector(point);
}
}  // namespace terrain
