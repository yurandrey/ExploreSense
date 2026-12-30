// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/pressure_runtime.hpp"

#include <algorithm>
#include <cmath>
#include <utility>

namespace exploresense::api
{
namespace
{
// Reuse the production pressure freshness policy; the estimator independently
// expires vertical speed after three seconds.
std::int64_t PressureFreshNs() { return instruments::FreshnessNs(instruments::Quantity::PressurePa); }
bool ValidSource(SourceInfo const & info)
{
  if (info.id.empty() || info.id.size() > 128 ||
      !std::all_of(info.id.begin(), info.id.end(), [](char c)
      { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
               (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.'; }))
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
    // Keep the last valid clock to reject continued backwards time.
    return std::nullopt;
  }
  if (m_lastClock && now.epoch != m_lastClock->epoch)
    ResetSessions();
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
    if (entry.info.id == info.id)
      return std::nullopt;
  }
  SourceToken const token{m_nextToken++};
  m_sources.emplace(token.value, Entry{std::move(info), std::nullopt});
  return token;
}

bool PressureRuntime::Detach(SourceToken token)
{
  if (!Refresh() || m_sources.erase(token.value) == 0)
    return false;
  if (m_selected == token)
    ResetSelection();
  return true;
}

IngressResult PressureRuntime::Offer(SourceToken token, PressureSample sample)
{
  auto const now = Refresh();
  if (!now)
    return IngressResult::ClockUnavailable;
  auto it = m_sources.find(token.value);
  if (it == m_sources.end())
    return IngressResult::UnknownSource;
  if (sample.epoch != now->epoch)
    return IngressResult::WrongEpoch;
  if (sample.monotonicNs <= 0 || sample.monotonicNs > now->monotonicNs ||
      !std::isfinite(sample.pascals) || sample.pascals <= 0 ||
      (sample.uncertaintyPa && (!std::isfinite(*sample.uncertaintyPa) || *sample.uncertaintyPa < 0)))
    return IngressResult::Invalid;
  auto & entry = it->second;
  if (now->monotonicNs - sample.monotonicNs > PressureFreshNs() ||
      (entry.latest && sample.monotonicNs <= entry.latest->monotonicNs))
    return IngressResult::Stale;
  entry.latest = sample;
  if (m_selected == token && m_estimator)
  {
    double const altitude = instruments::PressureAltitude(sample.pascals, instruments::kStandardPressurePa);
    if (!(altitude >= -500 && altitude <= 11000))
      m_estimator->Clear();
    else
      m_estimator->Offer(sample.pascals, sample.monotonicNs);
  }
  return IngressResult::Accepted;
}

std::vector<PressureSource> PressureRuntime::Sources()
{
  std::vector<PressureSource> result;
  if (!Refresh()) return result;
  for (auto const & [id, entry] : m_sources)
    result.push_back({SourceToken{id}, entry.info});
  return result;
}

bool PressureRuntime::Select(std::optional<SourceToken> token)
{
  if (!Refresh()) return false;
  if (!token)
  {
    ResetSelection();
    return true;
  }
  auto const it = m_sources.find(token->value);
  if (it == m_sources.end()) return false;
  if (m_selected == token) return true;
  // Construct before changing the active selection.
  m_estimator.emplace(it->second.info.id);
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
  if (entry.latest && now->monotonicNs - entry.latest->monotonicNs <= PressureFreshNs())
    result.pressure = entry.latest;
  if (result.pressure && m_estimator)
    if (auto speed = m_estimator->Latest(now->monotonicNs))
      result.verticalSpeedMps = speed->Value();
  return result;
}
}  // namespace exploresense::api
