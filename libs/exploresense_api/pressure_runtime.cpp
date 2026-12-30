// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/pressure_runtime.hpp"

#include <algorithm>
#include <numbers>
#include <utility>

namespace exploresense::api
{
namespace
{
bool Supports(SourceInfo const & info, MeasurementKind kind)
{
  return std::find(info.streams.begin(),info.streams.end(),kind) != info.streams.end();
}
bool ValidSource(SourceInfo const & info)
{
  if (info.id.empty() || info.id.size() > 128 ||
      !std::all_of(info.id.begin(), info.id.end(), [](char c)
      { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
               (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.'; }) ||
      info.streams.empty() || info.streams.size() > static_cast<std::size_t>(MeasurementKind::Count))
    return false;
  for (auto it = info.streams.begin(); it != info.streams.end(); ++it)
    if (!ValidMeasurementKind(*it) || std::find(info.streams.begin(),it,*it) != it)
      return false;
  switch (info.kind)
  {
  case SourceKind::BuiltIn: case SourceKind::External: case SourceKind::Simulated:
  case SourceKind::Replay: case SourceKind::Derived: return true;
  }
  return false;
}
}

void PressureRuntime::ResetSelection()
{
  m_selected.reset();
  m_estimator.reset();
}
void PressureRuntime::ResetSessions()
{
  ResetSelection();
  m_sources.clear();
}

std::optional<ClockReading> PressureRuntime::Refresh()
{
  auto const now = m_clock.Read();
  if (now.epoch == 0 || now.monotonicNs <= 0 ||
      (m_lastClock && now.epoch == m_lastClock->epoch && now.monotonicNs < m_lastClock->monotonicNs))
  {
    ResetSessions();
    return std::nullopt;
  }
  if (m_lastClock && now.epoch != m_lastClock->epoch) ResetSessions();
  m_lastClock = now;
  return now;
}

std::optional<SourceToken> PressureRuntime::Attach(SourceInfo info)
{
  if (!Refresh() || !ValidSource(info) || m_sources.size() >= kMaxSources || m_nextToken == 0)
    return std::nullopt;
  for (auto const & [id, entry] : m_sources)
  {
    (void)id;
    if (entry.info.id == info.id) return std::nullopt;
  }
  SourceToken const token{m_nextToken++};
  m_sources.emplace(token.value, Entry{std::move(info), {}});
  return token;
}

bool PressureRuntime::Detach(SourceToken token)
{
  if (!Refresh() || m_sources.erase(token.value) == 0) return false;
  if (m_selected == token) ResetSelection();
  return true;
}

IngressResult PressureRuntime::Offer(SourceToken token, PressureSample sample)
{
  return OfferMeasurement(token, {sample.epoch, sample.monotonicNs,
      Pressure{sample.pascals, sample.uncertaintyPa}});
}

IngressResult PressureRuntime::OfferMeasurement(SourceToken token, MeasurementSample sample)
{
  auto const now = Refresh();
  if (!now) return IngressResult::ClockUnavailable;
  auto it = m_sources.find(token.value);
  if (it == m_sources.end()) return IngressResult::UnknownSource;
  if (sample.epoch != now->epoch) return IngressResult::WrongEpoch;
  if (!ValidMeasurement(sample) || sample.monotonicNs > now->monotonicNs) return IngressResult::Invalid;
  auto const kind = KindOf(sample.value);
  auto & entry = it->second;
  if (!Supports(entry.info,kind)) return IngressResult::Unsupported;
  auto const previous = entry.latest.find(kind);
  if (now->monotonicNs - sample.monotonicNs > MeasurementFreshnessNs(kind) ||
      (previous != entry.latest.end() && sample.monotonicNs <= previous->second.monotonicNs))
    return IngressResult::Stale;
  entry.latest.insert_or_assign(kind,sample);
  if (kind == MeasurementKind::Pressure && m_selected == token && m_estimator)
  {
    auto const * pressure = std::get_if<Pressure>(&sample.value);
    if (!pressure) m_estimator->Clear();
    else
    {
      double const altitude = instruments::PressureAltitude(pressure->value, instruments::kStandardPressurePa);
      if (!(altitude >= -500 && altitude <= 11000)) m_estimator->Clear();
      else m_estimator->Offer(pressure->value, sample.monotonicNs);
    }
  }
  return IngressResult::Accepted;
}

std::vector<SensorSource> PressureRuntime::MeasurementSources()
{
  std::vector<SensorSource> result;
  if (!Refresh()) return result;
  for (auto const & [id, entry] : m_sources)
    result.push_back({SourceToken{id}, entry.info});
  return result;
}
std::vector<PressureSource> PressureRuntime::Sources()
{
  auto result = MeasurementSources();
  std::erase_if(result, [](auto const & source) { return !Supports(source.info,MeasurementKind::Pressure); });
  return result;
}
std::optional<MeasurementSample> PressureRuntime::Latest(SourceToken token, MeasurementKind kind)
{
  auto const now = Refresh();
  if (!now || !ValidMeasurementKind(kind)) return std::nullopt;
  auto const source = m_sources.find(token.value);
  if (source == m_sources.end()) return std::nullopt;
  auto const it = source->second.latest.find(kind);
  if (it == source->second.latest.end() ||
      now->monotonicNs - it->second.monotonicNs > MeasurementFreshnessNs(kind)) return std::nullopt;
  return it->second;
}
std::optional<TiltAngles> PressureRuntime::Tilt(SourceToken token, int displayQuarterTurns)
{
  auto const event = Latest(token,MeasurementKind::Gravity);
  if (!event) return std::nullopt;
  auto const * gravity = std::get_if<Gravity>(&event->value);
  if (!gravity || gravity->frame != VectorFrame::Device) return std::nullopt;
  auto const tilt = instruments::FromGravity(gravity->x,gravity->y,gravity->z,displayQuarterTurns);
  if (!tilt) return std::nullopt;
  constexpr double rad = std::numbers::pi_v<double>/180.0;
  return TiltAngles{tilt->rightDeg*rad,tilt->topDeg*rad,tilt->normalDeg*rad,tilt->slopeDeg*rad};
}

bool PressureRuntime::Select(std::optional<SourceToken> token)
{
  if (!Refresh()) return false;
  if (!token) { ResetSelection(); return true; }
  auto const it = m_sources.find(token->value);
  if (it == m_sources.end() || !Supports(it->second.info,MeasurementKind::Pressure)) return false;
  if (m_selected == token) return true;
  // Construct before changing the active selection.
  instruments::VerticalSpeedEstimator replacement(it->second.info.id);
  m_estimator = std::move(replacement);
  m_selected = token;
  return true;
}

PressureStatus PressureRuntime::Status()
{
  PressureStatus result;
  auto const now = Refresh();
  if (!now || !m_selected) return result;
  auto const & entry = m_sources.at(m_selected->value);
  result.selected = PressureSource{*m_selected, entry.info};
  auto const it = entry.latest.find(MeasurementKind::Pressure);
  if (it != entry.latest.end() && now->monotonicNs - it->second.monotonicNs <=
      MeasurementFreshnessNs(MeasurementKind::Pressure))
    if (auto const * p = std::get_if<Pressure>(&it->second.value))
      result.pressure = PressureSample{it->second.epoch,it->second.monotonicNs,p->value,p->uncertainty};
  if (result.pressure && m_estimator)
    if (auto speed = m_estimator->Latest(now->monotonicNs))
      result.verticalSpeedMps = speed->Value();
  return result;
}
}  // namespace exploresense::api
