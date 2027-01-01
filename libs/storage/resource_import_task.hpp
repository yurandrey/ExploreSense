// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "storage/storage_defines.hpp"
#include "exploresense_api/task_coordinator.hpp"
#include "exploresense_platform/file_resource_package.hpp"

#include <functional>
#include <future>
#include <memory>
#include <thread>

namespace storage
{
class Storage;

// Owner-thread, bounded single-worker executor for NEW regional maps.
// No detached thread, raw Storage pointer on worker, or queued callback.
// Owner polls from its normal event loop. Owner must destroy executor
// before Storage and exclude concurrent storage-root migration/external
// writes while Busy(). The archive is used exclusively by this worker.
// Shutdown cancels and joins; do not destroy on the worker thread.
class RegionalMapImportTask final : public exploresense::api::ITaskCore
{
public:
  RegionalMapImportTask(Storage & storage, std::uint64_t maxStageBytes);
  ~RegionalMapImportTask() override;
  RegionalMapImportTask(RegionalMapImportTask const &) = delete;
  RegionalMapImportTask & operator=(RegionalMapImportTask const &) = delete;
  std::optional<exploresense::api::TaskId> Start(CountryId const & region,
      std::shared_ptr<exploresense::api::ResourceZip const> archive, std::size_t index);
#ifndef _WIN32
  // Owner duplicates the selected descriptor before returning. Caller
  // retains original fd and may close it immediately. Only the worker
  // parses/verifies the archive; pin binds the reviewed manifest. Same
  // single-job reservation and map-root exclusion as Start().
  std::optional<exploresense::api::TaskId> StartDescriptor(CountryId const & region,
      int fd, portable_hash::Sha256Digest const & manifestPin, std::size_t index);
#endif
  // Never waits for a running worker. Once ready, commit is serialized
  // with Storage and cannot be cancelled. Call again on later ticks.
  void Poll();
  bool Busy() const;
  std::uint64_t ReservedBytes() const;
  std::optional<exploresense::api::TaskSnapshot> Find(exploresense::api::TaskId id) const;
  std::vector<exploresense::api::TaskSnapshot> Tasks() const override;
  bool Cancel(exploresense::api::TaskId id) override;
  bool Forget(exploresense::api::TaskId id) override;
private:
  struct Job
  {
    exploresense::api::TaskId id;
    CountryId region;
    std::stop_source stop;
    std::future<exploresense::platform::PreparedMapArchive> future;
  };
  using Prepare = std::function<exploresense::platform::PreparedMapArchive(
      exploresense::platform::MapArchiveFile const &, std::stop_token)>;
  std::optional<exploresense::api::TaskId> StartPrepared(CountryId const & region,
      exploresense::platform::MapArchiveFile descriptor, Prepare prepare);
  void CheckOwner() const;
  Storage & m_storage;
  std::thread::id const m_owner;
  exploresense::api::TaskCoordinator m_tasks;
  std::unique_ptr<Job> m_job;
  bool m_polling=false;
};
} // namespace storage
