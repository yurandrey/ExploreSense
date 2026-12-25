#include "testing/testing.hpp"

#include "routing/mixed_route.hpp"
#include "routing/router_delegate.hpp"
#include "routing/ruler_router.hpp"

#include "geometry/mercator.hpp"

#include <limits>

namespace
{
using namespace routing;

MixedRouterComponents RulerFactory(RouterType mode)
{
  MixedRouterComponents result;
  if (mode == RouterType::Ruler)
    result.m_router = std::make_unique<RulerRouter>();
  return result;
}

UNIT_TEST(MixedRoute_RulerLegsStayIndependent)
{
  MixedRouteRequest request{42, {{0, 0}, {1, 0}, {1, 1}}, {RouterType::Ruler, RouterType::Ruler}};
  RouterDelegate delegate;
  auto const result = CalculateMixedRoute(request, RulerFactory, delegate);
  TEST_EQUAL(result.m_revision, 42, ());
  TEST(result.IsComplete(2), ());
  TEST_EQUAL(result.m_legs.size(), 2, ());
  TEST_EQUAL(result.m_requestedPoints.size(), 3, ());
  auto sequence = result.MakeFollowSequence(10);
  TEST(sequence, ());
  auto first = sequence->BeginLeg();
  TEST(first && first->m_leg.m_manual, ());
  TEST(!sequence->Advance(first->m_token), ());
  TEST(sequence->ConfirmManualArrival(first->m_token), ());
  TEST(sequence->Advance(first->m_token), ());
  auto const gaps = result.GetTransitionGapsM();
  TEST_EQUAL(gaps.size(), 1, ());
  TEST(gaps[0], ());
  TEST_ALMOST_EQUAL_ABS(*gaps[0], 0.0, 0.001, ());
  for (size_t i = 0; i < 2; ++i)
  {
    auto const & leg = result.m_legs[i];
    TEST(leg.m_route, ());
    TEST(leg.m_distanceM, ());
    TEST(!leg.m_timeSec, ());
    TEST(!leg.m_hasAltitudes, ());
    TEST_ALMOST_EQUAL_ABS(*leg.m_distanceM,
                          mercator::DistanceOnEarth(request.m_points[i], request.m_points[i + 1]), 0.01, ());
  }
}

UNIT_TEST(MixedRoute_BeyondFormerLegLimit)
{
  MixedRouteRequest request;
  for (size_t i = 0; i <= 257; ++i)
    request.m_points.emplace_back(static_cast<double>(i) / 1000.0, 0.0);
  request.m_modes.assign(257, RouterType::Ruler);
  TEST(request.IsValid(), ());
  RouterDelegate delegate;
  auto const result = CalculateMixedRoute(request, RulerFactory, delegate);
  TEST(result.IsComplete(257), ());
  auto sequence = result.MakeFollowSequence(10);
  TEST(sequence, ());
  TEST_EQUAL(sequence->GetLegCount(), 257, ());
}

UNIT_TEST(MixedRoute_FailedRoadLegDoesNotBecomeRuler)
{
  MixedRouteRequest request{1, {{0, 0}, {1, 0}, {1, 1}}, {RouterType::Pedestrian, RouterType::Ruler}};
  RouterDelegate delegate;
  auto const result = CalculateMixedRoute(request, RulerFactory, delegate);
  TEST(result.m_validRequest, ());
  TEST(!result.IsComplete(2), ());
  TEST(!result.MakeFollowSequence(10), ());
  TEST_EQUAL(result.m_legs.size(), 2, ());
  TEST(!result.m_legs[0].m_route, ());
  TEST(!result.m_legs[0].m_distanceM, ());
  TEST_EQUAL(result.m_legs[0].m_code, RouterResultCode::InternalError, ());
  TEST(result.m_legs[1].m_route, ());
  auto const gaps = result.GetTransitionGapsM();
  TEST_EQUAL(gaps.size(), 1, ());
  TEST(!gaps[0], ());
  TEST(!result.GetWalkingConnections()[0], ());
}

UNIT_TEST(MixedRoute_InvalidRequestsAndCancellation)
{
  RouterDelegate delegate;
  MixedRouteRequest request{2, {{0, 0}, {0, 0}}, {RouterType::Ruler}};
  TEST(!request.IsValid(), ());
  request.m_points[1] = {std::numeric_limits<double>::quiet_NaN(), 0};
  TEST(!request.IsValid(), ());
  request.m_points = {{-180, 0}, {180, 0}};
  TEST(!request.IsValid(), ());
  request.m_points = {{0, 0}, {1, 0}};
  request.m_modes[0] = RouterType::Count;
  TEST(!request.IsValid(), ());
  request.m_modes[0] = RouterType::Transit;
  TEST(!request.IsValid(), ());
  request.m_modes[0] = RouterType::Ruler;
  TEST(request.IsValid(), ());
  delegate.Cancel();
  auto const result = CalculateMixedRoute(request, RulerFactory, delegate);
  TEST(result.m_cancelled, ());
  TEST(result.m_legs.empty(), ());
  TEST(!result.IsComplete(1), ());
}
UNIT_TEST(MixedRoute_ModeSettingsAreIndependent)
{
  auto const car = GetMixedLegSettings(RouterType::Vehicle);
  auto const walk = GetMixedLegSettings(RouterType::Pedestrian);
  auto const bike = GetMixedLegSettings(RouterType::Bicycle);
  auto const transit = GetMixedLegSettings(RouterType::Transit);
  TEST(car.m_useDirectionForRouteBuilding, ());
  TEST(!walk.m_useDirectionForRouteBuilding, ());
  TEST(!walk.m_matchRoute, ());
  TEST(bike.m_matchRoute, ());
  TEST_EQUAL(walk.m_matchingThresholdM, 20.0, ());
  TEST_EQUAL(transit.m_matchingThresholdM, 40.0, ());
  TEST(!car.m_soundDirection && !walk.m_soundDirection && !bike.m_soundDirection &&
       !transit.m_soundDirection && !GetMixedLegSettings(RouterType::Ruler).m_soundDirection, ());
}

UNIT_TEST(MixedRoute_TransitionGapUsesActualGeometry)
{
  MixedRouteResult result;
  result.m_validRequest = true;
  MixedLegResult a, b;
  a.m_mode = RouterType::Vehicle;
  a.m_code = RouterResultCode::NoError;
  a.m_distanceM = 100.0;
  a.m_route = std::make_shared<Route>("a", std::vector<m2::PointD>{{0,0},{1,0}}, 1);
  b.m_mode = RouterType::Bicycle;
  b.m_code = RouterResultCode::NoError;
  b.m_distanceM = 100.0;
  b.m_route = std::make_shared<Route>("b", std::vector<m2::PointD>{{1.01,0},{2,0}}, 2);
  result.m_requestedPoints = {{0,0},{1,0},{2,0}};
  result.m_legs.push_back(a);
  result.m_legs.push_back(b);
  auto const gaps = result.GetTransitionGapsM();
  TEST_EQUAL(gaps.size(), 1, ());
  TEST(gaps[0], ());
  TEST_ALMOST_EQUAL_ABS(*gaps[0], mercator::DistanceOnEarth({1,0},{1.01,0}), 0.001, ());
  auto const connections = result.GetWalkingConnections();
  TEST_EQUAL(connections.size(), 1, ());
  TEST(connections[0], ());
  TEST_ALMOST_EQUAL_ABS(connections[0]->m_distanceM, *gaps[0], 0.001, ());
  TEST_ALMOST_EQUAL_ABS(connections[0]->m_timeSec, *gaps[0] / (5.0/3.6), 0.001, ());
  TEST(!MixedWalkingConnection::Required(9.999), ());
  TEST(!MixedWalkingConnection::Required(10.0), ());
  TEST(MixedWalkingConnection::Required(10.001), ());
  TEST(!MixedWalkingConnection::Required(std::numeric_limits<double>::quiet_NaN()), ());
  auto sequence = result.MakeFollowSequence(100);
  TEST(sequence, ());
  TEST_EQUAL(sequence->GetLegCount(), 3, ());
  auto car = sequence->BeginLeg();
  TEST(car && !car->m_leg.m_isConnection, ());
  TEST(sequence->Ready(car->m_token, RouterType::Vehicle, 1), ());
  TEST(sequence->Start(car->m_token, RouterType::Vehicle, 1), ());
  TEST(sequence->Arrive(car->m_token, RouterType::Vehicle, 1), ());
  TEST(sequence->Advance(car->m_token), ());
  auto walk = sequence->BeginLeg();
  TEST(walk && walk->m_leg.m_isConnection && walk->m_leg.m_manual, ());
  TEST_EQUAL(walk->m_leg.m_mode, RouterType::Pedestrian, ());
  TEST_EQUAL(walk->m_leg.m_sourceLeg, 0, ());
  TEST(sequence->ConfirmManualArrival(walk->m_token), ());
  TEST(sequence->Advance(walk->m_token), ());
  auto bike = sequence->BeginLeg();
  TEST(bike && !bike->m_leg.m_isConnection, ());
  TEST_EQUAL(bike->m_leg.m_sourceLeg, 1, ());
  result.m_cancelled = true;
  TEST(result.GetTransitionGapsM().empty(), ());
  TEST(result.GetWalkingConnections().empty(), ());
}
UNIT_TEST(MixedFollowSequence_ConfirmedTransitionsAndStaleEvents)
{
  using Phase = MixedFollowSequence::Phase;
  auto sequence = MixedFollowSequence::Create(12,
      {{RouterType::Vehicle, false}, {RouterType::Ruler, true}, {RouterType::Pedestrian, false}});
  TEST(sequence, ());
  auto car = sequence->BeginLeg();
  TEST(car, ());
  TEST(!sequence->Ready(car->m_token, RouterType::Bicycle, 1), ());
  TEST(sequence->Ready(car->m_token, RouterType::Vehicle, 1), ());
  TEST(sequence->Start(car->m_token, RouterType::Vehicle, 1), ());
  TEST(sequence->ReplaceRoute(car->m_token, RouterType::Vehicle, 1, 2), ());
  TEST(!sequence->Arrive(car->m_token, RouterType::Vehicle, 1), ());
  TEST(!sequence->Fail(car->m_token, RouterType::Vehicle, 1), ());
  TEST(sequence->Arrive(car->m_token, RouterType::Vehicle, 2), ());
  TEST(sequence->GetPhase() == Phase::AwaitingTransition, ());
  TEST(!sequence->BeginLeg(), ());
  TEST(sequence->Advance(car->m_token), ());
  auto ruler = sequence->BeginLeg();
  TEST(ruler && ruler->m_leg.m_manual, ());
  TEST(!sequence->ConfirmManualArrival(car->m_token), ());
  TEST(sequence->ConfirmManualArrival(ruler->m_token), ());
  TEST(!sequence->Advance(car->m_token), ());
  TEST(sequence->Advance(ruler->m_token), ());
  auto walk = sequence->BeginLeg();
  TEST(walk, ());
  TEST(sequence->Fail(walk->m_token, RouterType::Pedestrian), ());
  auto retry = sequence->BeginLeg();
  TEST(retry && retry->m_token.m_leg == walk->m_token.m_leg, ());
  TEST(!sequence->Ready(walk->m_token, RouterType::Pedestrian, 3), ());
  TEST(sequence->Ready(retry->m_token, RouterType::Pedestrian, 4), ());
  TEST(sequence->Start(retry->m_token, RouterType::Pedestrian, 4), ());
  TEST(sequence->Arrive(retry->m_token, RouterType::Pedestrian, 4), ());
  TEST(sequence->GetPhase() == Phase::Finished, ());
  TEST(!sequence->Advance(retry->m_token), ());
}
}  // namespace
