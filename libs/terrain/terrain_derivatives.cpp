// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_derivatives.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <limits>
#include <stdexcept>
#include <utility>

namespace terrain
{
namespace
{
double constexpr kWgs84SemiMajorAxis = 6378137.0;
double constexpr kWgs84EccentricitySquared = 6.6943799901413165e-3;
double constexpr kPi = 3.141592653589793238462643383279502884;

double Radians(double degrees)
{
  return degrees * kPi / 180.0;
}
double Degrees(double radians)
{
  return radians * 180.0 / kPi;
}

double WrapLongitude(double longitude)
{
  if (longitude >= 180.0)
    return longitude - 360.0;
  if (longitude < -180.0)
    return longitude + 360.0;
  return longitude;
}

bool Supported(Spacing const & spacing, Point const & center)
{
  Spacing const checked(spacing.latitudeDegrees, spacing.longitudeDegrees);
  double const dy = checked.latitudeDegrees;
  double const dx = checked.longitudeDegrees;
  double const latitude = center.latitude();
  double const longitude = center.longitude();
  return dy <= 1.0 && dx <= 1.0 && latitude + dy < 90.0 && latitude - dy > -90.0 &&
         latitude + dy != latitude && latitude - dy != latitude && longitude + dx != longitude &&
         longitude - dx != longitude;
}

DerivativeResult Unknown(SurfaceInfo const & info, Spacing const & spacing, DerivativeStatus status)
{
  double const nan = std::numeric_limits<double>::quiet_NaN();
  return {info, status, nan, nan, nan, nan, spacing};
}

}  // namespace

DerivativeResult EvaluateDerivatives(SurfaceInfo const & info, Spacing const & spacing, Point const & center,
                          std::array<Reading, 9> const & readings)
{
  if (!Supported(spacing, center))
    return Unknown(info, spacing, DerivativeStatus::UnsupportedGeometry);

  double const phi = Radians(center.latitude());
  double const sine = std::sin(phi);
  double const w = std::sqrt(1.0 - kWgs84EccentricitySquared * sine * sine);
  double const dx = kWgs84SemiMajorAxis / w * std::cos(phi) * Radians(spacing.longitudeDegrees);
  double const dy = kWgs84SemiMajorAxis * (1.0 - kWgs84EccentricitySquared) / (w * w * w) *
                    Radians(spacing.latitudeDegrees);
  if (!(dx > 0.0 && dy > 0.0))
    return Unknown(info, spacing, DerivativeStatus::UnsupportedGeometry);

  std::array<double, 9> z{};
  bool hasVoids = false;
  bool hasMissingTiles = false;
  for (std::size_t i = 0; i < readings.size(); ++i)
  {
    Reading const reading(readings[i].status, readings[i].heightMeters);
    switch (reading.status)
    {
    case ReadingStatus::Available:
      z[i] = reading.heightMeters;
      break;
    case ReadingStatus::NoData:
      hasVoids = true;
      break;
    case ReadingStatus::NoTile:
      hasMissingTiles = true;
      break;
    }
  }
  if (hasMissingTiles || hasVoids)
    return Unknown(info, spacing, hasMissingTiles ? DerivativeStatus::NoTile : DerivativeStatus::NoData);

  // Difference first to avoid overflow from summing large common offsets.
  double const east = ((z[2] - z[0]) + 2.0 * (z[5] - z[3]) + (z[8] - z[6])) / (8.0 * dx);
  double const north = ((z[0] - z[6]) + 2.0 * (z[1] - z[7]) + (z[2] - z[8])) / (8.0 * dy);
  if (!std::isfinite(east) || !std::isfinite(north))
    throw std::runtime_error("Terrain gradient overflow");
  double const magnitude = std::hypot(east, north);
  if (!std::isfinite(magnitude) || magnitude > std::numeric_limits<double>::max() / 100.0)
    throw std::runtime_error("Terrain slope overflow");
  double const slope = Degrees(std::atan(magnitude));
  double const aspect = magnitude == 0.0 ? std::numeric_limits<double>::quiet_NaN() :
      std::fmod(Degrees(std::atan2(-east, -north)) + 360.0, 360.0);
  return {info, DerivativeStatus::Available, east, north, slope, aspect, spacing};
}

DirectionalSlope CalculateDirectionalSlope(double maximumPercent,double uphillAzimuth,
                                           double travelAzimuth)
{
  if (!(travelAzimuth >= 0.0 && travelAzimuth <= 360.0))
    throw std::invalid_argument("Invalid travel azimuth");
  if (std::isnan(maximumPercent))
    return {maximumPercent,maximumPercent};
  if (!std::isfinite(maximumPercent) || maximumPercent < 0.0)
    throw std::invalid_argument("Invalid maximum slope");
  if (maximumPercent == 0.0)
    return {0.0,0.0};
  if (!(uphillAzimuth >= 0.0 && uphillAzimuth < 360.0))
    throw std::invalid_argument("Invalid uphill azimuth");
  double const delta=std::remainder(travelAzimuth-uphillAzimuth,360.0);
  // Exact cross-slope direction is level, not a floating-point signed
  // residual. Use a unit cosine and preserve the signed percentage.
  double const percent=std::abs(delta)==90.0 ? 0.0 :
      maximumPercent*std::cos(Radians(delta));
  return {Degrees(std::atan(percent/100.0)),percent};
}

double DerivativeResult::SlopePercent() const
{
  return IsAvailable() ? 100.0 * std::hypot(eastGradient, northGradient) :
                         std::numeric_limits<double>::quiet_NaN();
}

double DerivativeResult::UphillAzimuthDegrees() const
{
  return IsAvailable() && std::isfinite(aspectDegrees) ?
      std::fmod(aspectDegrees + 180.0, 360.0) :
      std::numeric_limits<double>::quiet_NaN();
}

namespace
{
double GradientHillshade(DerivativeStatus status,double eastGradient,double northGradient,
                         double azimuthDegrees,double elevationDegrees)
{
  if (!(azimuthDegrees >= 0.0 && azimuthDegrees <= 360.0) ||
      !(elevationDegrees >= 0.0 && elevationDegrees <= 90.0))
    throw std::invalid_argument("Invalid illumination direction");
  if (status != DerivativeStatus::Available)
    return std::numeric_limits<double>::quiet_NaN();
  double const azimuth = Radians(azimuthDegrees);
  double const elevation = Radians(elevationDegrees);
  double const normal = std::hypot(1.0, std::hypot(eastGradient, northGradient));
  double const light = (std::sin(elevation) - eastGradient * std::cos(elevation) * std::sin(azimuth) -
                        northGradient * std::cos(elevation) * std::cos(azimuth)) / normal;
  return std::clamp(light, 0.0, 1.0);
}
}  // namespace

double DerivativeResult::Hillshade(double azimuthDegrees,double elevationDegrees) const
{
  return GradientHillshade(status,eastGradient,northGradient,azimuthDegrees,elevationDegrees);
}

double TerrainFieldSample::Hillshade(double azimuthDegrees,double elevationDegrees) const
{
  return GradientHillshade(status,eastGradient,northGradient,azimuthDegrees,elevationDegrees);
}

DerivativeResult CalculateDerivatives(IElevationSurface const & surface, Point const & center,
                                      std::stop_token stop)
{
  CheckCancelled(stop);
  auto const info = surface.GetInfo();
  auto const spacing = surface.GetSpacingAt(center);
  if (!Supported(spacing, center))
    return Unknown(info, spacing, DerivativeStatus::UnsupportedGeometry);

  std::array<Reading, 9> readings{};
  double const dy = spacing.latitudeDegrees;
  double const dx = spacing.longitudeDegrees;
  for (int row = 0; row < 3; ++row)
  {
    for (int column = 0; column < 3; ++column)
    {
      CheckCancelled(stop);
      Point const point(center.latitude() + (1 - row) * dy,
                        WrapLongitude(center.longitude() + (column - 1) * dx));
      readings[static_cast<std::size_t>(row * 3 + column)] = surface.GetElevation(point);
    }
  }
  CheckCancelled(stop);
  if (!(info == surface.GetInfo()))
    throw std::runtime_error("Terrain source changed during derivative");
  return EvaluateDerivatives(info, spacing, center, readings);
}
namespace
{
void ValidatePreferredSources(SurfaceInfo const & fine,SurfaceInfo const & coarse)
{
  if(fine.datum!=Datum::Egm2008 || coarse.datum!=Datum::Egm2008 ||
     !(fine.latitudeSpacingDegrees<coarse.latitudeSpacingDegrees))
    throw std::invalid_argument("Preferred DEM requires ordered EGM2008 sources");
}
void CheckPreferredSources(IElevationSurface const & fine,IElevationSurface const & coarse,
    SurfaceInfo const & fineInfo,SurfaceInfo const & coarseInfo,std::stop_token stop)
{
  CheckCancelled(stop);
  if(!(fine.GetInfo()==fineInfo) || !(coarse.GetInfo()==coarseInfo))
    throw std::runtime_error("Preferred DEM source changed");
}
}  // namespace

PreferredHeight ReadPreferredHeight(IElevationSurface const & fine,IElevationSurface const & coarse,
    Point const & point,std::stop_token stop)
{
  CheckCancelled(stop);
  auto const fineInfo=fine.GetInfo(),coarseInfo=coarse.GetInfo();
  ValidatePreferredSources(fineInfo,coarseInfo);
  auto const first=fine.GetElevation(point);
  CheckPreferredSources(fine,coarse,fineInfo,coarseInfo,stop);
  if(first.IsAvailable()) return {fineInfo,first,false,{}};
  auto const second=coarse.GetElevation(point);
  CheckPreferredSources(fine,coarse,fineInfo,coarseInfo,stop);
  return {coarseInfo,second,true,first.status};
}

PreferredDerivative CalculatePreferredDerivatives(IElevationSurface const & fine,
    IElevationSurface const & coarse,Point const & point,std::stop_token stop)
{
  CheckCancelled(stop);
  auto const fineInfo=fine.GetInfo(),coarseInfo=coarse.GetInfo();
  ValidatePreferredSources(fineInfo,coarseInfo);
  auto const first=CalculateDerivatives(fine,point,stop);
  CheckPreferredSources(fine,coarse,fineInfo,coarseInfo,stop);
  if(first.status!=DerivativeStatus::NoData && first.status!=DerivativeStatus::NoTile)
    return {first,false,{}};
  auto const second=CalculateDerivatives(coarse,point,stop);
  CheckPreferredSources(fine,coarse,fineInfo,coarseInfo,stop);
  return {second,true,first.status};
}
HeightField CalculateHeightField(IElevationSurface const & primary,
    std::span<Point const> points,IElevationSurface const * fallback,std::stop_token stop)
{
  if(points.size()>HeightField::kMaxPoints)
    throw std::invalid_argument("Height field point budget exceeded");
  CheckCancelled(stop);
  auto const a=primary.GetInfo();
  std::optional<SurfaceInfo> b;
  if(fallback) b=fallback->GetInfo();
  if(a.datum!=Datum::Egm2008)
    throw std::invalid_argument("Height field requires EGM2008");
  if(b) ValidatePreferredSources(a,*b);
  HeightField out{a,b,{}};
  out.samples.reserve(points.size());
  for(auto const & point:points)
  {
    CheckCancelled(stop);
    auto const selected=fallback?ReadPreferredHeight(primary,*fallback,point,stop):
        PreferredHeight{a,primary.GetElevation(point),false,{}};
    Reading const reading(selected.reading.status,selected.reading.heightMeters);
    auto const source=!reading.IsAvailable()?TerrainSampleSource::Unavailable:
        selected.coarse?TerrainSampleSource::Fallback:TerrainSampleSource::Primary;
    out.samples.push_back({point,reading,source,selected.fineMissing});
  }
  CheckCancelled(stop);
  if(!(a==primary.GetInfo()) || (fallback && !(*b==fallback->GetInfo())))
    throw std::runtime_error("Terrain height source changed");
  CheckCancelled(stop);
  return out;
}

TerrainField::TerrainField(SurfaceInfo primary,std::optional<SurfaceInfo> fallback,
    std::vector<Point> points,std::vector<TerrainFieldSample> samples)
  : m_primary(std::move(primary)),m_fallback(std::move(fallback)),
    m_points(std::move(points)),m_samples(std::move(samples))
{}

TerrainField TerrainField::Calculate(IElevationSurface const & primary,
    std::span<Point const> points,IElevationSurface const * fallback,std::stop_token stop)
{
  if(points.size()>kMaxPoints)
    throw std::invalid_argument("Terrain field point budget exceeded");
  CheckCancelled(stop);
  auto const primaryInfo=primary.GetInfo();
  std::optional<SurfaceInfo> fallbackInfo;
  if(fallback)
  {
    fallbackInfo=fallback->GetInfo();
    ValidatePreferredSources(primaryInfo,*fallbackInfo);
  }
  // Own coordinates as well as samples: later shading may outlive the
  // caller's positions and the DEM lease.
  std::vector<Point> owned(points.begin(),points.end());
  std::vector<TerrainFieldSample> samples;
  samples.reserve(owned.size());
  for(auto const & point:owned)
  {
    CheckCancelled(stop);
    auto chosen=fallback?CalculatePreferredDerivatives(primary,*fallback,point,stop):
        PreferredDerivative{CalculateDerivatives(primary,point,stop),false,{}};
    auto const & d=chosen.result;
    auto const source=!d.IsAvailable()?TerrainSampleSource::Unavailable:
        chosen.coarse?TerrainSampleSource::Fallback:TerrainSampleSource::Primary;
    samples.push_back({d.status,source,d.eastGradient,d.northGradient,d.slopeDegrees,d.aspectDegrees});
  }
  CheckCancelled(stop);
  if(!(primaryInfo==primary.GetInfo()) ||
     (fallback && !(*fallbackInfo==fallback->GetInfo())))
    throw std::runtime_error("Terrain field source changed");
  CheckCancelled(stop);
  return TerrainField(primaryInfo,std::move(fallbackInfo),std::move(owned),std::move(samples));
}
}  // namespace terrain
