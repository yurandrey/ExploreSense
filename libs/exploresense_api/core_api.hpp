// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/sensor_api.hpp"
#include "exploresense_api/source_selection.hpp"
#include "exploresense_api/capture_api.hpp"
#include "exploresense_api/task_api.hpp"

#include <optional>
#include <vector>

namespace exploresense::api
{
inline constexpr unsigned kApiMajor = 0, kApiMinor = 15;

struct SensorSource
{
  SourceToken token;
  SourceInfo info;
};
using PressureSource = SensorSource;

struct TiltAngles
{
  double rightRad, topRad, normalRad, slopeRad;
};
class IMeasurementCore : public ICaptureCore
{
public:
  virtual ~IMeasurementCore() = default;
  virtual std::vector<SensorSource> MeasurementSources() = 0;
  // Fresh accepted event, including explicit Unavailable. Missing/stale
  // returns nullopt. Never infer a valid numeric zero from either case.
  virtual std::optional<MeasurementSample> Latest(SourceToken token, MeasurementKind kind) = 0;
  // Configuration survives reconnect/clock reset; invalid policy changes
  // leave the previous policy intact. Clear disables policy selection.
  virtual bool ConfigureSelection(MeasurementKind kind, SelectionPolicy policy) = 0;
  virtual bool ClearSelection(MeasurementKind kind) = 0;
  virtual std::optional<SelectedMeasurement> Selected(MeasurementKind kind) = 0;
  virtual std::optional<TiltAngles> Tilt(SourceToken token, int displayQuarterTurns) = 0;
};

struct PressureStatus
{
  std::optional<PressureSource> selected;
  std::optional<PressureSample> pressure;
  std::optional<double> verticalSpeedMps;
};

enum class AltitudeReferenceQuality { Unavailable, Provisional, Tracking, Held };
struct PressureAltitudeStatus
{
  std::optional<SourceToken> pressureSource, independentPositionSource;
  // ISA standard-pressure height is not a geodetic altitude.
  std::optional<double> standardPressureHeightM;
  std::optional<double> referencePressurePa;
  AltitudeReferenceQuality quality = AltitudeReferenceQuality::Unavailable;
  std::optional<Altitude> automaticAltitude;
  std::int64_t referenceAgeNs = -1;
  std::size_t referenceSamples = 0;
};

class IPressureCore
{
public:
  virtual ~IPressureCore() = default;
  virtual std::vector<PressureSource> Sources() = 0;
  // nullopt explicitly clears selection. Unknown token leaves selection unchanged.
  virtual bool Select(std::optional<SourceToken> token) = 0;
  virtual PressureStatus Status() = 0;
  // Trusted owner/adapter explicitly attests this connection supplies
  // independent, nonmock GNSS positions, normalized to EGM2008. Generic
  // source registration and a datum label alone are NOT such attestation.
  // nullopt revokes it; reattach/clock reset requires explicit reapproval.
  virtual bool SetIndependentPosition(std::optional<SourceToken> token) = 0;
  virtual PressureAltitudeStatus AltitudeStatus() = 0;
};
}  // namespace exploresense::api
