// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/pressure_runtime.hpp"

#include <algorithm>
#include <numbers>
#include <tuple>
#include <utility>

namespace exploresense::api
{
namespace
{
bool Physical(SourceKind kind)
{
  return kind == SourceKind::BuiltIn || kind == SourceKind::External;
}
bool Supports(SourceInfo const & info, MeasurementKind kind)
{
  return std::find(info.streams.begin(),info.streams.end(),kind) != info.streams.end();
}
bool ValidId(std::string const & id)
{
  return !id.empty() && id.size() <= 128 &&
      std::all_of(id.begin(), id.end(), [](char c)
      { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
               (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.'; });
}
}
bool ValidSourceInfo(SourceInfo const & info)
{
  if (!ValidId(info.id) || info.streams.empty() || info.streams.size() > static_cast<std::size_t>(MeasurementKind::Count))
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

void PressureRuntime::ResetSelection()
{
  m_selected.reset();
  m_estimator.reset();
  m_reference.Clear();
}
void PressureRuntime::ResetSessions()
{
  ResetSelection();
  m_referenceSource.reset();
  if (m_capture && m_capture->state == CaptureState::Recording)
    m_capture->state = CaptureState::ClockReset;
  m_sources.clear();
  for (auto & [kind, choice] : m_choices)
  {
    (void)kind;
    choice.current.reset();
    choice.pending.reset();
  }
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
  if (!Refresh() || !ValidSourceInfo(info) || m_sources.size() >= kMaxSources || m_nextToken == 0)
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
  auto const now = Refresh();
  if (!now) return false;
  auto const it = m_sources.find(token.value);
  if (it == m_sources.end()) return false;
  CaptureEvent(token,it->second.info,*now,std::nullopt);
  m_sources.erase(it);
  if (m_referenceSource == token)
  {
    m_referenceSource.reset();
    m_reference.Clear();
  }
  if (m_selected == token) ResetSelection();
  for (auto const & [kind, choice] : m_choices)
  {
    (void)choice;
    Evaluate(kind,*now);
  }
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
  // Observe any stale gap before replacing the old event. A recovered
  // candidate cannot inherit a pending interval across that gap.
  Evaluate(kind,*now);
  CaptureEvent(token,entry.info,*now,sample);
  entry.latest.insert_or_assign(kind,sample);
  Evaluate(kind,*now);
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
  if ((kind == MeasurementKind::Pressure && m_selected == token) ||
      (kind == MeasurementKind::Position && m_referenceSource == token))
    UpdateAltitudeReference(*now);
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

bool PressureRuntime::StartCapture(std::size_t eventLimit)
{
  auto const now = Refresh();
  if (!now || m_capture || eventLimit == 0 || eventLimit > kMaxCaptureEvents)
    return false;
  CaptureLog log{now->epoch,now->monotonicNs,now->utcMs,CaptureState::Recording,{}};
  log.events.reserve(eventLimit);
  m_capture.emplace(std::move(log));
  m_captureLimit = eventLimit;
  return true;
}
CaptureInfo PressureRuntime::CaptureStatus()
{
  (void)Refresh();
  if (!m_capture) return {CaptureState::Off,0,0};
  return {m_capture->state,m_capture->events.size(),m_captureLimit};
}
std::optional<CaptureLog> PressureRuntime::TakeCapture()
{
  (void)Refresh();
  if (!m_capture) return std::nullopt;
  if (m_capture->state == CaptureState::Recording) m_capture->state = CaptureState::Stopped;
  auto result = std::move(m_capture);
  m_capture.reset();
  m_captureLimit = 0;
  return result;
}
std::optional<CaptureLog> PressureRuntime::RotateCapture()
{
  auto const now=Refresh();
  if(!now || !m_capture || m_capture->events.empty() ||
     (m_capture->state!=CaptureState::Recording && m_capture->state!=CaptureState::Limit))
    return std::nullopt;
  CaptureLog next{now->epoch,now->monotonicNs,now->utcMs,CaptureState::Recording,{}};
  // Allocate before moving the old segment. On allocation failure the old
  // trace is still owned by the runtime.
  next.events.reserve(m_captureLimit);
  if(m_capture->state==CaptureState::Recording) m_capture->state=CaptureState::Stopped;
  auto result=std::move(m_capture);
  m_capture.emplace(std::move(next));
  return result;
}
void PressureRuntime::CaptureEvent(SourceToken token, SourceInfo const & source, ClockReading const & now,
                                   std::optional<MeasurementSample> sample)
{
  if (!m_capture || m_capture->state != CaptureState::Recording) return;
  m_capture->events.push_back({token,source,now.monotonicNs,now.utcMs,std::move(sample)});
  if (m_capture->events.size() == m_captureLimit) m_capture->state = CaptureState::Limit;
}

void PressureRuntime::SetPressureSource(std::optional<SourceToken> token)
{
  if (m_selected == token) return;
  if (!token) { ResetSelection(); return; }
  instruments::VerticalSpeedEstimator replacement(m_sources.at(token->value).info.id);
  m_estimator = std::move(replacement);
  m_reference.Clear();
  m_selected = token;
}

bool PressureRuntime::ConfigureSelection(MeasurementKind kind, SelectionPolicy policy)
{
  if (!ValidMeasurementKind(kind) || policy.recoveryNs < 0 || policy.recoveryNs > 60000000000LL ||
      policy.preferred.size() > kMaxSources ||
      (policy.mode != SelectionMode::Automatic && policy.mode != SelectionMode::Manual) ||
      (policy.mode == SelectionMode::Manual && policy.preferred.empty()) ||
      (policy.mode == SelectionMode::Automatic && policy.fallback))
    return false;
  for (auto it = policy.preferred.begin(); it != policy.preferred.end(); ++it)
    if (!ValidId(*it) || std::find(policy.preferred.begin(),it,*it) != it) return false;
  auto const now = Refresh();
  m_choices.insert_or_assign(kind,Choice{std::move(policy),std::nullopt,std::nullopt,0});
  if (kind == MeasurementKind::Pressure) ResetSelection();
  if (now) Evaluate(kind,*now);
  return true;
}
bool PressureRuntime::ClearSelection(MeasurementKind kind)
{
  if (!ValidMeasurementKind(kind)) return false;
  (void)Refresh();
  m_choices.erase(kind);
  if (kind == MeasurementKind::Pressure) ResetSelection();
  return true;
}

void PressureRuntime::Evaluate(MeasurementKind kind, ClockReading const & now)
{
  auto choiceIt = m_choices.find(kind);
  if (choiceIt == m_choices.end()) return;
  auto & choice = choiceIt->second;
  auto const & policy = choice.policy;
  // Manual primary outranks quality. Automatic: quality, then configured
  // priority. Equal-ranked active sources remain active; ID breaks initial ties.
  using Rank = std::tuple<int,int,std::size_t>;
  struct Candidate { SourceToken token; Rank rank; std::string const * id; };
  std::optional<Candidate> best, current;
  for (auto const & [id, entry] : m_sources)
  {
    if ((!policy.allowTestSources && (entry.info.kind == SourceKind::Simulated ||
                                     entry.info.kind == SourceKind::Replay)) ||
        (!policy.allowDerived && entry.info.kind == SourceKind::Derived)) continue;
    auto const it = entry.latest.find(kind);
    if (it == entry.latest.end() || now.monotonicNs-it->second.monotonicNs > MeasurementFreshnessNs(kind) ||
        std::holds_alternative<Unavailable>(it->second.value) ||
        (!policy.allowDerived && it->second.derived)) continue;
    auto const pref = std::find(policy.preferred.begin(),policy.preferred.end(),entry.info.id);
    bool const primary = policy.mode == SelectionMode::Manual && pref == policy.preferred.begin();
    if (policy.mode == SelectionMode::Manual && !primary && !policy.fallback) continue;
    int const quality = it->second.quality == SampleQuality::Good ? 0 :
                        it->second.quality == SampleQuality::Unspecified ? 1 : 2;
    Candidate const c{SourceToken{id},
        {primary ? 0 : 1,quality,static_cast<std::size_t>(pref-policy.preferred.begin())},&entry.info.id};
    if (choice.current == c.token) current = c;
    if (!best || c.rank < best->rank || (c.rank == best->rank && *c.id < *best->id)) best = c;
  }
  if (!current)
  {
    choice.current = best ? std::optional<SourceToken>{best->token} : std::nullopt;
    choice.pending.reset();
  }
  else if (best && best->rank < current->rank)
  {
    if (choice.pending != best->token)
    {
      choice.pending = best->token;
      choice.pendingSince = now.monotonicNs;
    }
    if (now.monotonicNs-choice.pendingSince >= policy.recoveryNs)
    {
      choice.current = best->token;
      choice.pending.reset();
    }
  }
  else choice.pending.reset();
  if (kind == MeasurementKind::Pressure) SetPressureSource(choice.current);
}
std::optional<SelectedMeasurement> PressureRuntime::Selected(MeasurementKind kind)
{
  auto const now = Refresh();
  if (!now) return std::nullopt;
  Evaluate(kind,*now);
  auto const it = m_choices.find(kind);
  if (it == m_choices.end() || !it->second.current) return std::nullopt;
  auto const token = *it->second.current;
  auto const & entry = m_sources.at(token.value);
  return SelectedMeasurement{token,entry.info,entry.latest.at(kind)};
}

bool PressureRuntime::Select(std::optional<SourceToken> token)
{
  if (!Refresh()) return false;
  if (token)
  {
    auto const it = m_sources.find(token->value);
    if (it == m_sources.end() || !Supports(it->second.info,MeasurementKind::Pressure)) return false;
  }
  // Existing token-based manual facade remains strict and disables policy.
  m_choices.erase(MeasurementKind::Pressure);
  SetPressureSource(token);
  return true;
}

bool PressureRuntime::SetIndependentPosition(std::optional<SourceToken> token)
{
  if (!Refresh()) return false;
  if (token)
  {
    auto const it=m_sources.find(token->value);
    if (it==m_sources.end() || !Physical(it->second.info.kind) ||
        !Supports(it->second.info,MeasurementKind::Position)) return false;
  }
  if (m_referenceSource!=token)
  {
    m_reference.Clear();
    m_referenceSource=token;
  }
  return true;
}
void PressureRuntime::UpdateAltitudeReference(ClockReading const & now)
{
  if (!m_referenceSource || !m_selected) return;
  auto const & pressureEntry=m_sources.at(m_selected->value);
  auto const & positionEntry=m_sources.at(m_referenceSource->value);
  auto const p=pressureEntry.latest.find(MeasurementKind::Pressure);
  auto const g=positionEntry.latest.find(MeasurementKind::Position);
  if (!Physical(pressureEntry.info.kind) || !Physical(positionEntry.info.kind))
  {
    m_reference.Clear();
    return;
  }
  if (p==pressureEntry.latest.end() || g==positionEntry.latest.end()) return;
  auto const * pressure=std::get_if<Pressure>(&p->second.value);
  auto const * position=std::get_if<Position>(&g->second.value);
  if (!pressure || !position || p->second.derived || g->second.derived ||
      !position->altitude || position->altitude->datum!=HeightDatum::Egm2008)
  {
    m_reference.Clear();
    return;
  }
  auto const & height=*position->altitude;
  if (!height.uncertaintyM) return;
  // Existing estimator owns pairing, freshness, accuracy, consistency,
  // correction rate and independent-fix ordering policy.
  m_reference.Offer(pressure->value,p->second.monotonicNs,
      {instruments::HeightKind::IndependentEgm2008,height.meters,*height.uncertaintyM,
       g->second.monotonicNs},now.monotonicNs);
}
PressureAltitudeStatus PressureRuntime::AltitudeStatus()
{
  PressureAltitudeStatus result;
  auto const now=Refresh();
  if (!now) return result;
  Evaluate(MeasurementKind::Pressure,*now);
  result.pressureSource=m_selected;
  result.independentPositionSource=m_referenceSource;
  if (!m_selected) return result;
  auto const & entry=m_sources.at(m_selected->value);
  auto const it=entry.latest.find(MeasurementKind::Pressure);
  if (it==entry.latest.end() ||
      now->monotonicNs-it->second.monotonicNs>MeasurementFreshnessNs(MeasurementKind::Pressure))
    return result;
  auto const * pressure=std::get_if<Pressure>(&it->second.value);
  if (!pressure) return result;
  auto const standard=instruments::PressureAltitude(pressure->value,instruments::kStandardPressurePa);
  if (standard>=-500 && standard<=11000) result.standardPressureHeightM=standard;
  if (!Physical(entry.info.kind) || it->second.derived || !m_referenceSource) return result;
  auto const status=m_reference.Status(now->monotonicNs);
  switch(status.quality)
  {
  case instruments::ReferenceQuality::Unavailable: return result;
  case instruments::ReferenceQuality::Provisional: result.quality=AltitudeReferenceQuality::Provisional; break;
  case instruments::ReferenceQuality::Tracking: result.quality=AltitudeReferenceQuality::Tracking; break;
  case instruments::ReferenceQuality::Held: result.quality=AltitudeReferenceQuality::Held; break;
  }
  result.referencePressurePa=status.referencePa;
  result.referenceAgeNs=status.ageNs;
  result.referenceSamples=status.samples;
  if (status.referencePa)
  {
    auto const h=instruments::PressureAltitude(pressure->value,*status.referencePa);
    // Do not expose reference input accuracy as an estimate of pressure
    // altitude accuracy. Quality remains a separate heuristic.
    if (h>=-500 && h<=11000) result.automaticAltitude=Altitude{h,HeightDatum::Egm2008,{},0};
  }
  return result;
}

PressureStatus PressureRuntime::Status()
{
  PressureStatus result;
  auto const now = Refresh();
  if (!now) return result;
  Evaluate(MeasurementKind::Pressure,*now);
  if (!m_selected) return result;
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
