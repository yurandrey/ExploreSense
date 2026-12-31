// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_astronomy.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numbers>
#include <stdexcept>
#include <utility>

namespace terrain::astronomy
{
namespace
{
// Port of the existing ExploreSense Astronomy.java approximation.
// Orbital elements: Schlyter, after van Flandern/Pulkkinen.
// https://www.stjarnhimlen.se/comp/ppcomp.html
// Horizon definitions: https://aa.usno.navy.mil/faq/RST_defs
// Polaris ICRS J2000: SIMBAD, van Leeuwen 2007; IAU 1976 precession.
constexpr std::int64_t kMaxDayMs = 27LL * 3600000;
constexpr double kRad = std::numbers::pi_v<double> / 180.0;
struct Ecliptic { double lon, lat, radius; };
double rad(double d) { return d*kRad; }
double deg(double d) { return d/kRad; }
double sin(double d) { return std::sin(rad(d)); }
double cos(double d) { return std::cos(rad(d)); }
double normalize(double d)
{
  double const v=std::fmod(d,360.0);
  double const result = v < 0 ? v + 360.0 : v;
  return result >= 360.0 || result == 0 ? 0.0 : result;
}
double julian(std::int64_t ms)
{
  if(ms<kMinUtcMs||ms>kMaxUtcMs) throw std::invalid_argument("Date outside ephemeris range");
  return static_cast<double>(ms)/86400000.0+2440587.5;
}
void validateLocation(double latitude,double longitude)
{
  if(!(latitude>=-90&&latitude<=90&&longitude>=-180&&longitude<=180))
    throw std::invalid_argument("Invalid astronomy location");
}
void validateBody(Body body)
{
  if(body!=Body::Sun&&body!=Body::Moon&&body!=Body::Polaris)
    throw std::invalid_argument("Unknown celestial body");
}
double kepler(double meanDeg, double eccentricity)
  {
    double m = rad(normalize(meanDeg)), e = m;
    for (int i = 0; i < 6; i++)
      e -= (e - eccentricity * std::sin(e) - m) / (1 - eccentricity * std::cos(e));
    return e;
  }

Ecliptic sun(double day)
  {
    double m = 356.0470 + 0.9856002585 * day;
    double w = 282.9404 + 0.0000470935 * day;
    double eccentricity = 0.016709 - 1.151e-9 * day;
    double e = kepler(m, eccentricity);
    double x = std::cos(e) - eccentricity;
    double y = std::sqrt(1 - eccentricity * eccentricity) * std::sin(e);
    return Ecliptic{normalize(deg(std::atan2(y, x)) + w), 0, std::hypot(x, y)};
  }

Ecliptic moon(double day)
  {
    double node = normalize(125.1228 - 0.0529538083 * day);
    double w = normalize(318.0634 + 0.1643573223 * day);
    double m = normalize(115.3654 + 13.0649929509 * day);
    double ms = normalize(356.0470 + 0.9856002585 * day);
    double ls = ms + 282.9404 + 0.0000470935 * day;
    double lm = m + w + node;
    double d = normalize(lm - ls), f = normalize(lm - node);
    double eccentricity = 0.054900;
    double e = kepler(m, eccentricity);
    double xv = 60.2666 * (std::cos(e) - eccentricity);
    double yv = 60.2666 * std::sqrt(1 - eccentricity * eccentricity) * std::sin(e);
    double radius = std::hypot(xv, yv);
    double argument = deg(std::atan2(yv, xv)) + w;
    double x = cos(node) * cos(argument) - sin(node) * sin(argument) * cos(5.1454);
    double y = sin(node) * cos(argument) + cos(node) * sin(argument) * cos(5.1454);
    double z = sin(argument) * sin(5.1454);
    double lon = deg(std::atan2(y, x));
    double lat = deg(std::atan2(z, std::hypot(x, y)));
    lon += -1.274 * sin(m - 2*d) + 0.658 * sin(2*d) - 0.186 * sin(ms)
        - 0.059 * sin(2*m - 2*d) - 0.057 * sin(m - 2*d + ms) + 0.053 * sin(m + 2*d)
        + 0.046 * sin(2*d - ms) + 0.041 * sin(m - ms) - 0.035 * sin(d)
        - 0.031 * sin(m + ms) - 0.015 * sin(2*f - 2*d) + 0.011 * sin(m - 4*d);
    lat += -0.173 * sin(f - 2*d) - 0.055 * sin(m - f - 2*d)
        - 0.046 * sin(m + f - 2*d) + 0.033 * sin(f + 2*d) + 0.017 * sin(2*m + f);
    radius += -0.58 * cos(m - 2*d) - 0.46 * cos(2*d);
    return Ecliptic{normalize(lon), lat, radius};
  }

double sidereal(double jd, double longitude)
  {
    double d = jd - 2451545.0, t = d / 36525.0;
    return normalize(280.46061837 + 360.98564736629 * d + 0.000387933 * t*t -
        t*t*t / 38710000.0 + longitude);
  }

Horizontal horizontal(double x, double y, double z, double latitude, double lst)
  {
    double meridian = x * cos(lst) + y * sin(lst);
    double east = -x * sin(lst) + y * cos(lst);
    double north = z * cos(latitude) - meridian * sin(latitude);
    double up = z * sin(latitude) + meridian * cos(latitude);
    double horizon = std::hypot(east, north);
    double azimuth = horizon <= 1e-10 * std::hypot(horizon, up) ?
        std::numeric_limits<double>::quiet_NaN() : normalize(deg(std::atan2(east, north)));
    return Horizontal{azimuth, deg(std::atan2(up, horizon))};
  }

}  // namespace

Horizontal Position(Body body, double latitude, double longitude, std::int64_t utcMs)
  {
    validateLocation(latitude, longitude);
    validateBody(body);
    double jd = julian(utcMs), day = jd - 2451543.5;
    double lst = sidereal(jd, longitude);
    if (body == Body::Polaris)
    {
      double t = (jd - 2451545.0) / 36525.0;
      double zeta = (2306.2181*t + 0.30188*t*t + 0.017998*t*t*t) / 3600;
      double z = (2306.2181*t + 1.09468*t*t + 0.018203*t*t*t) / 3600;
      double theta = (2004.3109*t - 0.42665*t*t - 0.041833*t*t*t) / 3600;
      double ra = 37.95456067, dec = 89.26410897;
      double a = cos(dec) * sin(ra + zeta);
      double bb = cos(theta) * cos(dec) * cos(ra + zeta) - sin(theta) * sin(dec);
      double cc = sin(theta) * cos(dec) * cos(ra + zeta) + cos(theta) * sin(dec);
      double nextRa = deg(std::atan2(a, bb)) + z;
      double nextDec = deg(std::atan2(cc, std::hypot(a, bb)));
      return horizontal(cos(nextDec)*cos(nextRa), cos(nextDec)*sin(nextRa),
          sin(nextDec), latitude, lst);
    }
    Ecliptic p = body == Body::Sun ? sun(day) : moon(day);
    double x = p.radius * cos(p.lat) * cos(p.lon);
    double y = p.radius * cos(p.lat) * sin(p.lon);
    double z = p.radius * sin(p.lat);
    double obliquity = 23.4393 - 3.563e-7 * day;
    double ye = y * cos(obliquity) - z * sin(obliquity);
    double ze = y * sin(obliquity) + z * cos(obliquity);
    if (body == Body::Moon)
    {
      // Moon radius is in equatorial Earth radii. Subtract the sea-level ellipsoid observer.
      double u = std::atan(0.99664719 * std::tan(rad(latitude)));
      double rhoCos = std::cos(u), rhoSin = 0.99664719 * std::sin(u);
      x -= rhoCos * cos(lst);
      ye -= rhoCos * sin(lst);
      ze -= rhoSin;
    }
    return horizontal(x, ye, ze, latitude, lst);
  }

LunarPhase Phase(std::int64_t utcMs)
  {
    double day = julian(utcMs) - 2451543.5;
    Ecliptic s = sun(day), m = moon(day);
    double elongation = normalize(m.lon - s.lon);
    int sector = static_cast<int>(std::floor((elongation + 22.5) / 45)) % 8;
    double fraction = (1 - cos(m.lat) * cos(elongation)) / 2;
    return LunarPhase{sector, std::clamp(fraction, 0.0, 1.0)};
  }



std::optional<Shadow> CalculateShadow(Horizontal const & sun,double heightM)
{
  if(!(heightM>=.001&&heightM<=1000&&sun.altitudeDeg>1&&sun.altitudeDeg<89.9)||
      !(sun.azimuthDeg>=0&&sun.azimuthDeg<360))
    return std::nullopt;
  double const az=normalize(sun.azimuthDeg+180);
  return Shadow{heightM/std::tan(rad(sun.altitudeDeg)),az,normalize(-az)};
}

namespace
{
void ValidateInterval(std::int64_t start,std::int64_t end)
{
  (void)julian(start);(void)julian(end);
  if(end<=start||end-start>kMaxDayMs)
    throw std::invalid_argument("Invalid astronomy day interval");
}
State SkylineState(HorizonResult const & horizon,Horizontal const & sun)
{
  if(!std::isfinite(sun.azimuthDeg)) return State::Unknown;
  double const angle=horizon.AngleAt(sun.azimuthDeg);
  if(!std::isfinite(angle)) return State::Unknown;
  return sun.altitudeDeg>=angle+kSunHorizon?State::Above:State::Below;
}
template<typename Evaluate,typename Direction>
DayEvents Search(std::int64_t start,std::int64_t end,std::int64_t step,
                 Evaluate evaluate,Direction direction,std::stop_token stop)
{
  ValidateInterval(start,end);
  DayEvents out{{},std::nullopt,0};
  auto read=[&](std::int64_t time){
    CheckCancelled(stop);
    auto const state=evaluate(time);
    if(state==State::Unknown)++out.unknownEvaluations;
    return state;
  };
  auto previous=read(start);
  std::int64_t duration=0;
  for(auto left=start;left<end;)
  {
    auto const right=std::min(end,left+step);
    auto const next=read(right);
    if(previous!=State::Unknown&&next!=State::Unknown)
    {
      if(previous==next)
      {
        if(previous==State::Above)duration+=right-left;
      }
      else
      {
        auto lo=left,hi=right;
        bool valid=true;
        while(hi-lo>1000)
        {
          auto const mid=lo+(hi-lo)/2;
          auto const state=read(mid);
          if(state==State::Unknown){valid=false;break;}
          if(state==previous)lo=mid;
          else hi=mid;
        }
        if(valid)
        {
          bool const rising=next==State::Above;
          if(hi<end)out.events.push_back({hi,rising,direction(hi)});
          duration+=rising?right-hi:hi-left;
        }
      }
    }
    previous=next;left=right;
  }
  CheckCancelled(stop);
  if(out.Complete())out.aboveMs=duration;
  return out;
}
}  // namespace

DayEvents Events(Body body,double latitude,double longitude,std::int64_t start,
    std::int64_t end,double horizonDeg,std::stop_token stop)
{
  validateLocation(latitude,longitude);validateBody(body);
  if(!(horizonDeg>=-90&&horizonDeg<=90))
    throw std::invalid_argument("Invalid astronomy horizon");
  auto position=[&](std::int64_t time){return Position(body,latitude,longitude,time);};
  return Search(start,end,300000,[&](auto time){
    return position(time).altitudeDeg>=horizonDeg?State::Above:State::Below;
  },[&](auto time){return position(time).azimuthDeg;},stop);
}

DayEvents TerrainEvents(HorizonResult const & horizon,std::int64_t start,
    std::int64_t end,std::stop_token stop)
{
  return Search(start,end,60000,[&](auto time){return TerrainCurrent(horizon,time).visibility;},
      [&](auto time){return TerrainCurrent(horizon,time).position.azimuthDeg;},stop);
}
Current OrdinaryCurrent(Point const & point,std::int64_t utcMs)
{
  auto const sun=Position(Body::Sun,point.latitude(),point.longitude(),utcMs);
  return {sun,sun.altitudeDeg>=kSunHorizon?State::Above:State::Below};
}
Current TerrainCurrent(HorizonResult const & horizon,std::int64_t utcMs)
{
  auto const sun=Position(Body::Sun,horizon.observer.latitude(),horizon.observer.longitude(),utcMs);
  return {sun,SkylineState(horizon,sun)};
}
double ScreenBearing(double bearing,double trueHeading)
{
  if(!std::isfinite(bearing))return std::numeric_limits<double>::quiet_NaN();
  // Normalize individually to avoid overflow for finite but extreme inputs.
  return normalize(normalize(bearing)-(std::isfinite(trueHeading)?normalize(trueHeading):0));
}

SolarBeam CalculateSolarBeam(IElevationSurface const & surface, Point const & point,
    double observerOffset, std::int64_t utcMs, ShadowRaySettings const & settings,
    std::stop_token stop)
{
  CheckCancelled(stop);
  auto const sun=Position(Body::Sun,point.latitude(),point.longitude(),utcMs);
  return {sun,CalculateShadowRay(surface,point,observerOffset,sun.azimuthDeg,sun.altitudeDeg,settings,stop)};
}
SolarFieldResult CalculateSolarField(IElevationSurface const & surface,
    std::span<Point const> points,double observerOffset,std::int64_t utcMs,
    ShadowRaySettings const & settings,std::size_t maxReads,std::stop_token stop)
{
  auto const intervals=settings.Intervals();
  RequireObserverOffset(observerOffset);
  (void)julian(utcMs);
  if(points.size()>kMaxSolarFieldPoints || maxReads>kMaxSolarFieldReads)
    throw std::invalid_argument("Solar field budget exceeded");
  CheckCancelled(stop);
  SolarFieldResult out{surface.GetInfo(),utcMs,observerOffset,settings,{},0};
  out.samples.reserve(points.size());
  std::size_t remaining=maxReads;
  double const nan=std::numeric_limits<double>::quiet_NaN();
  for(auto const & point:points)
  {
    CheckCancelled(stop);
    auto const sun=Position(Body::Sun,point.latitude(),point.longitude(),utcMs);
    bool const day=sun.altitudeDeg>0;
    bool const zenith=sun.altitudeDeg==90;
    bool const unsupported=day && !zenith &&
        (std::abs(point.latitude())==90 || !std::isfinite(sun.azimuthDeg));
    std::size_t const bound=!day || unsupported?0:zenith?1:intervals+1;
    if(bound>remaining)
      throw std::invalid_argument("Solar field DEM read budget exceeded");
    remaining-=bound;
    out.samples.push_back({point,sun,day?BeamState::Unknown:BeamState::Night,
                          {},nan,0,0,0,0,unsupported});
  }
  // The ray kernel already checks per-read cancellation and source identity.
  // Night does not need a ground lookup; leave its reading unavailable.
  for(auto & sample:out.samples)
  {
    CheckCancelled(stop);
    if(sample.state==BeamState::Night || sample.unsupportedGeometry) continue;
    auto const ray=CalculateShadowRay(surface,sample.point,observerOffset,
        sample.sun.azimuthDeg,sample.sun.altitudeDeg,settings,stop);
    if(!(ray.source==out.source) || ray.elevationReads>maxReads-out.elevationReads)
      throw std::runtime_error("Solar field source or read budget changed");
    sample.state=ray.state;
    sample.ground=ray.ground;
    sample.firstObstructionMeters=ray.firstObstructionMeters;
    sample.availableSamples=ray.availableSamples;
    sample.missingTileSamples=ray.missingTileSamples;
    sample.voidSamples=ray.voidSamples;
    sample.elevationReads=ray.elevationReads;
    out.elevationReads+=ray.elevationReads;
  }
  CheckCancelled(stop);
  if(!(out.source==surface.GetInfo()))
    throw std::runtime_error("Terrain source changed during solar field");
  CheckCancelled(stop);
  return out;
}
}  // namespace terrain::astronomy
