#include "workspace/resource_policy.hpp"

#include <algorithm>
#include <iterator>
#include <stdexcept>
#include <utility>

namespace workspace
{
ResourceScope::ResourceScope(bool global, Devices devices)
  : m_global(global), m_devices(std::move(devices))
{
  if (m_devices.size() > kMaxDevices)
    throw std::invalid_argument("Device limit");
}

bool ResourceScope::Wants(DeviceId const & device) const
{
  return m_global != m_devices.contains(device);
}

ResourceScope ResourceScope::SyncHere(DeviceId const & device) const
{
  auto copy = m_devices;
  if (m_global)
    copy.erase(device);
  else
    copy.insert(device);
  return ResourceScope(m_global, std::move(copy));
}

ResourceScope ResourceScope::RemoveHere(DeviceId const & device) const
{
  auto copy = m_devices;
  if (m_global)
    copy.insert(device);
  else
    copy.erase(device);
  return ResourceScope(m_global, std::move(copy));
}

ResourceScope ResourceScope::MergeDeviceAdditions(ResourceScope const & base,
                                                   std::vector<ResourceScope> const & branches)
{
  if (branches.empty())
    throw std::invalid_argument("No branches");
  auto combined = base.m_devices;
  for (auto const & branch : branches)
  {
    if (branch.m_global != base.m_global)
      throw std::invalid_argument("Scope mode conflict");
    auto const & superset = base.m_global ? base.m_devices : branch.m_devices;
    auto const & subset = base.m_global ? branch.m_devices : base.m_devices;
    if (!std::includes(superset.begin(), superset.end(), subset.begin(), subset.end()))
      throw std::invalid_argument("Destructive change");
    if (base.m_global)
    {
      Devices intersection;
      std::set_intersection(combined.begin(), combined.end(), branch.m_devices.begin(),
                            branch.m_devices.end(), std::inserter(intersection, intersection.end()));
      combined = std::move(intersection);
    }
    else
    {
      for (auto const & device : branch.m_devices)
      {
        combined.insert(device);
        if (combined.size() > kMaxDevices)
          throw std::invalid_argument("Device limit");
      }
    }
  }
  return ResourceScope(base.m_global, std::move(combined));
}

ResourceAction DecideResource(ReconcileInput const & input)
{
  using A = ResourceAction;
  using L = LocalState;
  auto const & evaluation = input.m_evaluation;
  if (!input.m_complete || evaluation.m_state != HistoryState::Ready ||
      !evaluation.m_hasHead || !evaluation.m_scope)
    return A::BlockedHistory;
  if (!input.m_supported || input.m_local == L::Unknown)
    return A::BlockedProvider;

  if (evaluation.m_scope->Wants(input.m_device))
  {
    switch (input.m_local)
    {
    case L::Installed:
    case L::Outdated:
    case L::Queued:
    case L::Active:
    case L::Applying: return A::None;
    case L::Failed:
      if (!input.m_retryAllowed)
        return A::WaitRetry;
      if (!input.m_network)
        return A::WaitNetwork;
      return input.m_space ? A::Retry : A::WaitSpace;
    case L::Missing:
      if (!input.m_network)
        return A::WaitNetwork;
      return input.m_space ? A::Download : A::WaitSpace;
    case L::Unknown: return A::BlockedProvider;
    }
    return A::BlockedProvider;
  }

  if (input.m_local != L::Missing && !input.m_removalAuthorized)
    return A::WaitRemovalAuthorization;
  switch (input.m_local)
  {
  case L::Missing: return A::None;
  case L::Applying: return A::WaitSafeRemoval;
  case L::Queued:
  case L::Active:
  case L::Failed: return input.m_safeRemoval ? A::Cancel : A::WaitSafeRemoval;
  case L::Installed:
  case L::Outdated: return input.m_safeRemoval ? A::Delete : A::WaitSafeRemoval;
  case L::Unknown: return A::BlockedProvider;
  }
  return A::BlockedProvider;
}
}  // namespace workspace
