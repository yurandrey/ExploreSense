// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/task_coordinator.hpp"

#include <cstdlib>
#include <iostream>
#include <limits>
#include <stdexcept>

namespace
{
using namespace exploresense::api;
unsigned checks = 0;
void Check(bool ok, char const * message)
{
  ++checks;
  if (!ok) { std::cerr << "Task failure: " << message << '\n'; std::exit(1); }
}
void Invariant(TaskCoordinator const & q, TaskLimits limits)
{
  std::size_t count = 0;
  std::uint64_t bytes = 0;
  TaskId previous = 0;
  auto const snapshot = q.Tasks();
  for (auto const & task : snapshot)
  {
    Check(task.id > previous, "Ordered IDs");
    previous = task.id;
    bool const active = task.state == TaskState::Running || task.state == TaskState::Committing ||
                        task.state == TaskState::CancelRequested;
    if (active) { ++count; bytes += task.request.reservedBytes; }
    Check((task.state == TaskState::Failed) == (task.error != TaskError::None), "Error invariant");
    Check((task.progressPermille == 1000u) == (task.state == TaskState::Succeeded), "Progress invariant");
  }
  Check(q.ActiveCount() == count && count <= limits.maxRunning, "Active count");
  Check(q.ReservedBytes() == bytes && bytes <= limits.maxReservedBytes, "Reservation");
  Check(snapshot.size() <= limits.maxRecords, "Record bound");
}
void Scenario()
{
  TaskLimits const limits{4, 2, 100};
  TaskCoordinator q(limits);
  ITaskCore & core = q;
  Check(!q.StartNext() && !q.Cancel(0), "Empty");
  Check(!q.Submit({TaskKind::Terrain, 101, true}), "Too large");
  Check(!q.Submit({static_cast<TaskKind>(99), 1, true}), "Unknown kind");
  auto a = q.Submit({TaskKind::Download, 60, true});
  auto b = q.Submit({TaskKind::Terrain, 50, true});
  auto c = q.Submit({TaskKind::Routing, 40, false});
  auto d = q.Submit({TaskKind::Sync, 10, true});
  Check(a && b && c && d && !q.Submit({}), "Bounded queue");
  Check(!q.ReportProgress(*a, 1) && !q.Succeed(*a) && !q.Forget(*a), "Queued immutable");
  Check(q.StartNext()->id == *a && !q.StartNext(), "FIFO memory gate");
  Invariant(q, limits);
  Check(q.ReportProgress(*a, 250) && !q.ReportProgress(*a, 249) && !q.ReportProgress(*a, 1000),
        "Monotonic progress");
  auto copy = core.Tasks();
  Check(core.Cancel(*a) && core.Cancel(*a), "Cancel idempotent");
  Check(copy.front().state == TaskState::Running, "Detached snapshot");
  Check(q.Find(*a)->state == TaskState::CancelRequested && q.ReservedBytes() == 60 &&
        !q.StartNext(), "Cancellation retains reservation");
  Check(!q.BeginCommit(*a) && !q.Succeed(*a) && !q.ReportProgress(*a, 300) && !core.Forget(*a),
        "Cancellation barrier");
  Check(q.AcknowledgeCancelled(*a) && !q.AcknowledgeCancelled(*a), "Worker ack");
  Check(q.ReservedBytes() == 0 && core.Forget(*a), "Release exactly once");
  Check(q.StartNext()->id == *b && q.StartNext()->id == *c && !q.StartNext(), "Concurrency limit");
  Invariant(q, limits);
  Check(!core.Cancel(*c), "Non-cancellable");
  Check(q.BeginCommit(*b) && !core.Cancel(*b) && !q.BeginCommit(*b), "Publication barrier");
  Check(q.ReportProgress(*b, 999) && q.Succeed(*b) && !q.Succeed(*b), "Success");
  Check(!q.Fail(*b, TaskError::Io) && q.Find(*b)->progressPermille == 1000u, "Terminal immutable");
  Check(q.StartNext()->id == *d, "Next admitted");
  Check(!q.Fail(*c, TaskError::None) && !q.Fail(*c, static_cast<TaskError>(99)), "Invalid error");
  Check(q.Fail(*c, TaskError::NoSpace) && q.Find(*c)->error == TaskError::NoSpace, "Failure");
  Check(core.Cancel(*d) && q.Fail(*d, TaskError::Interrupted) && !q.AcknowledgeCancelled(*d),
        "Failure during cancellation");
  Invariant(q, limits);
  Check(q.ReservedBytes() == 0 && core.Forget(*b) && core.Forget(*c) && core.Forget(*d), "Reclaim");
  auto e = q.Submit({});
  Check(e && *e > *d && core.Cancel(*e) && q.Find(*e)->state == TaskState::Cancelled &&
        !q.StartNext(), "Queued cancellation");
  Check(!q.Find(*a) && !q.Cancel(*a) && !q.ReportProgress(*a, 2), "Stale IDs");
  Invariant(q, limits);
}
void Exhaustive()
{
  // Exercise all public mutations in all reachable lifecycle states for a
  // cancellable task. Each trial builds a fresh coordinator and verifies
  // accounting and immutable terminal states after the attempted transition.
  for (unsigned state = 0; state < 7; ++state)
    for (unsigned action = 0; action < 8; ++action)
    {
      TaskLimits const limits{2, 1, 10};
      TaskCoordinator q(limits);
      auto id = *q.Submit({TaskKind::Sync, 10, true});
      if (state != 0) q.StartNext();
      switch (state)
      {
      case 2: q.Cancel(id); break;
      case 3: q.BeginCommit(id); break;
      case 4: q.Succeed(id); break;
      case 5: q.Fail(id, TaskError::Io); break;
      case 6: q.Cancel(id); q.AcknowledgeCancelled(id); break;
      default: break;
      }
      bool actual = false, expected = false;
      switch (action)
      {
      case 0: actual = q.Cancel(id); expected = state <= 2 || state == 6; break;
      case 1: actual = q.BeginCommit(id); expected = state == 1; break;
      case 2: actual = q.Succeed(id); expected = state == 1 || state == 3; break;
      case 3: actual = q.Fail(id, TaskError::Io); expected = state >= 1 && state <= 3; break;
      case 4: actual = q.AcknowledgeCancelled(id); expected = state == 2; break;
      case 5: actual = q.Forget(id); expected = state >= 4; break;
      case 6: actual = q.ReportProgress(id, 500); expected = state == 1 || state == 3; break;
      case 7: actual = q.StartNext().has_value(); expected = state == 0; break;
      }
      Check(actual == expected, "Lifecycle transition matrix");
      Invariant(q, limits);
    }
}
}
int main()
{
  Scenario();
  Exhaustive();
  bool rejected = false;
  try { TaskCoordinator invalid({1, 2, 0}); }
  catch (std::invalid_argument const &) { rejected = true; }
  Check(rejected, "Invalid limits");
  auto const max = std::numeric_limits<std::uint64_t>::max();
  TaskCoordinator large({2, 2, max});
  auto a = large.Submit({TaskKind::Terrain, max, true});
  auto b = large.Submit({TaskKind::Terrain, 1, true});
  Check(a && b && large.StartNext()->id == *a && !large.StartNext(), "No overflow");
  Check(large.Succeed(*a) && large.StartNext()->id == *b, "Full reservation released");
  std::cout << checks << " ExploreSense task lifecycle checks passed\n";
}
