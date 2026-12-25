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

UNIT_TEST(MixedRoute_FailedRoadLegDoesNotBecomeRuler)
{
  MixedRouteRequest request{1, {{0, 0}, {1, 0}, {1, 1}}, {RouterType::Pedestrian, RouterType::Ruler}};
  RouterDelegate delegate;
  auto const result = CalculateMixedRoute(request, RulerFactory, delegate);
  TEST(result.m_validRequest, ());
  TEST(!result.IsComplete(2), ());
  TEST_EQUAL(result.m_legs.size(), 2, ());
  TEST(!result.m_legs[0].m_route, ());
  TEST(!result.m_legs[0].m_distanceM, ());
  TEST_EQUAL(result.m_legs[0].m_code, RouterResultCode::InternalError, ());
  TEST(result.m_legs[1].m_route, ());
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
  request.m_modes[0] = RouterType::Ruler;
  TEST(request.IsValid(), ());
  delegate.Cancel();
  auto const result = CalculateMixedRoute(request, RulerFactory, delegate);
  TEST(result.m_cancelled, ());
  TEST(result.m_legs.empty(), ());
  TEST(!result.IsComplete(1), ());
}
}  // namespace
