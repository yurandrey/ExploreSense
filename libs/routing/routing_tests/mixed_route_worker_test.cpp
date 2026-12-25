#include "testing/testing.hpp"

#include "routing/mixed_route_worker.hpp"
#include "routing/ruler_router.hpp"

#include <chrono>
#include <condition_variable>
#include <mutex>

namespace
{
using namespace routing;

MixedRouteWorker::Snapshot WaitForMixed(MixedRouteWorker const & worker, uint64_t id)
{
  auto const until = std::chrono::steady_clock::now() + std::chrono::seconds(10);
  do
  {
    auto snapshot = worker.GetSnapshot();
    if (snapshot.m_id != id || snapshot.m_state != MixedRouteWorker::State::Running)
      return snapshot;
    threads::Sleep(10);
  } while (std::chrono::steady_clock::now() < until);
  return worker.GetSnapshot();
}

UNIT_TEST(MixedWorker_ReplacesGenerationAndDiscardsOldResult)
{
  std::mutex mutex;
  std::condition_variable cv;
  bool entered = false, release = false;
  MixedRouteWorker worker([&](RouterType mode)
  {
    {
      std::unique_lock lock(mutex);
      entered = true;
      cv.notify_all();
      cv.wait_for(lock, std::chrono::seconds(10), [&] { return release; });
    }
    MixedRouterComponents components;
    if (mode == RouterType::Ruler)
      components.m_router = std::make_unique<RulerRouter>();
    return components;
  });
  MixedRouteRequest first{100, {{0, 0}, {1, 0}}, {RouterType::Ruler}};
  MixedRouteRequest second{101, {{0, 0}, {2, 0}}, {RouterType::Ruler}};
  uint64_t const oldId = worker.Submit(first);
  bool started;
  {
    std::unique_lock lock(mutex);
    started = cv.wait_for(lock, std::chrono::seconds(10), [&] { return entered; });
  }
  uint64_t const newId = worker.Submit(second);
  // A stale UI instance must not cancel the replacement.
  worker.Cancel(oldId);
  {
    std::lock_guard lock(mutex);
    release = true;
  }
  cv.notify_all();
  TEST(started, ());
  TEST_GREATER(newId, oldId, ());
  auto const snapshot = WaitForMixed(worker, newId);
  TEST_EQUAL(snapshot.m_id, newId, ());
  TEST(snapshot.m_state == MixedRouteWorker::State::Ready, ());
  TEST(snapshot.m_result, ());
  TEST_EQUAL(snapshot.m_result->m_revision, 101, ());
  TEST(snapshot.m_result->IsComplete(1), ());
  worker.Cancel(newId);
  TEST(worker.GetSnapshot().m_state == MixedRouteWorker::State::Idle, ());
}

UNIT_TEST(MixedWorker_RejectsInvalidRequestAndCanCancel)
{
  MixedRouteWorker worker([](RouterType)
  {
    MixedRouterComponents components;
    components.m_router = std::make_unique<RulerRouter>();
    return components;
  });
  TEST_EQUAL(worker.Submit({}), 0, ());
  auto const id = worker.Submit({2, {{0, 0}, {1, 0}}, {RouterType::Ruler}});
  TEST_NOT_EQUAL(id, 0, ());
  worker.Cancel(id);
  TEST_EQUAL(worker.GetSnapshot().m_id, 0, ());
  auto const next = worker.Submit({3, {{0, 0}, {2, 0}}, {RouterType::Ruler}});
  auto const snapshot = WaitForMixed(worker, next);
  TEST(snapshot.m_result, ());
  TEST_EQUAL(snapshot.m_result->m_revision, 3, ());
}
UNIT_TEST(MixedWorker_GenerationsSurviveOwnerRecreation)
{
  auto factory = [](RouterType)
  {
    MixedRouterComponents components;
    components.m_router = std::make_unique<RulerRouter>();
    return components;
  };
  MixedRouteRequest request{1, {{0, 0}, {1, 0}}, {RouterType::Ruler}};
  uint64_t first;
  {
    MixedRouteWorker worker(factory);
    first = worker.Submit(request);
    TEST_NOT_EQUAL(first, 0, ());
  }
  MixedRouteWorker worker(factory);
  auto const next = worker.Submit(request);
  TEST_GREATER(next, first, ());
  worker.Cancel(first);
  TEST_EQUAL(worker.GetSnapshot().m_id, next, ());
}
}  // namespace
