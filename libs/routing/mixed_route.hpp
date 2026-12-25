#include <limits>
#pragma once

#include "routing/absent_regions_finder.hpp"
#include "routing/mixed_follow_sequence.hpp"
#include "routing/router.hpp"
#include "routing/route.hpp"

#include <cstdint>
#include <functional>
#include <memory>
#include <optional>
#include <set>
#include <string>
#include <vector>

namespace routing
{
/// Independent router and optional offline missing-region finder.
struct MixedRouterComponents
{
  std::unique_ptr<IRouter> m_router;
  std::unique_ptr<AbsentRegionsFinder> m_finder;
};

struct MixedRouteRequest
{
  uint64_t m_revision = 0;
  std::vector<m2::PointD> m_points;
  std::vector<RouterType> m_modes;
  // Representation bound only: the JNI transition array has six elements per leg.
  static size_t constexpr kMaxLegs = static_cast<size_t>(std::numeric_limits<int32_t>::max()) / 6;
  bool IsValid() const;
};

struct MixedLegResult
{
  RouterType m_mode = RouterType::Count;
  RouterResultCode m_code = RouterResultCode::InternalError;
  std::shared_ptr<Route const> m_route;
  std::set<std::string> m_missingRegions;
  std::optional<double> m_distanceM;
  std::optional<double> m_timeSec;
  bool m_hasAltitudes = false;
};

struct MixedWalkingConnection
{
  m2::PointD m_start, m_finish;
  double m_distanceM, m_timeSec;
  // Strictly greater than 10 m; estimated walking speed 5 km/h.
  static double constexpr kThresholdM = 10.0;
  static double constexpr kSpeedMps = 5.0 / 3.6;
  static bool Required(double distanceM);
};

struct MixedRouteResult
{
  uint64_t m_revision = 0;
  bool m_validRequest = false;
  bool m_cancelled = false;
  std::vector<MixedLegResult> m_legs;
  std::vector<m2::PointD> m_requestedPoints;
  bool IsComplete(size_t expectedLegs) const;
  std::optional<MixedFollowSequence> MakeFollowSequence(uint64_t session) const;
  // Actual geometry endpoint gap at every boundary; unavailable if either leg failed.
  std::vector<std::optional<double>> GetTransitionGapsM() const;
  // Straight walking only between successful adjacent legs, never across failed legs.
  std::vector<std::optional<MixedWalkingConnection>> GetWalkingConnections() const;
};

RoutingSettings GetMixedLegSettings(RouterType mode);

using MixedRouterFactory = std::function<MixedRouterComponents(RouterType)>;

/// Synchronous worker primitive; caller owns cancellation, lifetime and UI dispatch.
/// Never installs routes into RoutingSession. Each leg retains separate native geometry.
/// The factory and underlying map data must outlive the call. Do not call on GUI thread.
MixedRouteResult CalculateMixedRoute(MixedRouteRequest const & request, MixedRouterFactory const & factory,
                                     RouterDelegate const & delegate);
}  // namespace routing
