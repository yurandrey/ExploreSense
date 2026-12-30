// SPDX-License-Identifier: GPL-3.0-or-later
#include "geometry/oblate_spheroid.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numbers>
#include <stdexcept>

namespace oblate_spheroid
{
namespace
{
// Shared Vincenty equations from the inherited oblate_spheroid module
// and the ExploreSense Java direct/inverse instrument.
constexpr double kA = 6378137.0;
constexpr double kF = 1.0 / 298.257223563;
constexpr double kB = (1.0 - kF) * kA;
constexpr double kMeanRadius = 6371008.8;
constexpr double kLegacyRadius = 6378000.0;
constexpr double kRad = std::numbers::pi_v<double> / 180.0;
constexpr double kUnknown = std::numeric_limits<double>::quiet_NaN();

bool Valid(double lat, double lon)
{
  return lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180;
}
double SignedLongitude(double d)
{
  d = std::fmod(d,360.0);
  return d >= 180 ? d-360 : d < -180 ? d+360 : d == 0 ? 0 : d;
}
double Bearing(double angle)
{
  double d = SignedLongitude(angle/kRad);
  if (d < 0) d += 360;
  return d >= 360 || d == 0 ? 0 : d;
}
double Reduced(double lat) { return std::atan((1-kF)*std::tan(lat*kRad)); }
double CoefficientA(double u) { return 1+u/16384*(4096+u*(-768+u*(320-175*u))); }
double CoefficientB(double u) { return u/1024*(256+u*(-128+u*(74-47*u))); }
double DeltaSigma(double b,double ss,double cs,double c)
{
  return b*ss*(c+b/4*(cs*(-1+2*c*c)-b/6*c*(-3+4*ss*ss)*(-3+4*c*c)));
}
double USquared(double cosSqAlpha) { return cosSqAlpha*(kA*kA-kB*kB)/(kB*kB); }
double Correction(double cosSqAlpha) { return kF/16*cosSqAlpha*(4+kF*(4-3*cosSqAlpha)); }

GeodesicInverse Spherical(double lat1,double lon1,double lat2,double lon2,double radius)
{
  double const p=lat1*kRad,q=lat2*kRad,l=SignedLongitude(lon2-lon1)*kRad;
  double const east=std::cos(q)*std::sin(l);
  double const north=std::cos(p)*std::sin(q)-std::sin(p)*std::cos(q)*std::cos(l);
  double const cross=std::hypot(east,north);
  double const dot=std::sin(p)*std::sin(q)+std::cos(p)*std::cos(q)*std::cos(l);
  double const distance=radius*std::atan2(cross,dot);
  if (cross<1e-12)
    return {distance,kUnknown,kUnknown,true};
  return {distance,std::abs(lat1)==90?kUnknown:Bearing(std::atan2(east,north)),
      std::abs(lat2)==90?kUnknown:Bearing(std::atan2(std::cos(p)*std::sin(l),
          -std::sin(p)*std::cos(q)+std::cos(p)*std::sin(q)*std::cos(l))),true};
}

GeodesicInverse Inverse(double lat1,double lon1,double lat2,double lon2,
                        int iterations,double epsilon,double fallbackRadius)
{
  double const delta=SignedLongitude(lon2-lon1);
  if (lat1==lat2 && (delta==0 || std::abs(lat1)==90))
    return {0,kUnknown,kUnknown,false};
  // Antipodal endpoints have ambiguous azimuth even if a particular
  // floating-point iteration happens to converge.
  if (lat1==-lat2 && (std::abs(delta)==180 || std::abs(lat1)==90))
    return {fallbackRadius*std::numbers::pi_v<double>,kUnknown,kUnknown,true};

  double const u1=Reduced(lat1),u2=Reduced(lat2);
  double const s1=std::sin(u1),c1=std::cos(u1),s2=std::sin(u2),c2=std::cos(u2);
  double const l=delta*kRad;
  double lambda=l;
  double ss=0,cs=0,sigma=0,cosSqAlpha=0,cos2M=0;
  bool converged=false;
  for (int i=0;i<iterations;++i)
  {
    double const sl=std::sin(lambda),cl=std::cos(lambda);
    ss=std::hypot(c2*sl,c1*s2-s1*c2*cl);
    cs=s1*s2+c1*c2*cl;
    if (ss<1e-15) return Spherical(lat1,lon1,lat2,lon2,fallbackRadius);
    sigma=std::atan2(ss,cs);
    double const sa=c1*c2*sl/ss;
    cosSqAlpha=std::max(0.0,1-sa*sa);
    cos2M=cosSqAlpha<1e-15?0:cs-2*s1*s2/cosSqAlpha;
    double const cc=Correction(cosSqAlpha);
    double const next=l+(1-cc)*kF*sa*(sigma+cc*ss*(cos2M+cc*cs*(-1+2*cos2M*cos2M)));
    if (std::abs(next-lambda)<epsilon)
    {
      // Retain the evaluated lambda and its associated sigma together.
      converged=true;
      break;
    }
    lambda=next;
  }
  if (!converged) return Spherical(lat1,lon1,lat2,lon2,fallbackRadius);
  double const u=USquared(cosSqAlpha),a=CoefficientA(u),b=CoefficientB(u);
  double const distance=kB*a*(sigma-DeltaSigma(b,ss,cs,cos2M));
  double const sl=std::sin(lambda),cl=std::cos(lambda);
  if (!(distance>=0) || !std::isfinite(distance))
    return Spherical(lat1,lon1,lat2,lon2,fallbackRadius);
  return {distance,std::abs(lat1)==90?kUnknown:Bearing(std::atan2(c2*sl,c1*s2-s1*c2*cl)),
      std::abs(lat2)==90?kUnknown:Bearing(std::atan2(c1*sl,-s1*c2+c1*s2*cl)),false};
}
}  // namespace

GeodesicInverse GetInverse(double lat1,double lon1,double lat2,double lon2)
{
  if (!Valid(lat1,lon1)||!Valid(lat2,lon2)) throw std::invalid_argument("Invalid geodesic coordinates");
  return Inverse(lat1,lon1,lat2,lon2,200,1e-12,kMeanRadius);
}
double detail::LegacyDistance(double lat1,double lon1,double lat2,double lon2)
{
  if (!Valid(lat1,lon1)||!Valid(lat2,lon2)) return kUnknown;
  return Inverse(lat1,lon1,lat2,lon2,10,1e-10,kLegacyRadius).distanceM;
}

GeodesicPoint GetDestination(double lat,double lon,double azimuth,double distance)
{
  if (!Valid(lat,lon)||!(azimuth>=0&&azimuth<=360&&distance>=0&&distance<=20000000))
    throw std::invalid_argument("Invalid direct geodesic");
  if (distance==0) return {lat,lon};
  if (std::abs(lat)==90) throw std::invalid_argument("Undefined heading at pole");
  double const alpha=SignedLongitude(azimuth)*kRad,u=Reduced(lat);
  double const su=std::sin(u),cu=std::cos(u),sa=std::sin(alpha),ca=std::cos(alpha);
  double const sigma1=std::atan2(std::tan(u),ca);
  double const sinAlpha=cu*sa,cosSqAlpha=std::max(0.0,1-sinAlpha*sinAlpha);
  double const usq=USquared(cosSqAlpha),a=CoefficientA(usq),b=CoefficientB(usq);
  double const base=distance/(kB*a);
  double sigma=base;
  bool converged=false;
  for (int i=0;i<100;++i)
  {
    double const next=base+DeltaSigma(b,std::sin(sigma),std::cos(sigma),std::cos(2*sigma1+sigma));
    if (std::abs(next-sigma)<1e-12) { sigma=next;converged=true;break; }
    sigma=next;
  }
  if (!converged) throw std::runtime_error("Direct geodesic did not converge");
  double const ss=std::sin(sigma),cs=std::cos(sigma),c2=std::cos(2*sigma1+sigma);
  double const tmp=su*ss-cu*cs*ca;
  double const phi2=std::atan2(su*cs+cu*ss*ca,(1-kF)*std::hypot(sinAlpha,tmp));
  double const lambda=std::atan2(ss*sa,cu*cs-su*ss*ca);
  double const cc=Correction(cosSqAlpha);
  double const l=lambda-(1-cc)*kF*sinAlpha*(sigma+cc*ss*(c2+cc*cs*(-1+2*c2*c2)));
  return {phi2/kRad,SignedLongitude(lon+l/kRad)};
}
}  // namespace oblate_spheroid
