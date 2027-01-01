// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_visibility.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numbers>
#include <stdexcept>
#include <utility>

namespace terrain
{
namespace
{
std::size_t constexpr kMaxBearings = 720;
std::size_t constexpr kMaxRings = 512;
std::size_t constexpr kMaxViewshedReads = 1 + 2 * kMaxBearings * kMaxRings;
std::uint8_t constexpr kObstructionBit = 4;
double constexpr kPi = 3.141592653589793238462643383279502884;

bool IsValidStatus(VisibilityStatus status)
{
  return status == VisibilityStatus::Visible || status == VisibilityStatus::Blocked ||
         status == VisibilityStatus::Unknown;
}

double Degrees(double radians) { return radians * 180.0 / kPi; }

std::size_t CellIndex(ViewshedSettings const & settings, std::size_t bearing, std::size_t ring)
{
  settings.Validate();
  if (bearing >= settings.bearings || ring >= settings.rings)
    throw std::out_of_range("Viewshed cell");
  return bearing * settings.rings + ring;
}
}  // namespace

VisibilitySettings::VisibilitySettings(double maxStep, std::size_t limit, double factor)
  : maxStepMeters(maxStep), sampleLimit(limit), radiusFactor(factor)
{
  Validate();
}

void VisibilitySettings::Validate() const
{
  if (!(maxStepMeters > 0.0) || !std::isfinite(maxStepMeters) || sampleLimit < 3 ||
      sampleLimit > kMaxVisibilitySamples || !(radiusFactor >= 1.0 && radiusFactor <= 2.0))
    throw std::invalid_argument("Invalid visibility settings");
}

std::size_t VisibilityIntervals(double distance,VisibilitySettings const & settings)
{
  settings.Validate();
  if (!(distance >= 0.001 && distance <= kMaxVisibilityDistanceMeters))
    throw std::invalid_argument("Unsupported visibility distance");
  double const required=std::max(2.0,std::ceil(distance/settings.maxStepMeters));
  if(!std::isfinite(required) || required>static_cast<double>(settings.sampleLimit-1))
    throw std::invalid_argument("Visibility sample limit exceeded");
  return static_cast<std::size_t>(required);
}

double VisibilityResult::MinimumInteriorClearanceMeters() const
{
  if (lowestClearanceIndex < 0)
    return std::numeric_limits<double>::quiet_NaN();
  if (static_cast<std::size_t>(lowestClearanceIndex) >= samples.size())
    throw std::runtime_error("Invalid visibility result");
  return samples[static_cast<std::size_t>(lowestClearanceIndex)].clearanceMeters;
}

bool VisibilityResult::KnownObstruction() const
{
  return lowestClearanceIndex >= 0 && MinimumInteriorClearanceMeters() <= 0.0;
}

SightlineExplanation ExplainSightline(VisibilityResult const & result,std::stop_token stop)
{
  CheckCancelled(stop);
  auto const & samples=result.samples;
  if(samples.size()<3 || samples.size()>kMaxVisibilitySamples ||
     !std::isfinite(result.distanceMeters) || !(result.distanceMeters>0) ||
     samples.front().distanceMeters!=0 ||
     samples.back().distanceMeters!=result.distanceMeters)
    throw std::invalid_argument("Invalid sightline explanation input");
  bool const rayKnown=samples.front().ground.IsAvailable() &&
      samples.back().ground.IsAvailable();
  enum class State { Clear,Blocked,Unknown };
  auto classify=[&](std::size_t i)
  {
    auto const & s=samples[i];
    if(!rayKnown || !s.ground.IsAvailable() ||
       !std::isfinite(s.rayHeightMeters) || !std::isfinite(s.clearanceMeters))
      return State::Unknown;
    // Contact at the observer/target itself is not an interior obstacle.
    return i>0 && i+1<samples.size() && s.clearanceMeters<=0 ?
        State::Blocked:State::Clear;
  };
  for(std::size_t i=0;i<samples.size();++i)
  {
    CheckCancelled(stop);
    if(!std::isfinite(samples[i].distanceMeters) ||
       (i && samples[i].distanceMeters<=samples[i-1].distanceMeters))
      throw std::invalid_argument("Unordered sightline samples");
  }
  SightlineExplanation out{SightlineConclusion::Visible,{},{},{},{}};
  for(std::size_t i=0;i<samples.size();)
  {
    CheckCancelled(stop);
    auto const state=classify(i);
    std::size_t last=i,minimum=i;
    while(last+1<samples.size() && classify(last+1)==state)
    {
      CheckCancelled(stop);
      ++last;
      if(state==State::Blocked && samples[last].clearanceMeters<samples[minimum].clearanceMeters)
        minimum=last;
    }
    SightlineRun const run{i,last,samples[i].point,samples[last].point,
        samples[i].distanceMeters,samples[last].distanceMeters};
    if(state==State::Unknown) out.unknownRuns.push_back(run);
    if(state==State::Blocked)
    {
      out.obstructions.push_back({run,minimum,samples[minimum].clearanceMeters});
      if(!out.firstObstructionIndex) out.firstObstructionIndex=i;
      if(!out.criticalObstructionIndex ||
         samples[minimum].clearanceMeters<samples[*out.criticalObstructionIndex].clearanceMeters)
        out.criticalObstructionIndex=minimum;
    }
    i=last+1;
  }
  if(!out.obstructions.empty())
    out.conclusion=out.unknownRuns.empty()?SightlineConclusion::Blocked:
        SightlineConclusion::BlockedWithGaps;
  else if(!out.unknownRuns.empty()) out.conclusion=SightlineConclusion::Unknown;
  CheckCancelled(stop);
  return out;
}

void RequireObserverOffset(double offset)
{
  if (!(offset >= 0.0 && offset <= kMaxObserverOffsetMeters))
    throw std::invalid_argument("Invalid above-ground height");
}

Reading ReadTerrain(IElevationSurface const & surface, Point const & point, std::stop_token stop)
{
  CheckCancelled(stop);
  auto const reading = surface.GetElevation(point);
  CheckCancelled(stop);
  if (reading.IsAvailable() && std::abs(reading.heightMeters) > 100000.0)
    throw std::runtime_error("Invalid terrain height for visibility");
  return reading;
}

double RayHeight(double distance, double fraction, double h0, double h1, double radius)
{
  if (!(distance > 0.0) || !std::isfinite(distance) || !(fraction >= 0.0 && fraction <= 1.0) ||
      !std::isfinite(h0) || !std::isfinite(h1) || !(radius > 0.0) || !std::isfinite(radius))
    throw std::invalid_argument("Invalid sight-line geometry");
  if (fraction == 0.0)
    return h0;
  if (fraction == 1.0)
    return h1;
  double const theta = distance / radius;
  double const u = std::sin(theta * (1.0 - fraction)) / std::sin(theta);
  double const v = std::sin(theta * fraction) / std::sin(theta);
  double const r0 = radius + h0;
  double const r1 = radius + h1;
  double const deficit = -2.0 * std::sin(theta * (1.0 - fraction) / 2.0) *
      std::sin(theta * fraction / 2.0) / std::cos(theta / 2.0);
  return (u * r1 * h0 + v * r0 * h1 + r0 * r1 * deficit) / (u * r1 + v * r0);
}

double ApparentSlope(double distance, double observerHeight, double height, double radius)
{
  if (!(distance > 0.0) || !std::isfinite(distance) || !std::isfinite(observerHeight) ||
      !std::isfinite(height) || !(radius > 0.0) || !std::isfinite(radius))
    throw std::invalid_argument("Invalid apparent-slope geometry");
  double const theta = distance / radius;
  double const half = std::sin(theta / 2.0);
  return ((height - observerHeight) - 2.0 * (radius + height) * half * half) /
      ((radius + height) * std::sin(theta));
}

VisibilityResult CalculateVisibility(IElevationSurface const & surface, Point const & observer,
    Point const & target, double observerOffset, double targetOffset,
    VisibilitySettings const & settings, std::stop_token stop)
{
  settings.Validate();
  RequireObserverOffset(observerOffset);
  RequireObserverOffset(targetOffset);
  Arc const arc(observer, target);
  double const distance = arc.DistanceMeters();
  auto const intervals=VisibilityIntervals(distance,settings);

  CheckCancelled(stop);
  auto const info = surface.GetInfo();
  auto const start = ReadTerrain(surface, observer, stop);
  auto const end = ReadTerrain(surface, target, stop);
  bool const rayKnown = start.IsAvailable() && end.IsAvailable();
  double const h0 = rayKnown ? start.heightMeters + observerOffset :
      std::numeric_limits<double>::quiet_NaN();
  double const h1 = rayKnown ? end.heightMeters + targetOffset :
      std::numeric_limits<double>::quiet_NaN();
  double const radius = kEarthRadiusMeters * settings.radiusFactor;
  std::vector<VisibilitySample> samples;
  samples.reserve(intervals + 1);
  std::size_t missing = 0;
  std::size_t voids = 0;
  int lowest = -1;
  double minimum = std::numeric_limits<double>::infinity();

  for (std::size_t i = 0; i <= intervals; ++i)
  {
    CheckCancelled(stop);
    double const fraction = static_cast<double>(i) / static_cast<double>(intervals);
    Point const point = arc.At(fraction);
    Reading ground = i == 0 ? start : i == intervals ? end : ReadTerrain(surface, point, stop);
    if (ground.status == ReadingStatus::NoTile)
      ++missing;
    if (ground.status == ReadingStatus::NoData)
      ++voids;
    double const ray = rayKnown ? RayHeight(distance, fraction, h0, h1, radius) :
        std::numeric_limits<double>::quiet_NaN();
    double const clearance = rayKnown && ground.IsAvailable() ?
        (i == 0 ? observerOffset : i == intervals ? targetOffset : ray - ground.heightMeters) :
        std::numeric_limits<double>::quiet_NaN();
    if (i > 0 && i < intervals && clearance < minimum)
    {
      minimum = clearance;
      lowest = static_cast<int>(i);
    }
    samples.push_back({point, distance * fraction, ground, ray, clearance});
  }
  CheckCancelled(stop);
  if (!(info == surface.GetInfo()))
    throw std::runtime_error("Terrain source changed during visibility");
  VisibilityStatus status = missing + voids > 0 ? VisibilityStatus::Unknown :
      minimum <= 0.0 ? VisibilityStatus::Blocked : VisibilityStatus::Visible;
  return {info, settings, observerOffset, targetOffset, distance, status, std::move(samples),
          missing, voids, lowest};
}

ViewshedSettings::ViewshedSettings(double radius, std::size_t bearingCount, std::size_t ringCount,
                                   double factor)
  : radiusMeters(radius), bearings(bearingCount), rings(ringCount), radiusFactor(factor)
{
  Validate();
}

void ViewshedSettings::Validate() const
{
  if (!(radiusMeters >= 0.002 && radiusMeters <= kMaxVisibilityDistanceMeters) ||
      bearings < 4 || bearings > kMaxBearings || rings < 1 || rings > kMaxRings ||
      !(radiusMeters / static_cast<double>(rings) >= 0.002) ||
      !(radiusFactor >= 1.0 && radiusFactor <= 2.0))
    throw std::invalid_argument("Invalid viewshed settings");
  if (MaximumReads() > kMaxViewshedReads)
    throw std::invalid_argument("Viewshed read budget exceeded");
}

double ViewshedSettings::RadialSpacingMeters() const
{
  return radiusMeters / static_cast<double>(rings);
}

double ViewshedSettings::AngularSpacingDegrees() const
{
  return 360.0 / static_cast<double>(bearings);
}

std::size_t ViewshedSettings::MaximumReads() const
{
  return 1 + 2 * bearings * rings;
}

double ViewshedResult::BearingDegrees(std::size_t bearing) const
{
  settings.Validate();
  if (bearing >= settings.bearings)
    throw std::out_of_range("Viewshed bearing");
  return static_cast<double>(bearing) * settings.AngularSpacingDegrees();
}

double ViewshedResult::DistanceMeters(std::size_t ring) const
{
  settings.Validate();
  if (ring >= settings.rings)
    throw std::out_of_range("Viewshed ring");
  return static_cast<double>(ring + 1) * settings.RadialSpacingMeters();
}

Point ViewshedResult::PointAt(std::size_t bearing, std::size_t ring) const
{
  return Destination(observer, BearingDegrees(bearing), DistanceMeters(ring));
}

VisibilityStatus ViewshedResult::StatusAt(std::size_t bearing, std::size_t ring) const
{
  auto const cell = cells.at(CellIndex(settings, bearing, ring));
  auto const status = static_cast<VisibilityStatus>(cell & 3);
  if (!IsValidStatus(status))
    throw std::runtime_error("Corrupt viewshed cell status");
  return status;
}

bool ViewshedResult::KnownObstructionAt(std::size_t bearing, std::size_t ring) const
{
  return (cells.at(CellIndex(settings, bearing, ring)) & kObstructionBit) != 0;
}

std::size_t ViewshedResult::Count(VisibilityStatus status) const
{
  settings.Validate();
  if (!IsValidStatus(status))
    throw std::invalid_argument("Invalid visibility status");
  return static_cast<std::size_t>(std::count_if(cells.begin(), cells.end(), [status](std::uint8_t cell) {
    return (cell & 3) == static_cast<std::uint8_t>(status);
  }));
}

ViewshedResult CalculateViewshed(IElevationSurface const & surface, Point const & observer,
    double observerOffset, double targetOffset, ViewshedSettings const & settings, std::stop_token stop)
{
  settings.Validate();
  if (std::abs(observer.latitude()) == 90.0)
    throw std::invalid_argument("Viewshed observer at pole is unsupported");
  RequireObserverOffset(observerOffset);
  RequireObserverOffset(targetOffset);
  CheckCancelled(stop);
  auto const info = surface.GetInfo();
  auto const observerGround = ReadTerrain(surface, observer, stop);
  std::vector<std::uint8_t> cells(settings.bearings * settings.rings, 0);
  std::size_t reads = 1;
  if (!observerGround.IsAvailable())
  {
    std::fill(cells.begin(), cells.end(), static_cast<std::uint8_t>(VisibilityStatus::Unknown));
  }
  else
  {
    double const h0 = observerGround.heightMeters + observerOffset;
    double const radius = kEarthRadiusMeters * settings.radiusFactor;
    double const step = settings.RadialSpacingMeters();
    for (std::size_t bearing = 0; bearing < settings.bearings; ++bearing)
    {
      double const azimuth = static_cast<double>(bearing) * settings.AngularSpacingDegrees();
      double horizon = -std::numeric_limits<double>::infinity();
      bool gap = false;
      for (std::size_t ring = 0; ring < settings.rings; ++ring)
      {
        double const middle = (static_cast<double>(ring) + 0.5) * step;
        double const end = static_cast<double>(ring + 1) * step;
        auto const mid = ReadTerrain(surface, Destination(observer, azimuth, middle), stop);
        ++reads;
        if (mid.IsAvailable())
          horizon = std::max(horizon, ApparentSlope(middle, h0, mid.heightMeters, radius));
        else
          gap = true;

        auto const ground = ReadTerrain(surface, Destination(observer, azimuth, end), stop);
        ++reads;
        bool const blocked = ground.IsAvailable() &&
            ApparentSlope(end, h0, ground.heightMeters + targetOffset, radius) <= horizon;
        VisibilityStatus const status = gap || !ground.IsAvailable() ? VisibilityStatus::Unknown :
            blocked ? VisibilityStatus::Blocked : VisibilityStatus::Visible;
        cells[bearing * settings.rings + ring] = static_cast<std::uint8_t>(
            static_cast<std::uint8_t>(status) | (blocked ? kObstructionBit : 0));

        if (ground.IsAvailable())
          horizon = std::max(horizon, ApparentSlope(end, h0, ground.heightMeters, radius));
        else
          gap = true;
      }
    }
  }
  CheckCancelled(stop);
  if (!(info == surface.GetInfo()))
    throw std::runtime_error("Terrain source changed during viewshed");
  return {info, observer, observerGround, settings, observerOffset, targetOffset, std::move(cells), reads};
}

ViewshedField::ViewshedField(ViewshedResult result)
  : ViewshedField(result.observer,result.settings,result.observerGround.IsAvailable(),
                     std::move(result.cells))
{
  RequireObserverOffset(result.observerOffsetMeters);
  RequireObserverOffset(result.targetOffsetMeters);
  if(result.elevationReads!=(m_observerAvailable?m_settings.MaximumReads():1))
    throw std::invalid_argument("Invalid viewshed read count");
}

ViewshedField::ViewshedField(Point observer,ViewshedSettings settings,bool observerAvailable,
                                     std::vector<std::uint8_t> cells)
  : m_observer(observer),m_settings(settings),m_observerAvailable(observerAvailable),
    m_cells(std::move(cells))
{
  m_settings.Validate();
  if(std::abs(m_observer.latitude())==90.0 || m_cells.size()!=m_settings.bearings*m_settings.rings)
    throw std::invalid_argument("Invalid viewshed field snapshot");
  for(auto const cell:m_cells)
  {
    if(cell!=0 && cell!=5 && cell!=2 && cell!=6)
      throw std::invalid_argument("Invalid viewshed field cell");
    if(!m_observerAvailable && cell!=2)
      throw std::invalid_argument("Viewshed has no observer height");
  }
}

ViewshedFieldState ViewshedField::Classify(Point const & point) const
{
  auto const & s=m_settings;
  double const distance=Distance(m_observer,point);
  // A sub-micrometre tolerance includes the nominal outer sample even
  // after spherical destination/inverse roundoff at the date line.
  if(distance>s.radiusMeters+1e-6) return ViewshedFieldState::Outside;
  double const step=s.RadialSpacingMeters();
  if(distance<step*0.5 || !m_observerAvailable)
    return ViewshedFieldState::Unknown;
  constexpr double rad=std::numbers::pi_v<double>/180.0;
  double const lat0=m_observer.latitude()*rad,lat1=point.latitude()*rad;
  double const dlon=std::remainder((point.longitude()-m_observer.longitude())*rad,
                                   2*std::numbers::pi_v<double>);
  double const half=std::sin(dlon*0.5);
  double const east=std::sin(dlon)*std::cos(lat1);
  // Stable north component of the initial great-circle tangent.
  double const north=std::sin(lat1-lat0)+2*std::sin(lat0)*std::cos(lat1)*half*half;
  double const angle=std::atan2(east,north)/rad;
  double const bearing=angle<0?angle+360.0:angle;
  auto const b=static_cast<std::size_t>(std::floor(bearing/s.AngularSpacingDegrees()+0.5))%s.bearings;
  auto const r=std::clamp(static_cast<std::size_t>(std::floor(distance/step+0.5)),
                          std::size_t{1},s.rings)-1;
  switch(static_cast<VisibilityStatus>(m_cells[b*s.rings+r]&3))
  {
  case VisibilityStatus::Visible: return ViewshedFieldState::Visible;
  case VisibilityStatus::Blocked: return ViewshedFieldState::Blocked;
  case VisibilityStatus::Unknown: return ViewshedFieldState::Unknown;
  }
  throw std::runtime_error("Invalid viewshed field status");
}

std::vector<ViewshedFieldState> ViewshedField::ClassifyBatch(std::span<Point const> points,
    std::stop_token stop) const
{
  if(points.size()>kMaxBatchPoints)
    throw std::invalid_argument("Viewshed field batch limit exceeded");
  CheckCancelled(stop);
  std::vector<ViewshedFieldState> states;
  states.reserve(points.size());
  for(auto const & point:points)
  {
    CheckCancelled(stop);
    states.push_back(Classify(point));
  }
  CheckCancelled(stop);
  return states;
}

HorizonResult CalculateHorizon(IElevationSurface const & surface, Point const & observer,
    double observerOffset, ViewshedSettings const & settings, std::stop_token stop)
{
  settings.Validate();
  if (std::abs(observer.latitude()) == 90.0)
    throw std::invalid_argument("Horizon observer at pole is unsupported");
  RequireObserverOffset(observerOffset);
  CheckCancelled(stop);
  auto const info = surface.GetInfo();
  auto const ground = ReadTerrain(surface, observer, stop);
  std::size_t reads = 1;
  std::size_t constexpr multiplier = 2;
  std::size_t const samplesPerBearing = settings.rings * multiplier;
  double const step = settings.RadialSpacingMeters() / 2.0;
  double const radius = kEarthRadiusMeters * settings.radiusFactor;
  std::vector<HorizonDirection> directions;
  directions.reserve(settings.bearings);
  for (std::size_t i = 0; i < settings.bearings; ++i)
  {
    CheckCancelled(stop);
    double const bearing = static_cast<double>(i) * settings.AngularSpacingDegrees();
    double highest = -std::numeric_limits<double>::infinity();
    double obstructionDistance = std::numeric_limits<double>::quiet_NaN();
    std::size_t available = 0;
    std::size_t missing = 0;
    std::size_t voids = 0;
    if (ground.IsAvailable())
    {
      double const h0 = ground.heightMeters + observerOffset;
      for (std::size_t j = 1; j <= samplesPerBearing; ++j)
      {
        double const distance = static_cast<double>(j) * step;
        auto const sample = ReadTerrain(surface, Destination(observer, bearing, distance), stop);
        ++reads;
        if (sample.status == ReadingStatus::NoTile)
          ++missing;
        else if (sample.status == ReadingStatus::NoData)
          ++voids;
        else
        {
          ++available;
          double const slope = ApparentSlope(distance, h0, sample.heightMeters, radius);
          if (slope > highest)
          {
            highest = slope;
            obstructionDistance = distance;
          }
        }
      }
    }
    HorizonCoverage const coverage = available == 0 ? HorizonCoverage::Unknown :
        available == samplesPerBearing ? HorizonCoverage::Complete : HorizonCoverage::Partial;
    double const angle = available == 0 ? std::numeric_limits<double>::quiet_NaN() : Degrees(std::atan(highest));
    directions.push_back({bearing, coverage, angle, obstructionDistance, available, missing, voids});
  }
  CheckCancelled(stop);
  if (!(info == surface.GetInfo()))
    throw std::runtime_error("Terrain source changed during horizon");
  return {info, observer, ground, observerOffset, settings, std::move(directions), reads};
}

double HorizonResult::AngleAt(double bearingDegrees) const
{
  settings.Validate();
  if (!(bearingDegrees >= 0.0 && bearingDegrees <= 360.0))
    throw std::invalid_argument("Invalid horizon bearing");
  std::size_t const count = directions.size();
  if (count == 0 || count != settings.bearings)
    throw std::runtime_error("Invalid horizon result");
  double const index = (bearingDegrees == 360.0 ? 0.0 : bearingDegrees) *
      static_cast<double>(count) / 360.0;
  double const nearest = std::rint(index);
  if (std::abs(index - nearest) <= 1e-10)
  {
    auto const & direction = directions[static_cast<std::size_t>(nearest) % count];
    return direction.coverage == HorizonCoverage::Complete ? direction.highestKnownDegrees :
        std::numeric_limits<double>::quiet_NaN();
  }
  std::size_t const left = static_cast<std::size_t>(std::floor(index));
  auto const & a = directions[left];
  auto const & b = directions[(left + 1) % count];
  if (a.coverage != HorizonCoverage::Complete || b.coverage != HorizonCoverage::Complete)
    return std::numeric_limits<double>::quiet_NaN();
  return a.highestKnownDegrees + (index - static_cast<double>(left)) *
      (b.highestKnownDegrees - a.highestKnownDegrees);
}

std::size_t ShadowRaySettings::Intervals() const
{
  if (!(radiusMeters >= 0.002 && radiusMeters <= kMaxVisibilityDistanceMeters) ||
      !(maxStepMeters >= 0.002) || !std::isfinite(maxStepMeters) ||
      sampleLimit < 2 || sampleLimit > kMaxVisibilitySamples)
    throw std::invalid_argument("Invalid shadow ray settings");
  auto const required = std::ceil(radiusMeters / maxStepMeters);
  if (required > static_cast<double>(sampleLimit - 1))
    throw std::invalid_argument("Shadow ray sample limit exceeded");
  return static_cast<std::size_t>(required);
}

ShadowRayResult CalculateShadowRay(IElevationSurface const & surface, Point const & observer,
    double observerOffset, double azimuth, double altitude,
    ShadowRaySettings const & settings, std::stop_token stop)
{
  auto const intervals = settings.Intervals();
  RequireObserverOffset(observerOffset);
  if (!(altitude >= -90.0 && altitude <= 90.0) ||
      (!(azimuth >= 0.0 && azimuth <= 360.0) &&
       !(std::isnan(azimuth) && (altitude <= 0.0 || altitude == 90.0))))
    throw std::invalid_argument("Invalid beam direction");
  if (altitude > 0.0 && altitude < 90.0 && std::abs(observer.latitude()) == 90.0)
    throw std::invalid_argument("Shadow bearing at pole is unsupported");
  CheckCancelled(stop);
  ShadowRayResult out{surface.GetInfo(), BeamState::Unknown, {},
      std::numeric_limits<double>::quiet_NaN(), 0, 0, 0, 0};
  if (altitude <= 0.0)
    out.state = BeamState::Night;
  else
  {
    out.ground = ReadTerrain(surface, observer, stop);
    ++out.elevationReads;
    if (out.ground.IsAvailable())
    {
      if (altitude == 90.0)
        out.state = BeamState::Lit;
      else
      {
        double const height = out.ground.heightMeters + observerOffset;
        double const threshold = std::tan(altitude * kPi / 180.0);
        for (std::size_t i = 1; i <= intervals; ++i)
        {
          double const distance = settings.radiusMeters *
              (static_cast<double>(i) / static_cast<double>(intervals));
          auto const ground = ReadTerrain(surface, Destination(observer, azimuth, distance), stop);
          ++out.elevationReads;
          if (ground.status == ReadingStatus::NoTile)
            ++out.missingTileSamples;
          else if (ground.status == ReadingStatus::NoData)
            ++out.voidSamples;
          else
          {
            ++out.availableSamples;
            if (std::isnan(out.firstObstructionMeters) &&
                ApparentSlope(distance, height, ground.heightMeters, kEarthRadiusMeters) >= threshold)
              out.firstObstructionMeters = distance;
          }
        }
        out.state = std::isfinite(out.firstObstructionMeters) ? BeamState::Shadow :
            out.missingTileSamples + out.voidSamples > 0 ? BeamState::Unknown : BeamState::Lit;
      }
    }
  }
  CheckCancelled(stop);
  if (!(out.source == surface.GetInfo()))
    throw std::runtime_error("Terrain source changed during shadow ray");
  CheckCancelled(stop);
  return out;
}
}  // namespace terrain
