// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstdint>
#include <optional>
#include <variant>

namespace exploresense::api
{
enum class MeasurementKind
{
  Pressure, Temperature, Humidity, Illuminance, MagneticHeading, TrueHeading,
  Position, Altitude, Gravity, Acceleration, AngularVelocity, MagneticField,
  Orientation, Speed, StepCount, VerticalSpeed, Count
};
enum class SampleQuality { Unspecified, Good, Degraded };
enum class CalibrationState { Unspecified, Raw, Calibrated };

// Each scalar has its own C++ type. Uncertainty, when present, is a
// nonnegative estimate in the same units; no universal confidence level.
template <MeasurementKind K> struct ScalarReading
{
  static constexpr auto kind = K;
  double value = 0;
  std::optional<double> uncertainty;
};
using Pressure = ScalarReading<MeasurementKind::Pressure>; // Pa
using Temperature = ScalarReading<MeasurementKind::Temperature>; // K
using Humidity = ScalarReading<MeasurementKind::Humidity>; // fraction [0,1]
using Illuminance = ScalarReading<MeasurementKind::Illuminance>; // lx
using MagneticHeading = ScalarReading<MeasurementKind::MagneticHeading>; // rad [0,2pi), clockwise
using TrueHeading = ScalarReading<MeasurementKind::TrueHeading>; // rad [0,2pi), clockwise
using Speed = ScalarReading<MeasurementKind::Speed>; // m/s, nonnegative
using VerticalSpeed = ScalarReading<MeasurementKind::VerticalSpeed>; // m/s, positive up

enum class HeightDatum { Wgs84Ellipsoid, Egm2008, Relative, Unknown };
struct Altitude
{
  static constexpr auto kind = MeasurementKind::Altitude;
  double meters = 0;
  HeightDatum datum = HeightDatum::Unknown;
  std::optional<double> uncertaintyM;
  // Nonzero source/session-local reference identity for relative heights.
  // Never infer that two different references have a common zero.
  std::uint64_t relativeReference = 0;
};
struct Position
{
  static constexpr auto kind = MeasurementKind::Position;
  double latitudeRad = 0, longitudeRad = 0; // WGS84, longitude [-pi,pi)
  std::optional<double> horizontalAccuracyM;
  std::optional<Altitude> altitude;
};

// Device axes: x right, y top, z out of screen in a fixed device frame,
// not current display rotation. ENU axes: east, north, up. Magnetic ENU
// uses magnetic north. Acceleration includes an explicit distinct Gravity
// quantity; Acceleration is proper acceleration (including support force).
enum class VectorFrame { Device, TrueEnu, MagneticEnu };
template <MeasurementKind K> struct VectorReading
{
  static constexpr auto kind = K;
  double x = 0, y = 0, z = 0;
  VectorFrame frame = VectorFrame::Device;
  std::optional<double> uncertainty;
};
using Gravity = VectorReading<MeasurementKind::Gravity>; // m/s², gravity estimate in device sensor convention
using Acceleration = VectorReading<MeasurementKind::Acceleration>; // m/s²
using AngularVelocity = VectorReading<MeasurementKind::AngularVelocity>; // rad/s
using MagneticField = VectorReading<MeasurementKind::MagneticField>; // tesla

enum class OrientationFrame { DeviceToTrueEnu, DeviceToMagneticEnu };
struct Orientation
{
  static constexpr auto kind = MeasurementKind::Orientation;
  // Unit Hamilton quaternion (w,x,y,z), active rotation v' = q*v*q^-1.
  double w = 1, x = 0, y = 0, z = 0;
  OrientationFrame frame = OrientationFrame::DeviceToTrueEnu;
  std::optional<double> angularUncertaintyRad;
};
struct StepCount
{
  static constexpr auto kind = MeasurementKind::StepCount;
  std::uint64_t count = 0; // cumulative within source-specific counter epoch
  std::uint64_t counterEpoch = 0;
};
struct Unavailable { MeasurementKind kind; };

using MeasurementValue = std::variant<Pressure, Temperature, Humidity, Illuminance,
    MagneticHeading, TrueHeading, Position, Altitude, Gravity, Acceleration,
    AngularVelocity, MagneticField, Orientation, Speed, StepCount, VerticalSpeed, Unavailable>;

struct MeasurementSample
{
  std::uint64_t epoch = 0;
  std::int64_t monotonicNs = 0;
  MeasurementValue value;
  SampleQuality quality = SampleQuality::Unspecified;
  CalibrationState calibration = CalibrationState::Unspecified;
  bool derived = false;
};

MeasurementKind KindOf(MeasurementValue const & value);
bool ValidMeasurementKind(MeasurementKind kind);
bool ValidMeasurement(MeasurementSample const & sample);
// Zero for unknown kinds; shared policies reused for existing instruments.
std::int64_t MeasurementFreshnessNs(MeasurementKind kind);
}  // namespace exploresense::api
