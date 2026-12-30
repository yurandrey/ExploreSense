// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/task_coordinator.hpp"

#include <stdexcept>

namespace exploresense::api
{
namespace
{
bool ValidKind(TaskKind kind)
{
  switch (kind)
  {
  case TaskKind::Download: case TaskKind::Terrain: case TaskKind::Routing:
  case TaskKind::Sync: case TaskKind::Import: case TaskKind::Export:
  case TaskKind::Other: return true;
  }
  return false;
}
bool ValidFailure(TaskError error)
{
  switch (error)
  {
  case TaskError::Io: case TaskError::Network: case TaskError::NoSpace:
  case TaskError::InvalidData: case TaskError::Internal: case TaskError::Interrupted: return true;
  case TaskError::None: return false;
  }
  return false;
}
bool Terminal(TaskState state)
{
  return state == TaskState::Succeeded || state == TaskState::Failed || state == TaskState::Cancelled;
}
bool Active(TaskState state)
{
  return state == TaskState::Running || state == TaskState::CancelRequested || state == TaskState::Committing;
}
}

TaskCoordinator::TaskCoordinator(TaskLimits limits) : m_limits(limits)
{
  if (limits.maxRecords == 0 || limits.maxRecords > 4096 ||
      limits.maxRunning == 0 || limits.maxRunning > limits.maxRecords)
    throw std::invalid_argument("Invalid task limits");
}

std::optional<TaskId> TaskCoordinator::Submit(TaskRequest request)
{
  if (!ValidKind(request.kind) || request.reservedBytes > m_limits.maxReservedBytes ||
      m_tasks.size() >= m_limits.maxRecords || m_next == 0)
    return std::nullopt;
  auto const id = m_next++;
  m_tasks.emplace(id, TaskSnapshot{id, request, TaskState::Queued, std::nullopt, TaskError::None});
  return id;
}

std::optional<TaskSnapshot> TaskCoordinator::StartNext()
{
  if (m_active >= m_limits.maxRunning)
    return std::nullopt;
  for (auto & [id, task] : m_tasks)
  {
    (void)id;
    if (task.state != TaskState::Queued)
      continue;
    if (task.request.reservedBytes > m_limits.maxReservedBytes - m_reserved)
      return std::nullopt;
    task.state = TaskState::Running;
    ++m_active;
    m_reserved += task.request.reservedBytes;
    return task;
  }
  return std::nullopt;
}

bool TaskCoordinator::ReportProgress(TaskId id, unsigned permille)
{
  auto it = m_tasks.find(id);
  if (it == m_tasks.end() || (it->second.state != TaskState::Running &&
      it->second.state != TaskState::Committing) || permille >= 1000 ||
      (it->second.progressPermille && permille < *it->second.progressPermille))
    return false;
  it->second.progressPermille = permille;
  return true;
}

bool TaskCoordinator::BeginCommit(TaskId id)
{
  auto it = m_tasks.find(id);
  if (it == m_tasks.end() || it->second.state != TaskState::Running)
    return false;
  it->second.state = TaskState::Committing;
  return true;
}

bool TaskCoordinator::Finish(TaskSnapshot & task, TaskState state, TaskError error)
{
  if (Active(task.state))
  {
    --m_active;
    m_reserved -= task.request.reservedBytes;
  }
  task.state = state;
  task.error = error;
  if (state == TaskState::Succeeded)
    task.progressPermille = 1000;
  return true;
}

bool TaskCoordinator::Succeed(TaskId id)
{
  auto it = m_tasks.find(id);
  if (it == m_tasks.end() || (it->second.state != TaskState::Running &&
      it->second.state != TaskState::Committing))
    return false;
  return Finish(it->second, TaskState::Succeeded, TaskError::None);
}
bool TaskCoordinator::Fail(TaskId id, TaskError error)
{
  auto it = m_tasks.find(id);
  if (it == m_tasks.end() || !Active(it->second.state) || !ValidFailure(error))
    return false;
  return Finish(it->second, TaskState::Failed, error);
}
bool TaskCoordinator::AcknowledgeCancelled(TaskId id)
{
  auto it = m_tasks.find(id);
  if (it == m_tasks.end() || it->second.state != TaskState::CancelRequested)
    return false;
  return Finish(it->second, TaskState::Cancelled, TaskError::None);
}

void TaskCoordinator::InterruptAll()
{
  for (auto & [id, task] : m_tasks)
  {
    (void)id;
    if (!Terminal(task.state))
      Finish(task, TaskState::Failed, TaskError::Interrupted);
  }
}

bool TaskCoordinator::Cancel(TaskId id)
{
  auto it = m_tasks.find(id);
  if (it == m_tasks.end()) return false;
  auto & task = it->second;
  if (task.state == TaskState::Cancelled || task.state == TaskState::CancelRequested)
    return true;
  if (!task.request.cancellable) return false;
  if (task.state == TaskState::Queued)
    return Finish(task, TaskState::Cancelled, TaskError::None);
  if (task.state != TaskState::Running)
    return false;
  task.state = TaskState::CancelRequested;
  return true;
}
bool TaskCoordinator::Forget(TaskId id)
{
  auto const it = m_tasks.find(id);
  if (it == m_tasks.end() || !Terminal(it->second.state))
    return false;
  m_tasks.erase(it);
  return true;
}

std::optional<TaskSnapshot> TaskCoordinator::Find(TaskId id) const
{
  auto const it = m_tasks.find(id);
  if (it == m_tasks.end()) return std::nullopt;
  return it->second;
}
std::vector<TaskSnapshot> TaskCoordinator::Tasks() const
{
  std::vector<TaskSnapshot> result;
  result.reserve(m_tasks.size());
  for (auto const & [id, task] : m_tasks)
  {
    (void)id;
    result.push_back(task);
  }
  return result;
}
}  // namespace exploresense::api
