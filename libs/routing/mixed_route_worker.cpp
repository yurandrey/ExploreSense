#include "routing/mixed_route_worker.hpp"

#include "base/exception.hpp"
#include "base/logging.hpp"

#include <atomic>
#include <exception>
#include <limits>
#include <utility>

namespace routing
{
namespace
{
// Generation tokens must not repeat even when the owner destroys and recreates its worker.
std::atomic<uint64_t> g_mixedGeneration{0};

uint64_t NextMixedGeneration()
{
  uint64_t current = g_mixedGeneration.load(std::memory_order_relaxed);
  while (current < static_cast<uint64_t>(std::numeric_limits<int64_t>::max()))
    if (g_mixedGeneration.compare_exchange_weak(current, current + 1, std::memory_order_relaxed))
      return current + 1;
  return 0;
}
}  // namespace

MixedRouteWorker::MixedRouteWorker(MixedRouterFactory factory)
  : m_factory(std::move(factory))
  , m_thread([this] { Run(); })
{}

MixedRouteWorker::~MixedRouteWorker()
{
  {
    std::lock_guard lock(m_mutex);
    m_exit = true;
    CancelLocked();
  }
  m_cv.notify_one();
  m_thread.join();
}

void MixedRouteWorker::CancelLocked()
{
  if (m_activeDelegate)
    m_activeDelegate->Cancel();
  m_pending.reset();
  m_snapshot = {};
}

uint64_t MixedRouteWorker::Submit(MixedRouteRequest request, uint32_t timeoutSec)
{
  if (!m_factory || !request.IsValid())
    return 0;
  std::lock_guard lock(m_mutex);
  if (m_exit)
    return 0;
  uint64_t const id = NextMixedGeneration();
  if (id == 0)
    return 0;
  CancelLocked();
  m_pending.emplace(Job{id, std::move(request), timeoutSec});
  m_snapshot = {id, State::Running, nullptr};
  m_cv.notify_one();
  return id;
}

void MixedRouteWorker::Cancel(uint64_t id)
{
  std::lock_guard lock(m_mutex);
  if (id == 0 || m_snapshot.m_id == id)
    CancelLocked();
}

MixedRouteWorker::Snapshot MixedRouteWorker::GetSnapshot() const
{
  std::lock_guard lock(m_mutex);
  return m_snapshot;
}

void MixedRouteWorker::Run()
{
  for (;;)
  {
    std::optional<Job> job;
    std::shared_ptr<RouterDelegate> delegate;
    {
      std::unique_lock lock(m_mutex);
      m_cv.wait(lock, [this] { return m_exit || m_pending.has_value(); });
      if (m_exit)
        return;
      job = std::move(m_pending);
      m_pending.reset();
      delegate = std::make_shared<RouterDelegate>();
      m_activeDelegate = delegate;
    }

    std::shared_ptr<MixedRouteResult const> result;
    try
    {
      delegate->SetTimeout(job->m_timeoutSec);
      result = std::make_shared<MixedRouteResult>(CalculateMixedRoute(job->m_request, m_factory, *delegate));
    }
    catch (RootException const & e)
    {
      LOG(LWARNING, ("Mixed route worker:", e.Msg()));
    }
    catch (std::exception const & e)
    {
      LOG(LWARNING, ("Mixed route worker:", e.what()));
    }
    {
      std::lock_guard lock(m_mutex);
      m_activeDelegate.reset();
      if (!m_exit && m_snapshot.m_id == job->m_id)
      {
        // Explicit cancellation/replacement clears the ID, so no old result can be published.
        // A timeout on the current job may publish a cancelled result for diagnostics.
        m_snapshot.m_state = result ? State::Ready : State::Failed;
        m_snapshot.m_result = std::move(result);
      }
    }
  }
}
}  // namespace routing
