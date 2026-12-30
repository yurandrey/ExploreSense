// SPDX-License-Identifier: GPL-3.0-or-later
#include "instruments/instrument_math.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numbers>
#include <stdexcept>
#include <utility>
#include <vector>

namespace instruments
{
namespace
{
constexpr double kScale = 44330.769, kExponent = 0.190263;
constexpr double kNaN = std::numeric_limits<double>::quiet_NaN();
constexpr std::int64_t kSecond = 1000000000LL;
bool Fresh(std::int64_t time, std::int64_t now, std::int64_t limit)
{
  return time > 0 && now >= time && now - time <= limit;
}
double Median(std::vector<double> values)
{
  std::sort(values.begin(), values.end());
  auto const i = values.size() / 2;
  return values.size() % 2 == 0 ? (values[i-1] + values[i]) / 2 : values[i];
}
}  // namespace

double NormalizeHeading(double degrees)
{
  if (!std::isfinite(degrees)) return kNaN;
  double const v = std::fmod(degrees, 360.0);
  double const result = v < 0 ? v + 360.0 : v;
  return result >= 360.0 || result == 0.0 ? 0.0 : result;
}
double TrueHeading(double magnetic, double declination)
{
  return NormalizeHeading(NormalizeHeading(magnetic) + NormalizeHeading(declination));
}
bool ValidReferencePressure(double pressure) { return pressure >= 80000 && pressure <= 115000; }
double ReferencePressure(double pressure, double altitude)
{
  if (!(pressure > 0) || !std::isfinite(pressure) || !(altitude >= -500 && altitude <= 11000))
    return kNaN;
  double const result = pressure / std::pow(1.0 - altitude / kScale, 1.0 / kExponent);
  return ValidReferencePressure(result) ? result : kNaN;
}
double PressureAltitude(double pressure, double reference)
{
  if (!(pressure > 0 && reference > 0) || !std::isfinite(pressure) || !std::isfinite(reference))
    return kNaN;
  double const result = kScale * (1.0 - std::pow(pressure / reference, kExponent));
  return std::isfinite(result) ? result : kNaN;
}

std::int64_t FreshnessNs(Quantity q)
{
  switch (q)
  {
  case Quantity::TemperatureC:
  case Quantity::HumidityPercent:
  case Quantity::LightLx: return 60*kSecond;
  case Quantity::MagneticHeadingDeg:
  case Quantity::TrueHeadingDeg: return 5*kSecond;
  case Quantity::VerticalSpeedMps: return 3*kSecond;
  case Quantity::PressurePa:
  case Quantity::PressureAltitudeM:
  case Quantity::CalibratedAltitudeM:
  case Quantity::AutoAltitudeM: return 30*kSecond;
  }
  throw std::invalid_argument("Unknown measurement quantity");
}
Measurement::Measurement(std::string source, Quantity q, double value, double uncertainty,
    std::int64_t time, bool derived)
  : m_source(std::move(source)), m_quantity(q), m_value(value), m_uncertainty(uncertainty),
    m_time(time), m_derived(derived)
{
  (void)FreshnessNs(q);
  if (m_source.empty() || !std::isfinite(value) || std::isinf(uncertainty) ||
      uncertainty < 0 || time <= 0 ||
      (q == Quantity::PressurePa && value <= 0) ||
      (q == Quantity::TemperatureC && value < -273.15) ||
      (q == Quantity::HumidityPercent && (value < 0 || value > 100)) ||
      (q == Quantity::LightLx && value < 0) ||
      ((q == Quantity::MagneticHeadingDeg || q == Quantity::TrueHeadingDeg) &&
       (value < 0 || value >= 360)))
    throw std::invalid_argument("Invalid measurement");
}
std::int64_t Measurement::AgeNs(std::int64_t now) const { return now >= m_time ? now-m_time : -1; }
bool Measurement::IsFresh(std::int64_t now) const { return Fresh(m_time,now,FreshnessNs(m_quantity)); }

void AltitudeReferenceFilter::Clear()
{
  m_samples.clear(); m_lastFix = m_lastNow = -1;
}
void AltitudeReferenceFilter::Trim(std::int64_t now)
{
  while (!m_samples.empty() && now - m_samples.front().time > 120*kSecond)
    m_samples.pop_front();
}
bool AltitudeReferenceFilter::Offer(double pressure, std::int64_t pressureTime,
    ReferenceFix const & fix, std::int64_t now)
{
  if (fix.kind != HeightKind::IndependentEgm2008 || !(fix.verticalAccuracyM > 0 &&
      fix.verticalAccuracyM <= 30) || now < m_lastNow || fix.timeNs <= m_lastFix ||
      !Fresh(fix.timeNs,now,20*kSecond) || !Fresh(pressureTime,now,20*kSecond) ||
      std::abs(pressureTime-fix.timeNs) > 5*kSecond)
    return false;
  double const reference = ReferencePressure(pressure,fix.meters);
  if (!ValidReferencePressure(reference)) return false;
  Trim(now);
  m_samples.push_back({fix.timeNs,reference,fix.verticalAccuracyM});
  m_lastFix = fix.timeNs; m_lastNow = now;
  if (m_samples.size() > 32) m_samples.pop_front();
  return true;
}
std::optional<ReferenceEstimate> AltitudeReferenceFilter::Estimate(std::int64_t now)
{
  if (now < m_lastNow) return std::nullopt;
  Trim(now);
  m_lastNow = now;
  if (m_samples.size() < 3 || m_samples.back().time-m_samples.front().time < 10*kSecond ||
      !Fresh(m_samples.back().time,now,30*kSecond))
    return std::nullopt;
  std::vector<double> values, accuracies, deviations;
  for (auto const & sample : m_samples)
  {
    values.push_back(sample.reference);
    accuracies.push_back(sample.accuracy);
  }
  double const center = Median(values);
  for (double value : values) deviations.push_back(std::abs(value-center));
  double const spread = Median(deviations), accuracy = Median(accuracies);
  if (spread > 180) return std::nullopt;
  return ReferenceEstimate{center,spread,accuracy,m_samples.back().time,m_samples.size(),
      accuracy > 15 || m_samples.size() < 5 || spread > 80};
}

void AutomaticAltitudeReference::Clear()
{
  m_filter.Clear(); m_target.reset(); m_reference = 0; m_lastUpdate = -1; m_consistent = false;
}
bool AutomaticAltitudeReference::Offer(double pressure, std::int64_t pressureTime,
    ReferenceFix const & fix, std::int64_t now)
{
  if (now < m_lastUpdate) return false;
  if (m_target && !Fresh(m_target->newestFixNs,now,600*kSecond)) Clear();
  if (!m_filter.Offer(pressure,pressureTime,fix,now)) return false;
  auto const candidate = m_filter.Estimate(now);
  m_consistent = candidate.has_value();
  if (candidate)
  {
    if (!m_target) m_reference = candidate->referencePa;
    else
    {
      double const limit = 5 * std::clamp(static_cast<double>(now-m_lastUpdate)/1e9,0.0,20.0);
      m_reference += std::clamp(candidate->referencePa-m_reference,-limit,limit);
    }
    m_target = candidate;
  }
  // An inconsistent window must not accumulate correction time or appear
  // as a new tracking-quality calibration.
  m_lastUpdate = now;
  return true;
}
ReferenceStatus AutomaticAltitudeReference::Status(std::int64_t now) const
{
  if (!m_target || now < m_lastUpdate || !Fresh(m_target->newestFixNs,now,600*kSecond))
    return {ReferenceQuality::Unavailable,std::nullopt,-1,0,std::nullopt};
  auto const age = now-m_target->newestFixNs;
  auto const quality = age > 30*kSecond ? ReferenceQuality::Held :
      !m_consistent || m_target->provisional || std::abs(m_target->referencePa-m_reference)>80 ?
      ReferenceQuality::Provisional : ReferenceQuality::Tracking;
  return {quality,m_reference,age,m_target->samples,m_target->medianInputAccuracyM};
}

VerticalSpeedEstimator::VerticalSpeedEstimator(std::string source) : m_source(std::move(source))
{
  if (m_source.empty()) throw std::invalid_argument("Missing pressure source");
}
void VerticalSpeedEstimator::Clear() { m_samples.clear(); }
bool VerticalSpeedEstimator::Offer(double pressure,std::int64_t time)
{
  double const height = PressureAltitude(pressure,kStandardPressurePa);
  if (time <= 0 || !(height >= -500 && height <= 11000)) return false;
  if (!m_samples.empty())
  {
    auto const dt = time-m_samples.back().time;
    if (dt < kSecond/10) return false;
    if (dt > 3*kSecond) Clear();
  }
  m_samples.push_back({time,height});
  while (m_samples.size()>96 || time-m_samples.front().time>8*kSecond) m_samples.pop_front();
  return true;
}
std::optional<Measurement> VerticalSpeedEstimator::Latest(std::int64_t now) const
{
  if (m_samples.size()<3) return std::nullopt;
  auto const first = m_samples.front().time, last = m_samples.back().time;
  if (!Fresh(last,now,3*kSecond) || last-first<2*kSecond) return std::nullopt;
  double sumT=0,sumH=0,sumTT=0,sumTH=0;
  double const initial=m_samples.front().height;
  for (auto const & sample:m_samples)
  {
    double const t=static_cast<double>(sample.time-first)/1e9, h=sample.height-initial;
    sumT+=t;sumH+=h;sumTT+=t*t;sumTH+=t*h;
  }
  double const n=static_cast<double>(m_samples.size()), denominator=n*sumTT-sumT*sumT;
  if (!(denominator>0)) return std::nullopt;
  return Measurement(m_source,Quantity::VerticalSpeedMps,(n*sumTH-sumT*sumH)/denominator,
      kNaN,last,true);
}

std::optional<Tilt> FromGravity(double x,double y,double z,int rotation)
{
  double const norm=std::hypot(std::hypot(x,y),z);
  if (!(norm>=7.8&&norm<=11.8)||rotation<0||rotation>3) return std::nullopt;
  x/=norm;y/=norm;z/=norm;
  double const original=x;
  switch (rotation)
  {
  case 1:x=y;y=-original;break;
  case 2:x=-x;y=-y;break;
  case 3:x=-y;y=original;break;
  default:break;
  }
  constexpr double deg=180.0/std::numbers::pi_v<double>;
  return Tilt{deg*std::atan2(x,std::hypot(y,z)),deg*std::atan2(y,std::hypot(x,z)),
      deg*std::atan2(z,std::hypot(x,y)),deg*std::atan2(std::hypot(x,y),std::abs(z)),x,y};
}
}  // namespace instruments
