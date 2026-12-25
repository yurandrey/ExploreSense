#include "routing/mixed_journey.hpp"

#include "geometry/mercator.hpp"
#include <cmath>

namespace routing
{
namespace
{
bool ValidPoint(m2::PointD const & p)
{
  return std::isfinite(p.x) && std::isfinite(p.y) && mercator::ValidX(p.x) && mercator::ValidY(p.y);
}
}

MixedJourney::MixedJourney(std::shared_ptr<MixedRouteResult const> result, MixedFollowSequence sequence)
  : m_result(std::move(result)), m_sequence(std::move(sequence)), m_connections(m_result->GetWalkingConnections())
{}

std::optional<MixedJourney> MixedJourney::Create(uint64_t session, std::shared_ptr<MixedRouteResult const> result)
{
  if (!result) return std::nullopt;
  auto sequence = result->MakeFollowSequence(session);
  if (!sequence) return std::nullopt;
  for (auto const & leg : result->m_legs)
    if (!leg.m_route || !leg.m_route->IsValid() || !leg.m_distanceM ||
        !std::isfinite(*leg.m_distanceM) || *leg.m_distanceM <= 0 ||
        (leg.m_timeSec && (!std::isfinite(*leg.m_timeSec) || *leg.m_timeSec < 0)) ||
        !ValidPoint(leg.m_route->GetPoly().Front()) || !ValidPoint(leg.m_route->GetPoly().Back()))
      return std::nullopt;
  return MixedJourney(std::move(result), std::move(*sequence));
}

MixedJourney::Step MixedJourney::GetStep() const
{
  auto const leg = m_sequence.GetLeg();
  auto const token = m_sequence.GetToken();
  if (leg.m_isConnection)
  {
    auto const & connection = m_connections.at(leg.m_sourceLeg).value();
    return {token, leg, connection.m_start, connection.m_finish, connection.m_distanceM, connection.m_timeSec, {}};
  }
  auto const & source = m_retryLeg ? *m_retryLeg : m_result->m_legs.at(leg.m_sourceLeg);
  return {token, leg, source.m_route->GetPoly().Front(), source.m_route->GetPoly().Back(),
          *source.m_distanceM, source.m_timeSec, source.m_route};
}

std::optional<MixedRouteRequest> MixedJourney::GetRemainingRequest() const
{
  auto remaining = m_sequence;
  if (remaining.GetPhase() == Phase::Finished || remaining.GetPhase() == Phase::Cancelled)
    return std::nullopt;
  if (remaining.GetPhase() == Phase::AwaitingTransition &&
      !remaining.Advance(remaining.GetToken()))
    return std::nullopt;
  auto const leg = remaining.GetLeg();
  MixedRouteRequest request;
  size_t source = leg.m_sourceLeg;
  if (leg.m_isConnection)
  {
    auto const & connector = m_connections.at(source);
    if (!connector) return std::nullopt;
    // Preserve unfinished straight walking as an explicit ruler leg on recovery.
    // The following road leg is recalculated from the actual connector endpoint.
    request.m_points = {connector->m_start, connector->m_finish};
    request.m_modes.push_back(RouterType::Ruler);
    ++source;
  }
  else
    request.m_points.push_back(m_result->m_requestedPoints.at(source));
  for (size_t i = source; i < m_result->m_legs.size(); ++i)
  {
    request.m_modes.push_back(m_result->m_legs[i].m_mode);
    request.m_points.push_back(m_result->m_requestedPoints[i+1]);
  }
  if (!request.IsValid()) return std::nullopt;
  return request;
}

std::optional<MixedJourney::Step> MixedJourney::Begin()
{
  if (!m_sequence.BeginLeg()) return std::nullopt;
  m_retryLeg.reset();
  return GetStep();
}

bool MixedJourney::Ready(Token token, RouterType mode, uint64_t id)
{
  return m_sequence.Ready(token, mode, id);
}

bool MixedJourney::ReadyRetry(Token token, MixedLegResult const & leg, uint64_t id)
{
  if (GetPhase() != Phase::Preparing || !(token == m_sequence.GetToken()) ||
      m_sequence.GetLeg().m_manual || leg.m_mode != m_sequence.GetLeg().m_mode ||
      (leg.m_code != RouterResultCode::NoError && leg.m_code != RouterResultCode::HasWarnings) ||
      !leg.m_route || !leg.m_route->IsValid() || !leg.m_distanceM ||
      !std::isfinite(*leg.m_distanceM) || *leg.m_distanceM <= 0 ||
      (leg.m_timeSec && (!std::isfinite(*leg.m_timeSec) || *leg.m_timeSec < 0)) ||
      !ValidPoint(leg.m_route->GetPoly().Front()) || !ValidPoint(leg.m_route->GetPoly().Back()))
    return false;
  auto replacement = leg;
  if (!m_sequence.Ready(token, leg.m_mode, id)) return false;
  m_retryLeg = std::move(replacement);
  return true;
}

bool MixedJourney::Start(Token token, RouterType mode, uint64_t id)
{
  return m_sequence.Start(token, mode, id);
}

bool MixedJourney::ReplaceRoute(Token token, RouterType mode, uint64_t oldId, uint64_t newId)
{
  return m_sequence.ReplaceRoute(token, mode, oldId, newId);
}

bool MixedJourney::Fail(Token token, RouterType mode, uint64_t id)
{
  return m_sequence.Fail(token, mode, id);
}

bool MixedJourney::ArriveRoad(Token token, RouterType mode, uint64_t id, m2::PointD const & actualEnd)
{
  if (GetPhase() != Phase::Following || !(token == m_sequence.GetToken()) ||
      mode != m_sequence.GetLeg().m_mode || id != GetActiveRouteId() || !ValidPoint(actualEnd))
    return false;
  size_t const source = m_sequence.GetLeg().m_sourceLeg;
  // Work transactionally on a copy: an invalid callback cannot change the upcoming steps.
  auto next = m_sequence;
  std::optional<MixedWalkingConnection> connection;
  if (source < m_connections.size())
  {
    auto const finish = m_result->m_legs[source+1].m_route->GetPoly().Front();
    double const d = mercator::DistanceOnEarth(actualEnd, finish);
    if (!std::isfinite(d)) return false;
    std::optional<MixedFollowSequence::Leg> step;
    if (MixedWalkingConnection::Required(d))
    {
      connection = MixedWalkingConnection{actualEnd, finish, d, d / MixedWalkingConnection::kSpeedMps};
      step = MixedFollowSequence::Leg{RouterType::Pedestrian, true, true, source};
    }
    if (!next.UpdateNextConnection(token, step)) return false;
  }
  if (!next.Arrive(token, mode, id)) return false;
  if (source < m_connections.size()) m_connections[source] = connection;
  m_sequence = std::move(next);
  return true;
}

std::optional<MixedJourney::DirectInfo> MixedJourney::GetDirectInfo(Token token, m2::PointD const & position,
                                                                   double accuracyM) const
{
  if (GetPhase() != Phase::Manual || !(token == m_sequence.GetToken()) ||
      !ValidPoint(position) || !std::isfinite(accuracyM) || accuracyM < 0)
    return std::nullopt;
  auto const target = GetStep().m_finish;
  double const d = mercator::DistanceOnEarth(position, target);
  if (!std::isfinite(d)) return std::nullopt;
  // Conservative provisional confirmation: actual distance plus reported uncertainty <= 30 m.
  // Poor accuracy cannot widen the arrival radius. The platform must supply a fresh real fix.
  DirectInfo info{d, std::nullopt, d + accuracyM <= 30.0};
  if (d <= accuracyM || d < 0.001) return info;
  constexpr double rad = 3.14159265358979323846 / 180.0;
  auto const a = mercator::ToLatLon(position), b = mercator::ToLatLon(target);
  double const delta = std::remainder(b.m_lon-a.m_lon, 360.0)*rad;
  double const p = a.m_lat*rad, q = b.m_lat*rad;
  double const y = std::sin(delta)*std::cos(q);
  double const x = std::cos(p)*std::sin(q)-std::sin(p)*std::cos(q)*std::cos(delta);
  if (std::hypot(x,y) > 1e-12)
    info.m_trueBearingDeg = std::fmod(std::atan2(y,x)/rad+360.0,360.0);
  return info;
}

bool MixedJourney::ConfirmDirectArrival(Token token, m2::PointD const & position, double accuracyM)
{
  auto const info = GetDirectInfo(token, position, accuracyM);
  return info && info->m_nearTarget && m_sequence.ConfirmManualArrival(token);
}
}  // namespace routing
