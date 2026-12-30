// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/core_api.hpp"
#include "exploresense_api/platform_api.hpp"
#include "instruments/instrument_math.hpp"

#include <cstddef>
#include <map>

namespace exploresense::api
{
// Owner serializes all calls, including source callbacks. Clock outlives
// runtime. Stop callbacks before destroying runtime; tokens cannot cross instances.
class PressureRuntime final : public IPressureCore, public IPressureIngress,
                              public IMeasurementCore, public IMeasurementIngress
{
public:
  static constexpr std::size_t kMaxSources = 64;
  explicit PressureRuntime(IClock const & clock) : m_clock(clock) {}
  PressureRuntime(PressureRuntime const &) = delete;
  PressureRuntime & operator=(PressureRuntime const &) = delete;

  std::optional<SourceToken> Attach(SourceInfo info) override;
  bool Detach(SourceToken token) override;
  IngressResult Offer(SourceToken token, PressureSample sample) override;
  IngressResult OfferMeasurement(SourceToken token, MeasurementSample sample) override;
  std::vector<SensorSource> MeasurementSources() override;
  std::optional<MeasurementSample> Latest(SourceToken token, MeasurementKind kind) override;
  bool StartCapture(std::size_t eventLimit = 4096) override;
  CaptureInfo CaptureStatus() override;
  std::optional<CaptureLog> TakeCapture() override;
  std::optional<CaptureLog> RotateCapture() override;
  bool ConfigureSelection(MeasurementKind kind, SelectionPolicy policy) override;
  bool ClearSelection(MeasurementKind kind) override;
  std::optional<SelectedMeasurement> Selected(MeasurementKind kind) override;
  std::optional<TiltAngles> Tilt(SourceToken token, int displayQuarterTurns) override;
  std::vector<PressureSource> Sources() override;
  bool Select(std::optional<SourceToken> token) override;
  PressureStatus Status() override;
  bool SetIndependentPosition(std::optional<SourceToken> token) override;
  PressureAltitudeStatus AltitudeStatus() override;

private:
  struct Entry
  {
    SourceInfo info;
    std::map<MeasurementKind, MeasurementSample> latest;
  };
  struct Choice
  {
    SelectionPolicy policy;
    std::optional<SourceToken> current, pending;
    std::int64_t pendingSince = 0;
  };
  void Evaluate(MeasurementKind kind, ClockReading const & now);
  void SetPressureSource(std::optional<SourceToken> token);
  std::map<MeasurementKind, Choice> m_choices;
  std::optional<ClockReading> Refresh();
  void ResetSessions();
  void CaptureEvent(SourceToken token, SourceInfo const & source, ClockReading const & now,
                    std::optional<MeasurementSample> sample);
  std::optional<CaptureLog> m_capture;
  std::size_t m_captureLimit = 0;
  void ResetSelection();
  void UpdateAltitudeReference(ClockReading const & now);
  std::optional<SourceToken> m_referenceSource;
  instruments::AutomaticAltitudeReference m_reference;
  IClock const & m_clock;
  std::optional<ClockReading> m_lastClock;
  std::uint64_t m_nextToken = 1;
  std::map<std::uint64_t, Entry> m_sources;
  std::optional<SourceToken> m_selected;
  std::optional<instruments::VerticalSpeedEstimator> m_estimator;
};
}  // namespace exploresense::api
