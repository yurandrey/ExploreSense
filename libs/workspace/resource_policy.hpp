#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <optional>
#include <set>
#include <vector>

namespace workspace
{
// Opaque UUID bytes. No platform, serialization or provider dependency.
using DeviceId = std::array<std::uint8_t, 16>;

class ResourceScope
{
public:
  using Devices = std::set<DeviceId>;
  static constexpr std::size_t kMaxDevices = 4096;

  // Global scope stores exclusions; finite scope stores inclusions.
  explicit ResourceScope(bool global = false, Devices devices = {});
  bool IsGlobal() const { return m_global; }
  bool IsRemoved() const { return !m_global && m_devices.empty(); }
  Devices const & GetDevices() const { return m_devices; }
  bool Wants(DeviceId const & device) const;
  ResourceScope SyncHere(DeviceId const & device) const;
  ResourceScope RemoveHere(DeviceId const & device) const;
  bool operator==(ResourceScope const & other) const = default;

  // Set-level validation only. The history evaluator must separately prove
  // that branches are direct SYNC_HERE siblings on the same known parent.
  static ResourceScope MergeDeviceAdditions(ResourceScope const & base,
                                             std::vector<ResourceScope> const & branches);

private:
  bool m_global;
  Devices m_devices;
};

enum class HistoryState { Ready, Incomplete, Conflict };
enum class LocalState { Missing, Installed, Outdated, Queued, Active, Applying, Failed, Unknown };
enum class ResourceAction
{
  None, BlockedHistory, BlockedProvider, WaitNetwork, WaitSpace, WaitRetry,
  WaitRemovalAuthorization, WaitSafeRemoval, Download, Retry, Cancel, Delete
};

// A snapshot supplied by a validated history evaluator, not by an untrusted
// record. Empty history must never authorize an operation.
struct ResourceEvaluation
{
  HistoryState m_state = HistoryState::Incomplete;
  bool m_hasHead = false;
  std::optional<ResourceScope> m_scope;
};

struct ReconcileInput
{
  bool m_complete = false;
  ResourceEvaluation m_evaluation;
  DeviceId m_device{};
  bool m_supported = false;
  LocalState m_local = LocalState::Unknown;
  bool m_network = false;
  bool m_space = false;
  bool m_retryAllowed = false;
  // Must come from explicit, current, provider-validated removal evidence
  // and a device-local execution ledger, not merely from scope exclusion.
  bool m_removalAuthorized = false;
  bool m_safeRemoval = false;
};

// Pure advisory decision. The adapter must recheck binding, history,
// provider state and safety immediately before any side effect.
ResourceAction DecideResource(ReconcileInput const & input);
}  // namespace workspace
