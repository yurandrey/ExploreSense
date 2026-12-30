#include "workspace/resource_policy.hpp"

#include <array>
#include <cstdlib>
#include <iostream>
#include <stdexcept>
#include <utility>

namespace
{
using namespace workspace;
using A = ResourceAction;
using L = LocalState;
std::size_t g_checks = 0;

void Check(bool condition, char const * message)
{
  ++g_checks;
  if (!condition)
  {
    std::cerr << "Workspace policy check failed: " << message << '\n';
    std::exit(1);
  }
}

template <typename F> void Reject(F && f)
{
  try
  {
    f();
  }
  catch (std::invalid_argument const &)
  {
    Check(true, "Rejected invalid scope");
    return;
  }
  Check(false, "Invalid scope accepted");
}

DeviceId Device(std::size_t value)
{
  DeviceId id{};
  id[14] = static_cast<std::uint8_t>(value >> 8);
  id[15] = static_cast<std::uint8_t>(value & 255);
  return id;
}

void TestScopes()
{
  auto const a = Device(1), b = Device(2), c = Device(3);
  ResourceScope const removed, all(true);
  Check(removed.IsRemoved() && !removed.Wants(a), "Empty finite");
  Check(all.IsGlobal() && all.Wants(c), "Global includes future devices");
  auto const excluded = all.RemoveHere(b);
  Check(!excluded.Wants(b) && excluded.Wants(c), "Global exclusion");
  Check(excluded.SyncHere(b) == all, "Global re-add");
  auto const local = removed.SyncHere(a);
  Check(local.Wants(a) && !local.Wants(b), "Finite membership");
  Check(local.RemoveHere(a) == removed, "Finite removal");
  Check(local.SyncHere(a) == local && excluded.RemoveHere(b) == excluded, "Idempotent");
  Check(ResourceScope::MergeDeviceAdditions(removed, {local, removed.SyncHere(b)}) ==
        ResourceScope(false, {a, b}), "Concurrent first downloads");
  auto const base = all.RemoveHere(a).RemoveHere(b);
  Check(ResourceScope::MergeDeviceAdditions(base, {base.SyncHere(a), base.SyncHere(b)}) == all,
        "Concurrent global re-additions");
  Check(ResourceScope::MergeDeviceAdditions(local, {local.SyncHere(b), local.SyncHere(c)}) ==
        ResourceScope::MergeDeviceAdditions(local, {local.SyncHere(c), local.SyncHere(b)}),
        "Merge order independence");
  Reject([&] { ResourceScope::MergeDeviceAdditions(local, {}); });
  Reject([&] { ResourceScope::MergeDeviceAdditions(local, {removed}); });
  Reject([&] { ResourceScope::MergeDeviceAdditions(all, {excluded}); });
  Reject([&] { ResourceScope::MergeDeviceAdditions(local, {all}); });

  ResourceScope::Devices devices;
  for (std::size_t i = 1; i <= ResourceScope::kMaxDevices; ++i)
    devices.insert(Device(i));
  ResourceScope const full(false, devices);
  Check(full.GetDevices().size() == ResourceScope::kMaxDevices, "Exact device limit");
  Check(full.SyncHere(a) == full, "No growth at limit");
  auto const extra = Device(ResourceScope::kMaxDevices + 1);
  Reject([&] { full.SyncHere(extra); });
  Reject([&] { ResourceScope(true, devices).RemoveHere(extra); });
  Reject([&] { ResourceScope::MergeDeviceAdditions(removed, {full, removed.SyncHere(extra)}); });
  devices.insert(extra);
  Reject([&] { ResourceScope(false, devices); });
}

void TestDecisions()
{
  std::array const states{L::Missing, L::Installed, L::Outdated, L::Queued, L::Active,
                         L::Applying, L::Failed, L::Unknown};
  // Java policy truth table, including states with no pending update.
  for (auto const history : {HistoryState::Ready, HistoryState::Incomplete, HistoryState::Conflict})
    for (auto const local : states)
      for (unsigned flags = 0; flags < 512; ++flags)
      {
        auto bit = [flags](unsigned n) { return (flags & (1u << n)) != 0; };
        ReconcileInput in;
        in.m_complete = bit(0);
        in.m_evaluation = {history, bit(1), ResourceScope(bit(2))};
        in.m_supported = bit(3);
        in.m_network = bit(4);
        in.m_space = bit(5);
        in.m_retryAllowed = bit(6);
        in.m_removalAuthorized = bit(7);
        in.m_safeRemoval = bit(8);
        in.m_local = local;
        A expected = A::None;
        if (!bit(0) || history != HistoryState::Ready || !bit(1))
          expected = A::BlockedHistory;
        else if (!bit(3) || local == L::Unknown)
          expected = A::BlockedProvider;
        else if (bit(2))
        {
          if (local == L::Failed && !bit(6))
            expected = A::WaitRetry;
          else if (local == L::Missing || local == L::Failed)
            expected = !bit(4) ? A::WaitNetwork : !bit(5) ? A::WaitSpace :
                       local == L::Missing ? A::Download : A::Retry;
        }
        else if (local != L::Missing)
        {
          if (!bit(7))
            expected = A::WaitRemovalAuthorization;
          else if (!bit(8) || local == L::Applying)
            expected = A::WaitSafeRemoval;
          else
            expected = local == L::Installed || local == L::Outdated ? A::Delete : A::Cancel;
        }
        Check(DecideResource(in) == expected, "Exhaustive decision table");
      }
  ReconcileInput in;
  in.m_complete = true;
  in.m_evaluation = {HistoryState::Ready, true, std::nullopt};
  Check(DecideResource(in) == A::BlockedHistory, "Missing evaluated scope");
  in.m_evaluation.m_scope = ResourceScope(true, {Device(2)});
  in.m_device = Device(2);
  in.m_supported = true;
  in.m_local = L::Installed;
  in.m_safeRemoval = true;
  Check(DecideResource(in) == A::WaitRemovalAuthorization, "Exclusion alone is not consent");
  in.m_device = Device(3);
  Check(DecideResource(in) == A::None, "Other devices unaffected");
}
}  // namespace

int main()
{
  TestScopes();
  TestDecisions();
  std::cout << g_checks << " workspace policy checks passed\n";
}
