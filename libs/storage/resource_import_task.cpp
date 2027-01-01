// SPDX-License-Identifier: GPL-3.0-or-later
#include "storage/resource_import_task.hpp"
#include "storage/storage.hpp"

#include <chrono>
#include <stdexcept>
#include <utility>
#ifndef _WIN32
#include <fcntl.h>
#include <unistd.h>
#endif

namespace storage
{
namespace api=exploresense::api;
namespace es=exploresense::platform;

RegionalMapImportTask::RegionalMapImportTask(Storage & storage,std::uint64_t maxStageBytes)
  :m_storage(storage),m_owner(std::this_thread::get_id()),m_tasks({64,1,maxStageBytes})
{
  if(!storage.GetThreadChecker().CalledOnOriginalThread() || maxStageBytes==0)
    throw std::invalid_argument("Invalid map task owner or reservation limit");
}
RegionalMapImportTask::~RegionalMapImportTask()
{
  // Worker owns its descriptor, archive and stop token. Do not invoke
  // Storage from destruction, including when a result is already ready.
  if(m_job)
  {
    m_job->stop.request_stop();
    if(m_job->future.valid()) m_job->future.wait();
    m_job.reset(); // destroy any unconsumed PreparedMapArchive
  }
  m_tasks.InterruptAll();
}
void RegionalMapImportTask::CheckOwner() const
{
  if(std::this_thread::get_id()!=m_owner)
    throw std::logic_error("Map task used from wrong owner thread");
}
std::optional<api::TaskId> RegionalMapImportTask::Start(CountryId const & region,
    std::shared_ptr<api::ResourceZip const> archive,std::size_t index)
{
  CheckOwner();
  if(m_job || m_polling) return std::nullopt;
  if(!archive || index>=archive->Manifest().resources.size())
    throw std::invalid_argument("Missing selected map archive entry");
  auto descriptor=m_storage.DescribeNewRegionalMapImport(region);
  auto const & resource=archive->Manifest().resources[index];
  if(resource.kind!=api::PackageKind::Map || resource.key!=region ||
     resource.bytes!=descriptor.bytes)
    throw std::invalid_argument("Map task archive selection differs");
  return StartPrepared(region,std::move(descriptor),
      [archive=std::move(archive),index](es::MapArchiveFile const & target,std::stop_token token) {
        return es::StageMapArchiveFile(target,*archive,index,token);
      });
}
#ifndef _WIN32
namespace
{
// Shared ownership only to make the preparation callable copyable.
// The original content descriptor is never closed by this task.
class OwnedArchiveDescriptor
{
public:
  explicit OwnedArchiveDescriptor(int fd)
  {
    if(fd<0) throw std::invalid_argument("Invalid selected archive descriptor");
    m_fd=fcntl(fd,F_DUPFD_CLOEXEC,0);
    if(m_fd<0) throw std::runtime_error("Cannot retain selected archive descriptor");
  }
  ~OwnedArchiveDescriptor() {close(m_fd);}
  OwnedArchiveDescriptor(OwnedArchiveDescriptor const &)=delete;
  OwnedArchiveDescriptor & operator=(OwnedArchiveDescriptor const &)=delete;
  int Get() const {return m_fd;}
private:
  int m_fd=-1;
};
}
std::optional<api::TaskId> RegionalMapImportTask::StartDescriptor(CountryId const & region,
    int fd,portable_hash::Sha256Digest const & manifestPin,std::size_t index)
{
  CheckOwner();
  if(m_job || m_polling) return std::nullopt;
  if(index>=api::kMaxPackageResources)
    throw std::invalid_argument("Invalid selected archive index");
  auto descriptor=m_storage.DescribeNewRegionalMapImport(region);
  auto source=std::make_shared<OwnedArchiveDescriptor>(fd);
  return StartPrepared(region,std::move(descriptor),
      [source=std::move(source),manifestPin,index](es::MapArchiveFile const & target,std::stop_token token) {
        return es::StageMapArchiveDescriptor(target,source->Get(),manifestPin,index,token);
      });
}
#endif
std::optional<api::TaskId> RegionalMapImportTask::StartPrepared(CountryId const & region,
    es::MapArchiveFile descriptor,Prepare prepare)
{
  // Admission uses trusted catalogue bytes, not the document's size.
  // This is a free-space preflight, not a filesystem allocation promise.
  std::error_code error;
  auto const space=std::filesystem::space(descriptor.path.parent_path(),error);
  if(error || space.available<descriptor.bytes)
    throw std::runtime_error("Insufficient map staging space");
  auto job=std::make_unique<Job>();
  job->region=region;
  auto const id=m_tasks.Submit({api::TaskKind::Import,descriptor.bytes,true});
  if(!id) return std::nullopt;
  job->id=*id;
  auto const started=m_tasks.StartNext();
  if(!started || started->id!=*id)
  {
    m_tasks.Cancel(*id);
    throw std::logic_error("Map task admission invariant");
  }
  try
  {
    auto token=job->stop.get_token();
    job->future=std::async(std::launch::async,
        [descriptor=std::move(descriptor),prepare=std::move(prepare),token]() mutable {
          // Release the document even when the future remains ready but
          // has not yet been consumed by the owner. PreparedMapArchive
          // owns only the private stage, not the source.
          auto operation=std::move(prepare);
          return operation(descriptor,token);
        });
    m_job=std::move(job);
  }
  catch(...)
  {
    m_tasks.Fail(*id,api::TaskError::Internal);
  }
  return id;
}
void RegionalMapImportTask::Poll()
{
  CheckOwner();
  if(!m_job || m_polling ||
     m_job->future.wait_for(std::chrono::seconds(0))!=std::future_status::ready)
    return;
  m_polling=true;
  auto const id=m_job->id;
  auto const cancelled=m_tasks.Find(id)->state==api::TaskState::CancelRequested;
  try
  {
    // The future is ready: get does not wait for a running worker.
    // Destroy the prepared capability BEFORE releasing a reservation.
    {
      auto prepared=m_job->future.get();
      if(!cancelled)
      {
        if(!m_tasks.BeginCommit(id))
          throw std::logic_error("Map task commit invariant");
        auto const result=m_storage.CommitNewRegionalMapImport(m_job->region,std::move(prepared));
        if(result!=Storage::MapArchiveInstallResult::Installed)
          throw std::runtime_error("Map publication needs reconciliation");
      }
    }
    if(cancelled) m_tasks.AcknowledgeCancelled(id);
    else m_tasks.Succeed(id);
  }
  catch(...)
  {
    if(cancelled) m_tasks.AcknowledgeCancelled(id);
    else m_tasks.Fail(id,api::TaskError::Io);
  }
  m_job.reset();
  m_polling=false;
}
bool RegionalMapImportTask::Busy() const {CheckOwner();return static_cast<bool>(m_job);}
std::uint64_t RegionalMapImportTask::ReservedBytes() const {CheckOwner();return m_tasks.ReservedBytes();}
std::optional<api::TaskSnapshot> RegionalMapImportTask::Find(api::TaskId id) const
{CheckOwner();return m_tasks.Find(id);}
std::vector<api::TaskSnapshot> RegionalMapImportTask::Tasks() const
{CheckOwner();return m_tasks.Tasks();}
bool RegionalMapImportTask::Cancel(api::TaskId id)
{
  CheckOwner();
  if(!m_tasks.Cancel(id)) return false;
  if(m_job && m_job->id==id) m_job->stop.request_stop();
  return true;
}
bool RegionalMapImportTask::Forget(api::TaskId id)
{CheckOwner();return m_tasks.Forget(id);}
} // namespace storage
