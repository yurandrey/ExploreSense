#include "routing/mixed_route.hpp"

#include "routing/checkpoints.hpp"
#include "routing/router_delegate.hpp"
#include "routing/routing_settings.hpp"
#include "base/assert.hpp"

#include "geometry/mercator.hpp"

#include "base/exception.hpp"
#include "base/logging.hpp"

#include <cmath>
#include <exception>

namespace routing
{
RoutingSettings GetMixedLegSettings(RouterType mode)
{
  VehicleType vehicle = VehicleType::Count;
  switch (mode)
  {
  case RouterType::Vehicle: vehicle = VehicleType::Car; break;
  case RouterType::Pedestrian: vehicle = VehicleType::Pedestrian; break;
  case RouterType::Bicycle: vehicle = VehicleType::Bicycle; break;
  case RouterType::Transit:
  case RouterType::Ruler: vehicle = VehicleType::Transit; break;
  default: CHECK(false, ("Invalid mixed routing mode", mode));
  }
  auto settings = GetRoutingSettings(vehicle);
  // ExploreSense provides visual guidance only.
  settings.m_soundDirection = false;
  return settings;
}

bool MixedRouteRequest::IsValid() const
{
  if (m_modes.empty() || m_modes.size() > kMaxLegs || m_points.size() != m_modes.size() + 1)
    return false;
  for (auto const & p : m_points)
  {
    if (!std::isfinite(p.x) || !std::isfinite(p.y) || !mercator::ValidX(p.x) || !mercator::ValidY(p.y))
      return false;
  }
  for (size_t i = 0; i < m_modes.size(); ++i)
  {
    switch (m_modes[i])
    {
    case RouterType::Vehicle:
    case RouterType::Pedestrian:
    case RouterType::Bicycle:
    case RouterType::Transit:
    case RouterType::Ruler: break;
    default: return false;
    }
    // Reject coincident points, including opposite representations of the antimeridian.
    if (!(mercator::DistanceOnEarth(m_points[i], m_points[i + 1]) > 0.001))
      return false;
  }
  return true;
}

bool MixedRouteResult::IsComplete(size_t expectedLegs) const
{
  if (!m_validRequest || m_cancelled || expectedLegs == 0 || m_legs.size() != expectedLegs)
    return false;
  for (auto const & leg : m_legs)
    if ((leg.m_code != RouterResultCode::NoError && leg.m_code != RouterResultCode::HasWarnings) ||
        !leg.m_route || !leg.m_distanceM)
      return false;
  return true;
}

std::optional<MixedFollowSequence> MixedRouteResult::MakeFollowSequence(uint64_t session) const
{
  if (m_requestedPoints.size() < 2 || !IsComplete(m_requestedPoints.size()-1))
    return std::nullopt;
  std::vector<MixedFollowSequence::Leg> legs;
  auto const connections = GetWalkingConnections();
  for (size_t i = 0; i < m_legs.size(); ++i)
  {
    auto const & leg = m_legs[i];
    switch (leg.m_mode)
    {
    case RouterType::Vehicle:
    case RouterType::Pedestrian:
    case RouterType::Bicycle: legs.push_back({leg.m_mode, false, false, i}); break;
    case RouterType::Transit:
    case RouterType::Ruler: legs.push_back({leg.m_mode, true, false, i}); break;
    default: return std::nullopt;
    }
    if (i < connections.size() && connections[i])
      legs.push_back({RouterType::Pedestrian, true, true, i});
  }
  return MixedFollowSequence::Create(session, std::move(legs));
}

std::vector<std::optional<double>> MixedRouteResult::GetTransitionGapsM() const
{
  std::vector<std::optional<double>> gaps;
  if (!m_validRequest || m_cancelled || m_legs.size() < 2)
    return gaps;
  gaps.reserve(m_legs.size()-1);
  for (size_t i = 1; i < m_legs.size(); ++i)
  {
    auto const & a = m_legs[i-1].m_route;
    auto const & b = m_legs[i].m_route;
    std::optional<double> gap;
    if (a && b && a->IsValid() && b->IsValid())
    {
      double const distance = mercator::DistanceOnEarth(a->GetPoly().Back(), b->GetPoly().Front());
      if (std::isfinite(distance) && distance >= 0)
        gap = distance;
    }
    gaps.push_back(gap);
  }
  return gaps;
}

bool MixedWalkingConnection::Required(double distanceM)
{
  return std::isfinite(distanceM) && distanceM > kThresholdM;
}

std::vector<std::optional<MixedWalkingConnection>> MixedRouteResult::GetWalkingConnections() const
{
  auto const gaps = GetTransitionGapsM();
  std::vector<std::optional<MixedWalkingConnection>> result(gaps.size());
  for (size_t i = 0; i < gaps.size(); ++i)
  {
    if (!gaps[i] || !MixedWalkingConnection::Required(*gaps[i]))
      continue;
    result[i] = MixedWalkingConnection{m_legs[i].m_route->GetPoly().Back(),
        m_legs[i+1].m_route->GetPoly().Front(), *gaps[i], *gaps[i] / MixedWalkingConnection::kSpeedMps};
  }
  return result;
}

MixedRouteResult CalculateMixedRoute(MixedRouteRequest const & request, MixedRouterFactory const & factory,
                                     RouterDelegate const & delegate)
{
  MixedRouteResult result;
  result.m_revision = request.m_revision;
  result.m_validRequest = request.IsValid() && static_cast<bool>(factory);
  if (!result.m_validRequest)
    return result;

  result.m_requestedPoints = request.m_points;
  result.m_legs.reserve(request.m_modes.size());
  for (size_t i = 0; i < request.m_modes.size(); ++i)
  {
    if (delegate.IsCancelled())
    {
      result.m_cancelled = true;
      break;
    }
    MixedLegResult leg;
    leg.m_mode = request.m_modes[i];
    try
    {
      auto components = factory(leg.m_mode);
      if (components.m_router && (leg.m_mode == RouterType::Ruler || components.m_finder))
      {
        Checkpoints const checkpoints(request.m_points[i], request.m_points[i + 1]);
        auto route = std::make_shared<Route>(components.m_router->GetName(), i + 1);
        route->SetRoutingSettings(GetMixedLegSettings(leg.m_mode));
        leg.m_code = RouterResultCode::NoError;
        if (components.m_finder)
          leg.m_code = components.m_finder->GenerateAbsentRegions(checkpoints, delegate);
        if (leg.m_code == RouterResultCode::NoError && !delegate.IsCancelled())
          leg.m_code = components.m_router->CalculateRoute(checkpoints, m2::PointD::Zero(),
                                                           false /* adjustToPrevRoute */, delegate, *route);
        // GetAbsentRegions joins the finder thread; do this before destroying the components.
        if (components.m_finder)
          leg.m_missingRegions = components.m_finder->GetAbsentRegions();
        if (delegate.IsCancelled() || leg.m_code == RouterResultCode::Cancelled)
          leg.m_code = RouterResultCode::Cancelled;
        else if (!leg.m_missingRegions.empty())
          leg.m_code = RouterResultCode::NeedMoreMaps;
        else if (leg.m_code == RouterResultCode::NoError || leg.m_code == RouterResultCode::HasWarnings)
        {
          double const distance = route->GetTotalDistanceMeters();
          double const time = route->GetTotalTimeSec();
          if (!route->IsValid() || !std::isfinite(distance) || distance <= 0 ||
              (leg.m_mode != RouterType::Ruler && (!std::isfinite(time) || time < 0)))
            leg.m_code = RouterResultCode::InternalError;
          else
          {
            leg.m_distanceM = distance;
            if (leg.m_mode != RouterType::Ruler)
              leg.m_timeSec = time;
            // Ruler uses synthetic zero altitudes; they are not terrain observations.
            leg.m_hasAltitudes = leg.m_mode != RouterType::Ruler && route->HaveAltitudes();
            leg.m_route = std::move(route);
          }
        }
      }
    }
    catch (RootException const & e)
    {
      LOG(LWARNING, ("Mixed route leg failed:", i, e.Msg()));
      leg.m_code = RouterResultCode::InternalError;
    }
    catch (std::exception const & e)
    {
      LOG(LWARNING, ("Mixed route leg failed:", i, e.what()));
      leg.m_code = RouterResultCode::InternalError;
    }
    if (delegate.IsCancelled() || leg.m_code == RouterResultCode::Cancelled)
    {
      result.m_cancelled = true;
      break;
    }
    result.m_legs.push_back(std::move(leg));
  }
  // An owner must still discard results whose revision no longer matches.
  if (delegate.IsCancelled())
    result.m_cancelled = true;
  return result;
}
}  // namespace routing
