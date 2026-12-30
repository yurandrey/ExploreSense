// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/measurement.hpp"
#include "instruments/instrument_math.hpp"

#include <cmath>
#include <numbers>
#include <type_traits>

namespace exploresense::api
{
namespace
{
constexpr double pi = std::numbers::pi_v<double>;
constexpr std::int64_t second = 1000000000;
bool Uncertainty(std::optional<double> const & value)
{
  return !value || (std::isfinite(*value) && *value >= 0);
}
bool ValidAltitude(Altitude const & a)
{
  if (!std::isfinite(a.meters) || !Uncertainty(a.uncertaintyM)) return false;
  switch (a.datum)
  {
  case HeightDatum::Relative: return a.relativeReference != 0;
  case HeightDatum::Wgs84Ellipsoid: case HeightDatum::Egm2008: case HeightDatum::Unknown:
    return a.relativeReference == 0;
  }
  return false;
}
bool ValidFrame(VectorFrame frame)
{
  return frame == VectorFrame::Device || frame == VectorFrame::TrueEnu ||
      frame == VectorFrame::MagneticEnu;
}
bool ValidQuality(SampleQuality q)
{
  return q == SampleQuality::Unspecified || q == SampleQuality::Good || q == SampleQuality::Degraded;
}
bool ValidCalibration(CalibrationState c)
{
  return c == CalibrationState::Unspecified || c == CalibrationState::Raw || c == CalibrationState::Calibrated;
}
}
bool ValidMeasurementKind(MeasurementKind kind)
{
  return kind >= MeasurementKind::Pressure && kind < MeasurementKind::Count;
}
MeasurementKind KindOf(MeasurementValue const & value)
{
  if (value.valueless_by_exception()) return MeasurementKind::Count;
  return std::visit([](auto const & v) {
    using T = std::decay_t<decltype(v)>;
    if constexpr (std::is_same_v<T, Unavailable>) return v.kind;
    else return T::kind;
  }, value);
}
bool ValidMeasurement(MeasurementSample const & sample)
{
  if (sample.epoch == 0 || sample.monotonicNs <= 0 ||
      !ValidQuality(sample.quality) || !ValidCalibration(sample.calibration) ||
      !ValidMeasurementKind(KindOf(sample.value))) return false;
  return std::visit([](auto const & v) {
    using T = std::decay_t<decltype(v)>;
    if constexpr (std::is_same_v<T, Unavailable>) return ValidMeasurementKind(v.kind);
    else if constexpr (std::is_same_v<T, Altitude>) return ValidAltitude(v);
    else if constexpr (std::is_same_v<T, Position>)
      return std::isfinite(v.latitudeRad) && std::isfinite(v.longitudeRad) &&
          std::abs(v.latitudeRad) <= pi/2 && v.longitudeRad >= -pi && v.longitudeRad < pi &&
          Uncertainty(v.horizontalAccuracyM) && (!v.altitude || ValidAltitude(*v.altitude));
    else if constexpr (std::is_same_v<T, Orientation>)
    {
      if ((v.frame != OrientationFrame::DeviceToTrueEnu && v.frame != OrientationFrame::DeviceToMagneticEnu) ||
          !Uncertainty(v.angularUncertaintyRad)) return false;
      auto const norm = std::hypot(std::hypot(v.w,v.x),std::hypot(v.y,v.z));
      return std::isfinite(norm) && std::abs(norm-1.0) <= 1e-6;
    }
    else if constexpr (std::is_same_v<T, StepCount>) return v.counterEpoch != 0;
    else if constexpr (std::is_same_v<T, Gravity> || std::is_same_v<T, Acceleration> ||
                       std::is_same_v<T, AngularVelocity> || std::is_same_v<T, MagneticField>)
      return ValidFrame(v.frame) && std::isfinite(v.x) && std::isfinite(v.y) &&
          std::isfinite(v.z) && Uncertainty(v.uncertainty);
    else
    {
      if (!std::isfinite(v.value) || !Uncertainty(v.uncertainty)) return false;
      if constexpr (std::is_same_v<T, Pressure>) return v.value > 0;
      else if constexpr (std::is_same_v<T, Temperature> || std::is_same_v<T, Illuminance> ||
                         std::is_same_v<T, Speed>) return v.value >= 0;
      else if constexpr (std::is_same_v<T, Humidity>) return v.value >= 0 && v.value <= 1;
      else if constexpr (std::is_same_v<T, MagneticHeading> || std::is_same_v<T, TrueHeading>)
        return v.value >= 0 && v.value < 2*pi;
      else return true; // signed vertical speed
    }
  }, sample.value);
}
std::int64_t MeasurementFreshnessNs(MeasurementKind kind)
{
  using instruments::Quantity;
  switch (kind)
  {
  case MeasurementKind::Pressure: return instruments::FreshnessNs(Quantity::PressurePa);
  case MeasurementKind::Temperature: return instruments::FreshnessNs(Quantity::TemperatureC);
  case MeasurementKind::Humidity: return instruments::FreshnessNs(Quantity::HumidityPercent);
  case MeasurementKind::Illuminance: return instruments::FreshnessNs(Quantity::LightLx);
  case MeasurementKind::MagneticHeading: return instruments::FreshnessNs(Quantity::MagneticHeadingDeg);
  case MeasurementKind::TrueHeading: return instruments::FreshnessNs(Quantity::TrueHeadingDeg);
  case MeasurementKind::VerticalSpeed: return instruments::FreshnessNs(Quantity::VerticalSpeedMps);
  case MeasurementKind::Position: case MeasurementKind::Speed: return 5*second;
  case MeasurementKind::Gravity: case MeasurementKind::Acceleration: case MeasurementKind::AngularVelocity:
  case MeasurementKind::MagneticField: case MeasurementKind::Orientation: return second;
  case MeasurementKind::Altitude: case MeasurementKind::StepCount: return 30*second;
  case MeasurementKind::Count: return 0;
  }
  return 0;
}
}  // namespace exploresense::api
