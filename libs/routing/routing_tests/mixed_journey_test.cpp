#include "testing/testing.hpp"
#include "routing/mixed_journey.hpp"
#include "geometry/mercator.hpp"
#include <limits>

namespace
{
using namespace routing;

std::shared_ptr<MixedRouteResult> JourneyResult(double gapDegrees)
{
  auto result = std::make_shared<MixedRouteResult>();
  result->m_validRequest = true;
  result->m_requestedPoints = {{0,0},{1,0},{2,0}};
  for (size_t i = 0; i < 2; ++i)
  {
    MixedLegResult leg;
    leg.m_mode = i == 0 ? RouterType::Vehicle : RouterType::Bicycle;
    leg.m_code = RouterResultCode::NoError;
    std::vector<m2::PointD> points = i == 0 ? std::vector<m2::PointD>{{0,0},{1,0}} :
        std::vector<m2::PointD>{{1+gapDegrees,0},{2,0}};
    leg.m_route = std::make_shared<Route>("test", points, i+1);
    leg.m_distanceM = leg.m_route->GetTotalDistanceMeters();
    leg.m_timeSec = 60;
    result->m_legs.push_back(std::move(leg));
  }
  return result;
}

UNIT_TEST(MixedJourney_RerouteCreatesConnectorAndDirectArrivalIsExplicit)
{
  auto result = JourneyResult(0);
  auto journey = MixedJourney::Create(1,result);
  TEST(journey, ());
  TEST_EQUAL(journey->GetStepCount(), 2, ());
  auto car = journey->Begin();
  TEST(car && car->m_route, ());
  TEST(journey->Ready(car->m_token, RouterType::Vehicle, 10), ());
  TEST(journey->Start(car->m_token, RouterType::Vehicle, 10), ());
  TEST(journey->ReplaceRoute(car->m_token, RouterType::Vehicle, 10, 11), ());
  TEST(!journey->ArriveRoad(car->m_token, RouterType::Vehicle, 10, {0.999,0}), ());
  TEST_EQUAL(journey->GetStepCount(), 2, ());
  TEST(journey->ArriveRoad(car->m_token, RouterType::Vehicle, 11, {0.999,0}), ());
  TEST_EQUAL(journey->GetStepCount(), 3, ());
  TEST(journey->Advance(car->m_token), ());
  auto walk = journey->Begin();
  TEST(walk && walk->m_leg.m_isConnection && !walk->m_route, ());
  TEST_EQUAL(walk->m_start, m2::PointD(0.999,0), ());
  TEST_EQUAL(walk->m_finish, m2::PointD(1,0), ());
  auto info = journey->GetDirectInfo(walk->m_token, walk->m_start, 5);
  TEST(info && info->m_trueBearingDeg && !info->m_nearTarget, ());
  TEST_ALMOST_EQUAL_ABS(*info->m_trueBearingDeg, 90.0, 0.001, ());
  TEST(!journey->ConfirmDirectArrival(walk->m_token, walk->m_start, 5), ());
  TEST(!journey->ConfirmDirectArrival(walk->m_token, walk->m_finish, 31), ());
  TEST(!journey->ConfirmDirectArrival(car->m_token, walk->m_finish, 1), ());
  TEST(journey->ConfirmDirectArrival(walk->m_token, walk->m_finish, 1), ());
  TEST(journey->Advance(walk->m_token), ());
  auto bike = journey->Begin();
  TEST(bike && bike->m_leg.m_sourceLeg == 1 && bike->m_route, ());
  TEST_EQUAL(result->m_legs.size(), 2, ());
}

UNIT_TEST(MixedJourney_RerouteRemovesUnneededConnector)
{
  auto result = JourneyResult(0.001);
  auto journey = MixedJourney::Create(2,result);
  TEST(journey, ());
  TEST_EQUAL(journey->GetStepCount(), 3, ());
  auto car = journey->Begin();
  TEST(car, ());
  TEST(journey->Ready(car->m_token, RouterType::Vehicle, 1), ());
  TEST(journey->Start(car->m_token, RouterType::Vehicle, 1), ());
  TEST(journey->ArriveRoad(car->m_token, RouterType::Vehicle, 1, {1.001,0}), ());
  TEST_EQUAL(journey->GetStepCount(), 2, ());
  TEST(journey->Advance(car->m_token), ());
  TEST(journey->Begin()->m_leg.m_mode == RouterType::Bicycle, ());
}

UNIT_TEST(MixedJourney_RejectsIncompleteResult)
{
  auto result = JourneyResult(0);
  result->m_legs.back().m_route.reset();
  TEST(!MixedJourney::Create(3,result), ());
  TEST(!MixedJourney::Create(3,{}), ());
}
UNIT_TEST(MixedJourney_RetryUsesNewGeometryAndKeepsFollowingLeg)
{
  auto result = JourneyResult(0);
  auto journey = MixedJourney::Create(4,result);
  TEST(journey, ());
  auto first = journey->Begin();
  TEST(first, ());
  TEST(journey->Ready(first->m_token, RouterType::Vehicle, 1), ());
  TEST(journey->Start(first->m_token, RouterType::Vehicle, 1), ());
  TEST(journey->Fail(first->m_token, RouterType::Vehicle, 1), ());
  auto retry = journey->Begin();
  TEST(retry, ());
  MixedLegResult replacement = result->m_legs.front();
  replacement.m_route = std::make_shared<Route>("test", std::vector<m2::PointD>{{0.5,0},{1,0}}, 1);
  replacement.m_distanceM = replacement.m_route->GetTotalDistanceMeters();
  TEST(!journey->ReadyRetry(first->m_token,replacement,2), ());
  TEST(journey->ReadyRetry(retry->m_token,replacement,2), ());
  TEST_EQUAL(journey->GetStep().m_start, m2::PointD(0.5,0), ());
  TEST_EQUAL(result->m_legs.front().m_route->GetPoly().Front(), m2::PointD(0,0), ());
  TEST(journey->Start(retry->m_token, RouterType::Vehicle, 2), ());
  TEST(journey->ArriveRoad(retry->m_token,RouterType::Vehicle,2,{1,0}), ());
  TEST(journey->Advance(retry->m_token), ());
  auto next = journey->Begin();
  TEST(next && next->m_leg.m_mode == RouterType::Bicycle, ());
  TEST_EQUAL(next->m_finish, m2::PointD(2,0), ());
}
UNIT_TEST(MixedJourney_RecoveryPreservesPendingConnectorAndExcludesCompletedRoad)
{
  auto journey = MixedJourney::Create(5, JourneyResult(0.001));
  TEST(journey, ());
  auto car = journey->Begin();
  TEST(car, ());
  auto initial = journey->GetRemainingRequest();
  TEST(initial && initial->m_modes.size() == 2, ());
  TEST(journey->Ready(car->m_token, RouterType::Vehicle, 1), ());
  TEST(journey->Start(car->m_token, RouterType::Vehicle, 1), ());
  TEST(journey->ArriveRoad(car->m_token, RouterType::Vehicle, 1, {1,0}), ());
  auto pending = journey->GetRemainingRequest();
  TEST(pending && pending->m_modes.size() == 2, ());
  TEST(pending->m_modes[0] == RouterType::Ruler, ());
  TEST(pending->m_modes[1] == RouterType::Bicycle, ());
  TEST_EQUAL(pending->m_points[1], m2::PointD(1.001,0), ());
  TEST(journey->Advance(car->m_token), ());
  auto walk = journey->Begin();
  TEST(walk && walk->m_leg.m_isConnection, ());
  TEST(journey->ConfirmDirectArrival(walk->m_token, walk->m_finish, 1), ());
  auto rest = journey->GetRemainingRequest();
  TEST(rest && rest->m_modes.size() == 1, ());
  TEST(rest->m_modes.front() == RouterType::Bicycle, ());
  TEST(journey->Advance(walk->m_token), ());
  auto bike = journey->Begin();
  TEST(bike, ());
  TEST(journey->Ready(bike->m_token, RouterType::Bicycle, 2), ());
  TEST(journey->Start(bike->m_token, RouterType::Bicycle, 2), ());
  TEST(journey->ArriveRoad(bike->m_token, RouterType::Bicycle, 2, {2,0}), ());
  TEST(!journey->GetRemainingRequest(), ());
}
}  // namespace
