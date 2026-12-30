// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <optional>
#include <vector>

namespace exploresense::api
{
using TaskId = std::uint64_t;
enum class TaskKind { Download, Terrain, Routing, Sync, Import, Export, Other };
enum class TaskState { Queued, Running, CancelRequested, Committing, Succeeded, Failed, Cancelled };
enum class TaskError { None, Io, Network, NoSpace, InvalidData, Internal, Interrupted };

struct TaskRequest
{
  TaskKind kind = TaskKind::Other;
  std::uint64_t reservedBytes = 0;
  bool cancellable = true;
};

struct TaskSnapshot
{
  TaskId id;
  TaskRequest request;
  TaskState state;
  // 0..999 while in flight, 1000 only after success. No value = unknown.
  std::optional<unsigned> progressPermille;
  TaskError error = TaskError::None;
};

struct TaskLimits
{
  std::size_t maxRecords = 64;
  std::size_t maxRunning = 2;
  std::uint64_t maxReservedBytes = 128ULL * 1024 * 1024;
};

class ITaskCore
{
public:
  virtual ~ITaskCore() = default;
  virtual std::vector<TaskSnapshot> Tasks() const = 0;
  // True means accepted or already cancelled/requested. Running work still
  // holds its reservation until the executor acknowledges termination.
  virtual bool Cancel(TaskId id) = 0;
  // Only terminal records may be removed; IDs are never reused in this session.
  virtual bool Forget(TaskId id) = 0;
};
}  // namespace exploresense::api
