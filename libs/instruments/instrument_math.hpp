// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <deque>
#include <optional>
#include <string>

namespace instruments
{
inline constexpr double kStandardPressurePa = 101325.0;
double NormalizeHeading(double degrees);
double TrueHeading(double magneticDegrees, double declinationDegrees);
double PressureAltitude(double pressurePa, double referencePa);
double ReferencePressure(double pressurePa, double altitudeM);
bool ValidReferencePressure(double pressurePa);

enum class Quantity
{
  PressurePa, TemperatureC, HumidityPercent, LightLx, MagneticHeadingDeg, TrueHeadingDeg,
  PressureAltitudeM, CalibratedAltitudeM, AutoAltitudeM, VerticalSpeedMps
};
std::int64_t FreshnessNs(Quantity quantity);

// Local monotonic nanoseconds, not UTC or remote-device ticks. Adapters
// establish source identity, units and clock mapping before constructing.
// This is an internal value type, not a final external-sensor protocol.
class Measurement
{
public:
  Measurement(std::string source, Quantity quantity, double value, double uncertainty,
              std::int64_t monotonicNs, bool derived);
  std::string const & Source() const { return m_source; }
  Quantity Kind() const { return m_quantity; }
  double Value() const { return m_value; }
  double Uncertainty() const { return m_uncertainty; }
  std::int64_t TimeNs() const { return m_time; }
  bool Derived() const { return m_derived; }
  std::int64_t AgeNs(std::int64_t nowNs) const;
  bool IsFresh(std::int64_t nowNs) const;
private:
  std::string m_source;
  Quantity m_quantity;
  double m_value, m_uncertainty;
  std::int64_t m_time;
  bool m_derived;
};

enum class HeightKind { IndependentEgm2008, Ellipsoid, Unknown, Barometric, Terrain };
struct ReferenceFix
{
  HeightKind kind;
  double meters, verticalAccuracyM;
  std::int64_t timeNs;
};
struct ReferenceEstimate
{
  double referencePa, medianAbsoluteDeviationPa, medianInputAccuracyM;
  std::int64_t newestFixNs;
  std::size_t samples;
  bool provisional;
};

// One selected pressure source / independent GNSS session. No implicit
// datum conversion, weather query, clock lookup or sensor acquisition.
// Clear on source changes, GNSS epoch changes and monotonic-clock reset.
class AltitudeReferenceFilter
{
public:
  void Clear();
  bool Offer(double pressurePa, std::int64_t pressureNs, ReferenceFix const & fix,
             std::int64_t nowNs);
  std::optional<ReferenceEstimate> Estimate(std::int64_t nowNs);
private:
  struct Sample { std::int64_t time; double reference, accuracy; };
  void Trim(std::int64_t nowNs);
  std::deque<Sample> m_samples;
  std::int64_t m_lastFix = -1, m_lastNow = -1;
};

enum class ReferenceQuality { Unavailable, Provisional, Tracking, Held };
struct ReferenceStatus
{
  ReferenceQuality quality;
  std::optional<double> referencePa;
  std::int64_t ageNs;
  std::size_t samples;
  std::optional<double> medianInputAccuracyM;
};
class AutomaticAltitudeReference
{
public:
  void Clear();
  bool Offer(double pressurePa, std::int64_t pressureNs, ReferenceFix const & fix,
             std::int64_t nowNs);
  ReferenceStatus Status(std::int64_t nowNs) const;
private:
  AltitudeReferenceFilter m_filter;
  std::optional<ReferenceEstimate> m_target;
  double m_reference = 0.0;
  std::int64_t m_lastUpdate = -1;
  bool m_consistent = false;
};

// One source; regression of standard-pressure altitude, unaffected by
// reference-pressure recalibration. A >3 second input gap resets history.
class VerticalSpeedEstimator
{
public:
  explicit VerticalSpeedEstimator(std::string source);
  void Clear();
  bool Offer(double pressurePa, std::int64_t timeNs);
  std::optional<Measurement> Latest(std::int64_t nowNs) const;
private:
  struct Sample { std::int64_t time; double height; };
  std::string m_source;
  std::deque<Sample> m_samples;
};

// Inputs in device axes, acceleration in m/s². Quarter-turn is an abstract
// display-frame rotation, not an operating-system type. Plausible gravity
// magnitude does not prove that the instrument is at rest.
struct Tilt
{
  double rightDeg, topDeg, normalDeg, slopeDeg, rightComponent, topComponent;
};
std::optional<Tilt> FromGravity(double x, double y, double z, int quarterTurns);
}  // namespace instruments
