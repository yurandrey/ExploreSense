#pragma once

#include "routing/mixed_route.hpp"

namespace routing
{
/// Owns the entire immutable calculated itinerary independently of active RoutingSession.
/// All calls are on the owner thread. A token identifies an attempt, not a waypoint index.
class MixedJourney
{
public:
  using Token = MixedFollowSequence::Token;
  using Phase = MixedFollowSequence::Phase;
  struct Step
  {
    Token m_token;
    MixedFollowSequence::Leg m_leg;
    m2::PointD m_start, m_finish;
    double m_distanceM;
    std::optional<double> m_timeSec;
    // Null for a generated straight walking connector.
    std::shared_ptr<Route const> m_route;
  };
  struct DirectInfo
  {
    double m_distanceM;
    std::optional<double> m_trueBearingDeg;
    bool m_nearTarget;
  };

  static std::optional<MixedJourney> Create(uint64_t session, std::shared_ptr<MixedRouteResult const> result);
  Phase GetPhase() const { return m_sequence.GetPhase(); }
  size_t GetStepCount() const { return m_sequence.GetLegCount(); }
  uint64_t GetActiveRouteId() const { return m_sequence.GetActiveRouteId(); }
  uint64_t GetId() const { return m_sequence.GetToken().m_session; }
  Step GetStep() const;
  // Replanning checkpoint, not serialized active routing state. No live location history.
  std::optional<MixedRouteRequest> GetRemainingRequest() const;
  m2::PointD GetOriginalRoadTarget() const
  {
    return m_result->m_legs.at(m_sequence.GetLeg().m_sourceLeg).m_route->GetPoly().Back();
  }
  std::optional<Step> Begin();
  bool Ready(Token token, RouterType mode, uint64_t routeId);
  bool ReadyRetry(Token token, MixedLegResult const & leg, uint64_t routeId);
  bool Start(Token token, RouterType mode, uint64_t routeId);
  bool ReplaceRoute(Token token, RouterType mode, uint64_t oldId, uint64_t newId);
  bool Fail(Token token, RouterType mode, uint64_t routeId);
  bool ArriveRoad(Token token, RouterType mode, uint64_t routeId, m2::PointD const & actualEnd);
  std::optional<DirectInfo> GetDirectInfo(Token token, m2::PointD const & position, double accuracyM) const;
  // A direct step never completes from a location update alone; explicit confirmation is required.
  bool ConfirmDirectArrival(Token token, m2::PointD const & position, double accuracyM);
  bool Advance(Token token)
  {
    if (!m_sequence.Advance(token)) return false;
    m_retryLeg.reset();
    return true;
  }
  bool Cancel() { return m_sequence.Cancel(); }

private:
  MixedJourney(std::shared_ptr<MixedRouteResult const> result, MixedFollowSequence sequence);
  std::shared_ptr<MixedRouteResult const> m_result;
  MixedFollowSequence m_sequence;
  std::vector<std::optional<MixedWalkingConnection>> m_connections;
  std::optional<MixedLegResult> m_retryLeg;
};
}  // namespace routing
