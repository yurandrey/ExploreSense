#pragma once

#include "routing/mixed_route.hpp"
#include "routing/router_delegate.hpp"

#include "base/thread.hpp"

#include <condition_variable>
#include <mutex>

namespace routing
{
/// A single owned worker, with only the latest request eligible for publication.
/// Polling snapshots avoid queued callbacks into destroyed UI or Framework objects.
class MixedRouteWorker final
{
public:
  enum class State { Idle, Running, Ready, Failed };

  struct Snapshot
  {
    uint64_t m_id = 0;
    State m_state = State::Idle;
    std::shared_ptr<MixedRouteResult const> m_result;
  };

  explicit MixedRouteWorker(MixedRouterFactory factory);
  ~MixedRouteWorker();

  MixedRouteWorker(MixedRouteWorker const &) = delete;
  MixedRouteWorker & operator=(MixedRouteWorker const &) = delete;

  // Returns nonzero generation on acceptance; newest submission replaces pending work.
  uint64_t Submit(MixedRouteRequest request, uint32_t timeoutSec = RouterDelegate::kNoTimeout);
  // Zero cancels all, otherwise only the matching generation.
  void Cancel(uint64_t id = 0);
  Snapshot GetSnapshot() const;

private:
  struct Job
  {
    uint64_t m_id;
    MixedRouteRequest m_request;
    uint32_t m_timeoutSec;
  };

  void Run();
  void CancelLocked();

  MixedRouterFactory const m_factory;
  mutable std::mutex m_mutex;
  std::condition_variable m_cv;
  bool m_exit = false;
  uint64_t m_nextId = 0;
  std::optional<Job> m_pending;
  std::shared_ptr<RouterDelegate> m_activeDelegate;
  Snapshot m_snapshot;
  // Last member: all synchronization state exists before the thread starts.
  threads::SimpleThread m_thread;
};
}  // namespace routing
