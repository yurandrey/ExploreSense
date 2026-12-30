// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/task_api.hpp"

#include <map>

namespace exploresense::api
{
// Pure, serialized lifecycle coordinator; does not execute work or invoke
// callbacks. An owning executor drives transitions and must ensure workers
// have stopped before acknowledging cancellation/failure. IDs are local to
// this coordinator instance. No implicit persistence or restart.
class TaskCoordinator final : public ITaskCore
{
public:
  explicit TaskCoordinator(TaskLimits limits = {});
  TaskCoordinator(TaskCoordinator const &) = delete;
  TaskCoordinator & operator=(TaskCoordinator const &) = delete;

  std::optional<TaskId> Submit(TaskRequest request);
  // Strict FIFO admission. A blocked head does not allow later jobs to pass.
  std::optional<TaskSnapshot> StartNext();
  bool ReportProgress(TaskId id, unsigned permille);
  // Irreversible publication requires this transition first. It is rejected
  // if cancellation was requested. Cancellation is refused after this point.
  bool BeginCommit(TaskId id);
  bool Succeed(TaskId id);
  bool Fail(TaskId id, TaskError error);
  bool AcknowledgeCancelled(TaskId id);
  // Owner only: all workers and pending callbacks must have stopped.
  // Marks unfinished tasks interrupted; retains terminal snapshots and IDs.
  void InterruptAll();

  std::vector<TaskSnapshot> Tasks() const override;
  bool Cancel(TaskId id) override;
  bool Forget(TaskId id) override;
  std::optional<TaskSnapshot> Find(TaskId id) const;
  std::size_t ActiveCount() const { return m_active; }
  std::uint64_t ReservedBytes() const { return m_reserved; }

private:
  bool Finish(TaskSnapshot & task, TaskState state, TaskError error);
  TaskLimits m_limits;
  std::map<TaskId, TaskSnapshot> m_tasks;
  TaskId m_next = 1;
  std::size_t m_active = 0;
  std::uint64_t m_reserved = 0;
};
}  // namespace exploresense::api
