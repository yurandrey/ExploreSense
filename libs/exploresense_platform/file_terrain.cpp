// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_platform/file_terrain.hpp"
#include "exploresense_platform/file_resource_package.hpp"
#include "exploresense_platform/local_file_ops.hpp"
#include "terrain/terrain_copernicus_import.hpp"
#include "terrain/terrain_io_adapters.hpp"
#include "portable_hash/sha256.hpp"

#include <algorithm>
#include <fstream>
#include <limits>
#include <map>
#include <set>
#include <stdexcept>
#include <utility>
#ifndef _WIN32
#include <sys/stat.h>
#endif
#if defined(__linux__)
#include <sys/syscall.h>
#endif

namespace exploresense::platform
{
namespace fs=std::filesystem;
using namespace terrain;
namespace
{
bool IsMissing(fs::path const & path)
{
  std::error_code ec;
  auto const s=fs::symlink_status(path,ec);
  if(ec && ec!=std::errc::no_such_file_or_directory)
    throw fs::filesystem_error("Inspect resource",path,ec);
  return s.type()==fs::file_type::not_found || ec==std::errc::no_such_file_or_directory;
}
bool PlainFile(fs::path const & path)
{
  return fs::is_regular_file(fs::symlink_status(path)) && fs::hard_link_count(path)==1;
}
std::string AsciiName(fs::path const & path)
{
  auto const name=path.filename().u8string();
  std::string result;
  for(auto c:name)
  {
    if(c>127 || c==0) throw std::runtime_error("Non-ASCII DEM entry");
    result.push_back(static_cast<char>(c));
  }
  return result;
}
bool CanonicalName(std::string const & name)
{
  if(name=="dataset.esd") return true;
  try { (void)ParseRecordName(name); return true; }
  catch(std::invalid_argument const &) { return false; }
}
class LocalReader
{
public:
  LocalReader(fs::path const & path,std::shared_ptr<void const> lease,std::uint64_t limit,
      std::function<void()> checkpoint)
    : m_lease(std::move(lease)),m_checkpoint(std::move(checkpoint))
  {
    if(!PlainFile(path)) throw std::runtime_error("Nonregular or aliased DEM file");
    m_size=fs::file_size(path);
    if(m_size>limit) throw std::runtime_error("Oversized DEM resource");
    m_file.open(path,std::ios::binary);
    if(!m_file) throw std::runtime_error("Cannot open DEM resource");
  }
  std::uint64_t Size() const { return m_size; }
  void Read(std::uint64_t offset,void * out,std::size_t count) const
  {
    if(m_checkpoint) m_checkpoint();
    if(offset>m_size || count>m_size-offset) throw std::runtime_error("DEM read range");
    m_file.clear();
    m_file.seekg(static_cast<std::streamoff>(offset));
    if(!m_file || (count!=0 && !m_file.read(static_cast<char *>(out),static_cast<std::streamsize>(count))))
      throw std::runtime_error("Short DEM read");
  }
private:
  std::shared_ptr<void const> m_lease;
  std::function<void()> m_checkpoint;
  mutable std::ifstream m_file;
  std::uint64_t m_size=0;
};
std::shared_ptr<IHeightBlockReader const> OpenLocal(fs::path const & path,
    std::shared_ptr<void const> lease,std::uint64_t limit,std::function<void()> checkpoint={})
{
  return std::make_shared<ReaderAdapter<LocalReader>>(
      std::make_unique<LocalReader>(path,std::move(lease),limit,std::move(checkpoint)));
}
class NativeStage final : public IHeightBlockStage
{
public:
  NativeStage(fs::path path,std::uint64_t limit,std::function<void()> checkpoint={})
    : m_path(std::move(path)),m_limit(limit),m_checkpoint(std::move(checkpoint))
  {
#ifdef _WIN32
    m_handle=CreateFileW(m_path.c_str(),GENERIC_WRITE,0,nullptr,CREATE_NEW,
                         FILE_ATTRIBUTE_NORMAL,nullptr);
    if(m_handle==INVALID_HANDLE_VALUE) throw std::runtime_error("Cannot create DEM stage");
#else
    m_fd=open(m_path.c_str(),O_WRONLY|O_CREAT|O_EXCL|O_CLOEXEC|O_NOFOLLOW,0600);
    if(m_fd<0) throw std::runtime_error("Cannot create DEM stage");
#endif
  }
  ~NativeStage() override
  {
    CloseNoThrow();
    if(m_cleanup)
    {
      std::error_code ec;
      fs::remove(m_path,ec);
    }
  }
  NativeStage(NativeStage const &)=delete;
  NativeStage & operator=(NativeStage const &)=delete;
  fs::path const & Path() const { return m_path; }
  std::uint64_t Size() const override { return m_size; }
  void Write(std::uint64_t offset,std::span<std::uint8_t const> bytes) override
  {
    if(m_checkpoint) m_checkpoint();
    if(offset>m_size || offset>m_limit || bytes.size()>m_limit-offset)
      throw std::runtime_error("DEM staging range");
    auto const end=offset+bytes.size();
#ifdef _WIN32
    LARGE_INTEGER pos{};
    pos.QuadPart=static_cast<LONGLONG>(offset);
    if(!SetFilePointerEx(m_handle,pos,nullptr,FILE_BEGIN))
      throw std::runtime_error("DEM stage seek");
    while(!bytes.empty())
    {
      DWORD n=0;
      auto const count=static_cast<DWORD>(std::min<std::size_t>(bytes.size(),1024*1024));
      if(!WriteFile(m_handle,bytes.data(),count,&n,nullptr) || n==0)
        throw std::runtime_error("DEM stage write");
      bytes=bytes.subspan(static_cast<std::size_t>(n));
    }
#else
    while(!bytes.empty())
    {
      auto const n=pwrite(m_fd,bytes.data(),std::min<std::size_t>(bytes.size(),1024*1024),
                          static_cast<off_t>(offset));
      if(n<0 && errno==EINTR) continue;
      if(n<=0) throw std::runtime_error("DEM stage write");
      bytes=bytes.subspan(static_cast<std::size_t>(n));
      offset+=static_cast<std::uint64_t>(n);
    }
#endif
    m_size=std::max(m_size,end);
  }
  void Flush() override
  {
    if(m_checkpoint) m_checkpoint();
#ifdef _WIN32
    if(!FlushFileBuffers(m_handle)) throw std::runtime_error("DEM stage flush");
#else
    int result;
    do { result=fsync(m_fd); } while(result<0 && errno==EINTR);
    if(result!=0) throw std::runtime_error("DEM stage sync");
#endif
  }
  void Close()
  {
    if(!CloseNoThrow()) throw std::runtime_error("DEM stage close");
  }
  // Do not clean up an uncertain publication. The stage (if still present)
  // is visible in the catalog as interrupted; never delete the target.
  void Retain() { m_cleanup=false; }
private:
  bool CloseNoThrow()
  {
#ifdef _WIN32
    if(m_handle==INVALID_HANDLE_VALUE) return true;
    auto h=std::exchange(m_handle,INVALID_HANDLE_VALUE);
    return CloseHandle(h)!=0;
#else
    if(m_fd<0) return true;
    return close(std::exchange(m_fd,-1))==0;
#endif
  }
  fs::path m_path;
  std::uint64_t m_limit,m_size=0;
  std::function<void()> m_checkpoint;
  bool m_cleanup=true;
#ifdef _WIN32
  HANDLE m_handle=INVALID_HANDLE_VALUE;
#else
  int m_fd=-1;
#endif
};
fs::path StagePath(fs::path const & root)
{
  for(unsigned i=0;i<1024;++i)
  {
    auto path=root/(".tile-native-"+std::to_string(i)+".tmp");
    if(IsMissing(path)) return path;
  }
  throw std::runtime_error("Too many interrupted DEM stages");
}
bool SyncDirectory(fs::path const & root)
{
#ifdef _WIN32
  // Write-through MoveFileEx acknowledgement, not POSIX directory fsync.
  (void)root;
  return true;
#else
  int const fd=open(root.c_str(),O_RDONLY|O_DIRECTORY|O_CLOEXEC|O_NOFOLLOW);
  if(fd<0) return false;
  int result;
  do { result=fsync(fd); } while(result<0 && errno==EINTR);
  return close(fd)==0 && result==0;
#endif
}
// A verified existing destination may be the result of a previous
// publication whose durability acknowledgement was lost. Re-sync it
// before reporting a successful retry.
bool SyncExistingFile(fs::path const & path)
{
#ifdef _WIN32
  auto const handle=CreateFileW(path.c_str(),GENERIC_WRITE,FILE_SHARE_READ,nullptr,
                                OPEN_EXISTING,FILE_ATTRIBUTE_NORMAL,nullptr);
  if(handle==INVALID_HANDLE_VALUE) return false;
  bool const flushed=FlushFileBuffers(handle)!=0;
  return CloseHandle(handle)!=0 && flushed;
#else
  int const fd=open(path.c_str(),O_RDONLY|O_CLOEXEC|O_NOFOLLOW);
  if(fd<0) return false;
  int result;
  do {result=fsync(fd);} while(result<0 && errno==EINTR);
  return close(fd)==0 && result==0;
#endif
}
TerrainPublication Publish(NativeStage & stage,fs::path const & target,std::stop_token stop)
{
  CheckCancelled(stop);
  if(!IsMissing(target)) return TerrainPublication::AlreadyExists;
  // Exclusive cooperative dataset lock and trusted private root prevent
  // a competing writer between absence check and POSIX rename. No copy
  // fallback. On Windows explicitly omit REPLACE_EXISTING.
  stage.Retain();
#ifdef _WIN32
  if(!MoveFileExW(stage.Path().c_str(),target.c_str(),MOVEFILE_WRITE_THROUGH))
    return TerrainPublication::UnknownOutcome;
#else
  std::error_code ec;
  fs::rename(stage.Path(),target,ec);
  if(ec) return TerrainPublication::UnknownOutcome;
#endif
  return SyncDirectory(target.parent_path()) ? TerrainPublication::Published :
                                              TerrainPublication::UnknownOutcome;
}
TerrainPublication WriteTile(FileTerrainDirectory const & directory,CopernicusManifest const & manifest,
    std::uint64_t used,TileKey key,IRegularNodeGrid const & grid,std::stop_token stop,
    std::function<void()> const & checkpoint={})
{
  if(checkpoint) checkpoint();
  auto const remaining=manifest.Budget()-used;
  auto const limit=std::min(remaining,manifest.MaximumRecordBytes(key));
  if(limit==0) throw std::runtime_error("DEM quota exhausted");
  auto const root=directory.Root();
  NativeStage stage(StagePath(root),limit,checkpoint);
  WriteCopernicusRecord(stage,manifest,key,grid,stop);
  stage.Close();
  {
    auto reader=OpenLocal(stage.Path(),{},limit,checkpoint);
    OpenCopernicusRecord(reader,manifest,key,stop)->VerifyAll(stop);
  }
  if(checkpoint) checkpoint();
  return Publish(stage,root/key.RecordName(),stop);
}
}  // namespace

FileTerrainDirectory::FileTerrainDirectory(fs::path root,std::function<void()> checkpoint)
  :m_checkpoint(std::move(checkpoint))
{
  if(m_checkpoint) m_checkpoint();
  if(!fs::is_directory(fs::symlink_status(root))) throw std::invalid_argument("Invalid DEM root");
  m_root=fs::canonical(root);
  if(m_root==m_root.root_path()) throw std::invalid_argument("Invalid DEM root");
  auto lockPath=m_root;
  lockPath+=".exploresense-dem.lock";
  if(!IsMissing(lockPath) && !PlainFile(lockPath)) throw std::runtime_error("Invalid DEM lock");
  m_lock=std::make_shared<detail::LocalFileLock>(lockPath);
  if(!m_lock->Held()) throw std::runtime_error("DEM dataset busy");
}
std::vector<CatalogEntry> FileTerrainDirectory::List(std::size_t limit) const
{
  std::vector<CatalogEntry> result;
  for(auto const & entry:fs::directory_iterator(m_root))
  {
    if(m_checkpoint) m_checkpoint();
    if(result.size()>=limit) throw std::runtime_error("DEM inventory limit");
    auto const regular=PlainFile(entry.path());
    result.push_back({AsciiName(entry.path()),regular ? fs::file_size(entry.path()) : 0,regular});
  }
  return result;
}
std::shared_ptr<IHeightBlockReader const> FileTerrainDirectory::Open(std::string const & name) const
{
  if(m_checkpoint) m_checkpoint();
  if(!CanonicalName(name)) throw std::invalid_argument("Invalid DEM resource name");
  auto const path=m_root/name;
  if(IsMissing(path)) return {};
  return OpenLocal(path,m_lock,name=="dataset.esd" ? CopernicusManifest::kMaxBytes :
                                                   CopernicusImportGrid::kMaxFileBytes,m_checkpoint);
}
TerrainPublication InitializeTerrainDataset(fs::path const & root,CopernicusManifest const & manifest,
                                          std::stop_token stop)
{
  CheckCancelled(stop);
  FileTerrainDirectory directory(root);
  if(directory.Open("dataset.esd")) return TerrainPublication::AlreadyExists;
  if(!directory.List(CopernicusCatalog::kMaxEntries).empty())
    throw std::runtime_error("Nonempty uninitialized DEM root");
  NativeStage stage(StagePath(directory.Root()),CopernicusManifest::kMaxBytes);
  stage.Write(0,manifest.Bytes());
  stage.Flush();
  stage.Close();
  if(CopernicusManifest::Read(*OpenLocal(stage.Path(),{},CopernicusManifest::kMaxBytes),stop).Binding()!=
     manifest.Binding()) throw std::runtime_error("DEM manifest readback");
  return Publish(stage,directory.Root()/"dataset.esd",stop);
}
TerrainPublication PublishTerrainTile(fs::path const & root,TileKey key,IRegularNodeGrid const & grid,
                                      std::stop_token stop)
{
  CheckCancelled(stop);
  auto directory=std::make_shared<FileTerrainDirectory>(root);
  CopernicusManifest manifest=CopernicusManifest::Read(*OpenLocal(directory->Root()/"dataset.esd",{},
                                                          CopernicusManifest::kMaxBytes),stop);
  std::uint64_t used=0;
  {
    CopernicusCatalog catalog(directory,0,stop);
    if(catalog.Contains(key)) return TerrainPublication::AlreadyExists;
    used=catalog.Coverage().recordBytes;
  }
  return WriteTile(*directory,manifest,used,key,grid,stop);
}
TerrainPublication ImportTerrainTile(fs::path const & root,TileKey key,fs::path const & tiff,
                                     std::stop_token stop,std::function<void()> checkpoint)
{
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  auto directory=std::make_shared<FileTerrainDirectory>(root);
  auto const manifest=CopernicusManifest::Read(*OpenLocal(directory->Root()/"dataset.esd",{},
                                                          CopernicusManifest::kMaxBytes,checkpoint),stop);
  std::uint64_t used=0;
  {
    CopernicusCatalog catalog(directory,0,stop);
    if(checkpoint) checkpoint();
    if(catalog.Coverage().interruptedImports!=0)
      throw std::runtime_error("Review interrupted imports before continuing");
    if(catalog.Contains(key))
    {
      OpenCopernicusRecord(OpenLocal(directory->Root()/key.RecordName(),{},
          manifest.MaximumRecordBytes(key),checkpoint),manifest,key,stop)->VerifyAll(stop);
      if(checkpoint) checkpoint();
      return TerrainPublication::AlreadyExists;
    }
    used=catalog.Coverage().recordBytes;
  }
  auto const grid=CopernicusImportGrid::Read(*OpenLocal(tiff,{},CopernicusImportGrid::kMaxFileBytes,checkpoint),
      key,manifest.Product(),manifest.Layout(),stop);
  return WriteTile(*directory,manifest,used,key,grid,stop,checkpoint);
}
TerrainPublication CopyTerrainRecord(fs::path const & source,fs::path const & destination,
    TileKey key,std::stop_token stop)
{
  CheckCancelled(stop);
  if(fs::canonical(source)==fs::canonical(destination))
    throw std::invalid_argument("Cannot copy DEM record into its own dataset");
  // Nonblocking locks: reverse-direction concurrent copies fail rather
  // than deadlock. All actors must respect the existing dataset lease.
  auto from=std::make_shared<FileTerrainDirectory>(source);
  auto to=std::make_shared<FileTerrainDirectory>(destination);
  CopernicusCatalog incoming(from,0,stop),existing(to,0,stop);
  if(incoming.Manifest().Binding()!=existing.Manifest().Binding())
    throw std::invalid_argument("Different DEM manifest bindings");
  if(incoming.Coverage().interruptedImports || existing.Coverage().interruptedImports)
    throw std::runtime_error("Review interrupted DEM imports first");
  auto const record=incoming.RecordInfo(key);
  if(!record) throw std::runtime_error("Source DEM record absent");
  auto const & manifest=incoming.Manifest();
  auto input=from->Open(key.RecordName());
  if(!input || input->Size()!=record->size)
    throw std::runtime_error("Source DEM record changed");
  auto const decoded=OpenCopernicusRecord(input,manifest,key,stop);
  if(decoded->IndexHash()!=record->index) throw std::runtime_error("Source DEM index changed");
  if(auto const present=existing.RecordInfo(key))
  {
    if(*present!=*record) throw std::runtime_error("Destination DEM record conflicts");
    decoded->VerifyAll(stop);
    auto local=OpenCopernicusRecord(to->Open(key.RecordName()),manifest,key,stop);
    if(local->IndexHash()!=present->index) throw std::runtime_error("Destination DEM index changed");
    local->VerifyAll(stop);
    return TerrainPublication::AlreadyExists;
  }
  if(record->size>manifest.Budget()-existing.Coverage().recordBytes)
    throw std::runtime_error("Destination DEM quota exceeded");
  NativeStage stage(StagePath(to->Root()),record->size);
  std::array<std::uint8_t,32768> buffer{};
  for(std::uint64_t offset=0;offset<record->size;)
  {
    CheckCancelled(stop);
    auto const count=static_cast<std::size_t>(
        std::min<std::uint64_t>(buffer.size(),record->size-offset));
    auto const chunk=std::span(buffer).first(count);
    input->Read(offset,chunk);
    stage.Write(offset,chunk);
    offset+=count;
  }
  CheckCancelled(stop);
  stage.Flush();
  stage.Close();
  {
    auto reader=OpenLocal(stage.Path(),{},record->size);
    auto verified=OpenCopernicusRecord(reader,manifest,key,stop);
    if(reader->Size()!=record->size || verified->IndexHash()!=record->index)
      throw std::runtime_error("Transferred DEM record differs");
    verified->VerifyAll(stop);
  }
  return Publish(stage,to->Root()/key.RecordName(),stop);
}

// Use the same native exclusive stage/flush primitives as DEM import.
// The archive API itself remains independent of the terrain algorithms.
namespace
{
constexpr std::uint64_t kArchiveFileLimit=api::kMaxPackagePayload+
    api::kMaxPackageManifest+128ULL*1024*1024;

fs::path PackageStagePath(fs::path const & root)
{
  for(unsigned i=0;i<1024;++i)
  {
    auto path=root/(".espack-stage-"+std::to_string(i)+".tmp");
    if(IsMissing(path)) return path;
  }
  throw std::runtime_error("Too many interrupted archive stages");
}

TerrainPublication PublishWithoutReplacement(NativeStage & stage,fs::path const & target,
    std::stop_token stop)
{
  CheckCancelled(stop);
  // No cancellation after this point. Linux no-replace rename also
  // works on supporting filesystems without hard links. The fallback
  // is atomic link/unlink, never ordinary replacing rename.
#ifdef _WIN32
  if(!MoveFileExW(stage.Path().c_str(),target.c_str(),MOVEFILE_WRITE_THROUGH))
  {
    auto const error=GetLastError();
    if(error==ERROR_ALREADY_EXISTS || error==ERROR_FILE_EXISTS)
      return TerrainPublication::AlreadyExists;
    stage.Retain();
    return TerrainPublication::UnknownOutcome;
  }
  stage.Retain();
#else
#if defined(__linux__) && defined(SYS_renameat2)
  // Linux UAPI RENAME_NOREPLACE = 1. Use syscall for older libc/NDK
  // headers. Both paths are on the same selected trusted filesystem.
  constexpr unsigned kRenameNoReplace=1;
  if(syscall(SYS_renameat2,AT_FDCWD,stage.Path().c_str(),AT_FDCWD,
             target.c_str(),kRenameNoReplace)==0)
  {
    stage.Retain();
    return SyncDirectory(target.parent_path())?TerrainPublication::Published:
        TerrainPublication::UnknownOutcome;
  }
  auto const error=errno;
  if(error==EEXIST) return TerrainPublication::AlreadyExists;
  if(error!=ENOSYS && error!=EINVAL && error!=EOPNOTSUPP)
  {
    // Conservatively preserve the stage for reconciliation, including
    // possible ambiguous I/O failure. Never retry with replacing rename.
    stage.Retain();
    return TerrainPublication::UnknownOutcome;
  }
#endif
  if(link(stage.Path().c_str(),target.c_str())!=0)
  {
    if(errno==EEXIST) return TerrainPublication::AlreadyExists;
    throw std::runtime_error("Filesystem lacks safe no-replace archive publication");
  }
  stage.Retain();
  if(unlink(stage.Path().c_str())!=0) return TerrainPublication::UnknownOutcome;
#endif
  return SyncDirectory(target.parent_path())?TerrainPublication::Published:
      TerrainPublication::UnknownOutcome;
}

Sha256Digest HashResource(IHeightBlockReader const & reader,std::stop_token stop,
    std::function<void()> const & checkpoint={})
{
  portable_hash::Sha256Stream hash;
  std::array<std::uint8_t,api::kPackageTransferChunk> buffer{};
  for(std::uint64_t offset=0;offset<reader.Size();)
  {
    CheckCancelled(stop);
    auto const n=static_cast<std::size_t>(
        std::min<std::uint64_t>(buffer.size(),reader.Size()-offset));
    auto chunk=std::span(buffer).first(n);
    if(checkpoint) checkpoint();
    reader.Read(offset,chunk);hash.Update(chunk);offset+=n;
  }
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  return hash.Digest();
}
}  // namespace

MapStorageCopyResult CopyMapStorage(fs::path const & source,fs::path const & destination,
    std::stop_token stop)
{
  CheckCancelled(stop);
  if(!fs::is_directory(fs::symlink_status(source)) ||
     !fs::is_directory(fs::symlink_status(destination)))
    throw std::invalid_argument("Invalid map storage root");
  auto const from=fs::canonical(source),to=fs::canonical(destination);
  auto prefix=[](fs::path const & a,fs::path const & b) {
    auto i=a.begin(),j=b.begin();
    for(;i!=a.end() && j!=b.end() && *i==*j;++i,++j) {}
    return i==a.end();
  };
  if(from==from.root_path() || to==to.root_path() || prefix(from,to) || prefix(to,from))
    throw std::invalid_argument("Overlapping map storage roots");
  // A cooperative destination lock also excludes a reverse-direction
  // copy by another caller. The Storage owner excludes map mutations.
  detail::LocalFileLock sourceLock(from/".es-map-copy.lock");
  detail::LocalFileLock destinationLock(to/".es-map-copy.lock");
  if(!sourceLock.Held() || !destinationLock.Held())
    throw std::runtime_error("Map storage copy busy");
  struct Entry
  {
    fs::path relative;
    std::uint64_t size;
    bool identical=false;
    std::unique_ptr<NativeStage> stage;
  };
  // Only names generated by this copy primitive, in the destination
  // root or its recognized map-version directories. Other temporary
  // files belong to other operations and must never be removed here.
  auto isCopyStage=[](fs::path const & path) {
    auto const name=path.filename().u8string();
    constexpr std::u8string_view prefix=u8".es-map-copy-",suffix=u8".tmp";
    if(!name.starts_with(prefix) || !name.ends_with(suffix) ||
       name.size()<=prefix.size()+suffix.size()) return false;
    auto const digits=std::u8string_view(name).substr(prefix.size(),
        name.size()-prefix.size()-suffix.size());
    if(digits.size()>1 && digits.front()==u8'0') return false;
    std::uint64_t number=0;
    for(auto c:digits)
    {
      if(c<u8'0' || c>u8'9') return false;
      number=number*10+static_cast<unsigned>(c-u8'0');
      if(number>=2ULL*api::kMaxPackageResources) return false;
    }
    return true;
  };
  std::vector<fs::path> abandonedStages;
  auto inventory=[&](fs::path const & root,bool destinationInventory) {
    std::vector<Entry> entries;
    auto add=[&](fs::path const & relative) {
      auto const path=root/relative;
      if(!PlainFile(path))
        throw std::runtime_error("Nonregular or aliased map storage file");
      if(entries.size()>=api::kMaxPackageResources)
        throw std::runtime_error("Map storage inventory limit");
      auto const size=fs::file_size(path);
      if(size==0) throw std::runtime_error("Empty map storage file");
      entries.push_back({relative,size,false,{}});
    };
    auto list=[&](fs::path const & relative) {
      for(auto const & file:fs::directory_iterator(root/relative))
      {
        CheckCancelled(stop);
        if(file.path().extension()==".mwm") add(relative/file.path().filename());
        else if(destinationInventory && isCopyStage(file.path()))
        {
          // A hard-linked stage may indicate interrupted link/unlink
          // publication. Preserve ambiguous aliases for reconciliation.
          if(!PlainFile(file.path()))
            throw std::runtime_error("Aliased or nonregular interrupted map copy stage");
          if(abandonedStages.size()>=2ULL*api::kMaxPackageResources)
            throw std::runtime_error("Interrupted map copy stage limit");
          abandonedStages.push_back(file.path());
        }
      }
    };
    list({});
    // Preserve the downloaded country catalog used to recognize newer
    // maps after restart. Never copy a partial catalog or other settings.
    if(!IsMissing(root/"countries.txt")) add("countries.txt");
    for(auto const & entry:fs::directory_iterator(root))
    {
      CheckCancelled(stop);
      auto const name=entry.path().filename().u8string();
      if(name.empty() || name.size()>6 ||
         !std::all_of(name.begin(),name.end(),[](auto c){return c>='0' && c<='9';}))
        continue;
      if(!fs::is_directory(entry.symlink_status()))
        throw std::runtime_error("Invalid map version directory");
      list(entry.path().filename());
    }
    std::sort(entries.begin(),entries.end(),[](auto const & a,auto const & b){
      return a.relative<b.relative;
    });
    return entries;
  };
  auto entries=inventory(from,false);
  auto const destinationEntries=inventory(to,true);
  // A move is not a merge. Old retained copies can otherwise resurrect
  // a map deleted in the active root, or select a stale/newer catalog.
  for(auto const & entry:destinationEntries)
  {
    auto const it=std::lower_bound(entries.begin(),entries.end(),entry.relative,
        [](auto const & a,auto const & path){return a.relative<path;});
    if(it==entries.end() || it->relative!=entry.relative)
      throw std::runtime_error("Destination contains an unrelated map or catalog");
  }
  MapStorageCopyResult result;
  // Preflight every conflict before copying; never delete existing data.
  for(auto & entry:entries)
  {
    CheckCancelled(stop);
    auto const target=to/entry.relative;
    auto const parent=target.parent_path();
    if(!IsMissing(parent) && !fs::is_directory(fs::symlink_status(parent)))
      throw std::runtime_error("Invalid destination map directory");
    if(!IsMissing(parent) && !IsMissing(target))
    {
      if(!PlainFile(target) || fs::file_size(target)!=entry.size ||
         HashResource(*OpenLocal(from/entry.relative,{},entry.size),stop)!=
         HashResource(*OpenLocal(target,{},entry.size),stop))
        throw std::runtime_error("Conflicting destination map");
      if(!SyncExistingFile(target) || !SyncDirectory(parent))
        throw std::runtime_error("Cannot sync verified existing map");
      entry.identical=true;
      ++result.identical;
      continue;
    }
    if(entry.size>std::numeric_limits<std::uint64_t>::max()-result.copiedBytes)
      throw std::runtime_error("Map storage size overflow");
    result.copiedBytes+=entry.size;
  }
  // The source is still authoritative. All final destination files
  // passed preflight, and both cooperative locks exclude another copy.
  // Discard only abandoned single-link destination stages before the
  // space check; never remove a final map, catalog, or source file.
  std::sort(abandonedStages.begin(),abandonedStages.end(),[](auto const & a,auto const & b){
    return a.parent_path()==b.parent_path()?a<b:a.parent_path()<b.parent_path();
  });
  fs::path dirtyParent;
  for(auto const & stage:abandonedStages)
  {
    CheckCancelled(stop);
    if(!dirtyParent.empty() && dirtyParent!=stage.parent_path() && !SyncDirectory(dirtyParent))
      throw std::runtime_error("Cannot sync abandoned map copy stage cleanup");
    if(!PlainFile(stage) || !fs::remove(stage))
      throw std::runtime_error("Cannot remove abandoned map copy stage");
    dirtyParent=stage.parent_path();
  }
  if(!dirtyParent.empty() && !SyncDirectory(dirtyParent))
    throw std::runtime_error("Cannot sync abandoned map copy stage cleanup");
  if(fs::space(to).available<result.copiedBytes)
    throw std::runtime_error("Insufficient map copy space");
  std::array<std::uint8_t,api::kPackageTransferChunk> buffer{};
  std::size_t nextStage=0;
  for(auto & entry:entries)
  {
    CheckCancelled(stop);
    if(entry.identical) continue;
    auto const target=to/entry.relative;
    auto const parent=target.parent_path();
    if(IsMissing(parent))
    {
      if(!fs::create_directory(parent) || !SyncDirectory(to))
        throw std::runtime_error("Cannot create durable map directory");
    }
    if(!fs::is_directory(fs::symlink_status(parent)))
      throw std::runtime_error("Invalid destination map directory");
    auto input=OpenLocal(from/entry.relative,{},entry.size);
    if(input->Size()!=entry.size)
      throw std::runtime_error("Map source changed");
    // A region catalog can contain more than the archive stage helper's
    // 1024 slots. Monotonic names avoid quadratic directory probing.
    fs::path stagePath;
    do
    {
      if(nextStage>=2ULL*api::kMaxPackageResources)
        throw std::runtime_error("Too many interrupted map copy stages");
      stagePath=parent/(".es-map-copy-"+std::to_string(nextStage++)+".tmp");
    } while(!IsMissing(stagePath));
    entry.stage=std::make_unique<NativeStage>(stagePath,entry.size);
    portable_hash::Sha256Stream hash;
    for(std::uint64_t offset=0;offset<entry.size;)
    {
      CheckCancelled(stop);
      auto const count=static_cast<std::size_t>(std::min<std::uint64_t>(buffer.size(),entry.size-offset));
      auto chunk=std::span(buffer).first(count);
      input->Read(offset,chunk);
      hash.Update(chunk);
      entry.stage->Write(offset,chunk);
      offset+=count;
    }
    entry.stage->Flush();
    entry.stage->Close();
    auto const digest=hash.Digest();
    auto staged=OpenLocal(entry.stage->Path(),{},entry.size);
    if(staged->Size()!=entry.size || HashResource(*staged,stop)!=digest ||
       HashResource(*OpenLocal(from/entry.relative,{},entry.size),stop)!=digest)
      throw std::runtime_error("Map copy verification failed");
  }
  // No cancellation during publication: all files have been verified.
  // A filesystem failure may leave a verified subset. The old root is
  // still intact and the caller must not switch to the new one.
  CheckCancelled(stop);
  for(auto & entry:entries)
  {
    if(entry.identical) continue;
    if(PublishWithoutReplacement(*entry.stage,to/entry.relative,{})!=TerrainPublication::Published)
      throw std::runtime_error("Map copy publication needs reconciliation");
    ++result.copied;
  }
  if(!SyncDirectory(to))
    throw std::runtime_error("Map storage root sync failed");
  return result;
}

api::ResourceZip OpenResourceArchiveFile(fs::path const & path,std::stop_token stop)
{
  CheckCancelled(stop);
  auto reader=OpenLocal(path,{},kArchiveFileLimit);
  return api::ResourceZip::Open(reader->Size(),
      [reader](std::uint64_t offset,std::span<std::uint8_t> bytes){reader->Read(offset,bytes);},stop);
}

#ifndef _WIN32
namespace
{
class ArchiveDescriptor
{
public:
  explicit ArchiveDescriptor(int fd,bool writing,std::function<void()> checkpoint={})
    :m_checkpoint(std::move(checkpoint))
  {
    static_assert(sizeof(off_t)>=8,"Resource archives require 64-bit file offsets");
    if(fd<0) throw std::invalid_argument("Invalid archive descriptor");
    m_fd=fcntl(fd,F_DUPFD_CLOEXEC,0);
    if(m_fd<0) throw std::runtime_error("Cannot duplicate archive descriptor");
    try
    {
      auto const flags=fcntl(m_fd,F_GETFL);
      if(flags<0 || (writing && ((flags&O_ACCMODE)!=O_RDWR || (flags&O_APPEND))) ||
         (!writing && (flags&O_ACCMODE)==O_WRONLY))
        throw std::invalid_argument("Wrong archive descriptor access");
      m_size=CurrentSize();
      if(writing && m_size!=0)
        throw std::invalid_argument("Archive destination must be newly created and empty");
      // A regular descriptor may still be a document-provider proxy.
      // Reject nonseekable descriptors without mutating their offset.
      if(lseek(m_fd,0,SEEK_CUR)<0)
        throw std::invalid_argument("Archive descriptor is not seekable");
    }
    catch(...)
    {
      close(m_fd);m_fd=-1;throw;
    }
  }
  ~ArchiveDescriptor() {if(m_fd>=0) close(m_fd);}
  ArchiveDescriptor(ArchiveDescriptor const &)=delete;
  ArchiveDescriptor & operator=(ArchiveDescriptor const &)=delete;
  std::uint64_t Size() const {return m_size;}
  std::uint64_t CurrentSize() const
  {
    struct stat s{};
    if(fstat(m_fd,&s)!=0 || !S_ISREG(s.st_mode) || s.st_size<0 ||
       static_cast<std::uint64_t>(s.st_size)>kArchiveFileLimit)
      throw std::invalid_argument("Unsupported archive document type or size");
    return static_cast<std::uint64_t>(s.st_size);
  }
  void Read(std::uint64_t offset,std::span<std::uint8_t> bytes) const
  {
    if(offset>m_size || bytes.size()>m_size-offset)
      throw std::runtime_error("Archive descriptor read range");
    while(!bytes.empty())
    {
      if(m_checkpoint) m_checkpoint();
      auto const n=pread(m_fd,bytes.data(),std::min(bytes.size(),api::kPackageTransferChunk),
          static_cast<off_t>(offset));
      if(n<0 && errno==EINTR) continue;
      if(n<=0) throw std::runtime_error("Short archive descriptor read");
      bytes=bytes.subspan(static_cast<std::size_t>(n));offset+=static_cast<std::uint64_t>(n);
    }
  }
  void Append(std::span<std::uint8_t const> bytes)
  {
    if(bytes.size()>kArchiveFileLimit-m_size)
      throw std::runtime_error("Archive descriptor size limit");
    while(!bytes.empty())
    {
      if(m_checkpoint) m_checkpoint();
      auto const n=pwrite(m_fd,bytes.data(),std::min(bytes.size(),api::kPackageTransferChunk),
          static_cast<off_t>(m_size));
      if(n<0 && errno==EINTR) continue;
      if(n<=0) throw std::runtime_error("Short archive descriptor write");
      bytes=bytes.subspan(static_cast<std::size_t>(n));m_size+=static_cast<std::uint64_t>(n);
    }
  }
  void Flush() const
  {
    if(m_checkpoint) m_checkpoint();
    int result;
    do {result=fsync(m_fd);} while(result<0 && errno==EINTR);
    if(result!=0 || CurrentSize()!=m_size)
      throw std::runtime_error("Archive document sync or size mismatch");
  }
private:
  int m_fd=-1;
  std::uint64_t m_size=0;
  std::function<void()> m_checkpoint;
};
}
api::ResourceZip OpenResourceArchiveDescriptor(int fd,std::stop_token stop,
    std::function<void()> checkpoint)
{
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  auto reader=std::make_shared<ArchiveDescriptor>(fd,false,std::move(checkpoint));
  return api::ResourceZip::Open(reader->Size(),
      [reader](std::uint64_t offset,std::span<std::uint8_t> bytes){reader->Read(offset,bytes);},stop);
}

api::ResourceZip OpenReviewedResourceArchiveDescriptor(int fd,
    portable_hash::Sha256Digest const & manifestPin,std::stop_token stop,
    std::function<void()> checkpoint)
{
  auto archive=OpenResourceArchiveDescriptor(fd,stop,checkpoint);
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  if(portable_hash::Sha256(api::EncodeResourcePackage(archive.Manifest()))!=manifestPin)
    throw std::runtime_error("Reviewed archive manifest changed");
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  return archive;
}

namespace
{
std::uint64_t WriteResourceArchiveTo(ArchiveDescriptor & stage,api::ResourcePackage const & package,
    api::PackageResourceRead const & read,std::stop_token stop,std::function<void()> const & checkpoint)
{
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  if(stage.Size()!=0 || stage.CurrentSize()!=0)
    throw std::runtime_error("Archive destination changed during preparation");
  auto const expected=api::ResourceZipSize(package);
  auto const written=api::WriteResourceZip(package,read,
      [&](std::span<std::uint8_t const> bytes){stage.Append(bytes);},stop);
  if(written!=expected || stage.Size()!=written)
    throw std::runtime_error("Archive descriptor length mismatch");
  stage.Flush();
  auto const result=api::ResourceZip::Open(stage.Size(),
      [&stage](std::uint64_t offset,std::span<std::uint8_t> bytes){stage.Read(offset,bytes);},stop);
  if(result.Manifest()!=package) throw std::runtime_error("Archive document manifest differs");
  result.VerifyAll(stop);
  if(stage.CurrentSize()!=written) throw std::runtime_error("Archive document changed");
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  return written;
}
}
std::uint64_t WriteResourceArchiveDescriptor(int fd,api::ResourcePackage const & package,
    api::PackageResourceRead const & read,std::stop_token stop,std::function<void()> checkpoint)
{
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  ArchiveDescriptor stage(fd,true,checkpoint);
  return WriteResourceArchiveTo(stage,package,read,stop,checkpoint);
}
#endif

TerrainPublication ExportResourceArchiveFile(fs::path const & target,
    api::ResourcePackage const & package,api::PackageResourceRead const & read,std::stop_token stop)
{
  CheckCancelled(stop);
  if(!target.is_absolute() || target.filename().empty() || target.extension()!=".espack" ||
     !fs::is_directory(target.parent_path()) || fs::canonical(target.parent_path())!=target.parent_path())
    throw std::invalid_argument("Archive requires a trusted canonical destination and .espack extension");
  if(!IsMissing(target)) return TerrainPublication::AlreadyExists;
  NativeStage stage(PackageStagePath(target.parent_path()),kArchiveFileLimit);
  auto const size=api::WriteResourceZip(package,read,[&](std::span<std::uint8_t const> bytes){
    stage.Write(stage.Size(),bytes);
  },stop);
  if(stage.Size()!=size) throw std::runtime_error("Archive stage size mismatch");
  stage.Flush();stage.Close();
  {
    auto const result=OpenResourceArchiveFile(stage.Path(),stop);
    if(result.Manifest()!=package) throw std::runtime_error("Archive manifest readback differs");
    result.VerifyAll(stop);
  }
  return PublishWithoutReplacement(stage,target,stop);
}

namespace
{
struct DemExportLease
{
  std::shared_ptr<FileTerrainDirectory> directory;
  CopernicusCatalog catalog;
  explicit DemExportLease(fs::path const & root,std::stop_token stop,
      std::function<void()> const & checkpoint={})
    :directory(std::make_shared<FileTerrainDirectory>(root,checkpoint)),catalog(directory,0,stop)
  {}
};
// Review and actual preparation share the same bounded region input
// validation, including duplicate IDs. Names are metadata, not paths.
std::vector<DemArchiveRegion> DemExportRegions(
    std::span<NamedDemArchiveRegion const> regions,std::stop_token stop,
    std::function<void()> const & checkpoint)
{
  if(regions.empty() || regions.size()>api::kMaxPackageRegions)
    throw std::invalid_argument("Invalid regional archive selection");
  std::vector<DemArchiveRegion> selected;
  selected.reserve(regions.size());
  std::set<std::string> ids;
  std::size_t memberships=0;
  for(auto const & region:regions)
  {
    CheckCancelled(stop);
    if(checkpoint) checkpoint();
    if(region.selection.tiles.size()>1000000-memberships ||
       !ids.insert(region.selection.id).second)
      throw std::invalid_argument("Invalid regional archive membership");
    memberships+=region.selection.tiles.size();
    selected.push_back(region.selection);
  }
  return selected;
}

struct PreparedDemExport
{
  api::ResourcePackage package;
  DemArchivePlan plan;
};
PreparedDemExport PrepareDemExport(DemExportLease const & source,
    std::span<NamedDemArchiveRegion const> regions,CoveragePurpose purpose,
    Sha256Digest const & reviewedIdentity,Sha256Digest const & boundaryDigest,
    std::uint64_t mapVersion,std::string const & license,std::string const & attribution,
    std::stop_token stop,std::function<void()> const & checkpoint={})
{
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  if(regions.empty() || regions.size()>api::kMaxPackageRegions)
    throw std::invalid_argument("Invalid regional archive selection");
  auto const & catalog=source.catalog;
  auto const & directory=source.directory;
  if(catalog.ContentIdentity()!=reviewedIdentity)
    throw std::runtime_error("DEM export review is stale");
  auto selected=DemExportRegions(regions,stop,checkpoint);
  std::map<std::string,std::string> names;
  for(auto const & region:regions)
    names.emplace(region.selection.id,region.name);
  std::size_t membershipCount=0;
  auto plan=PlanDemArchive(catalog,selected,purpose,stop);
  if(checkpoint) checkpoint();
  if(plan.interruptedImports) throw std::runtime_error("Review interrupted DEM imports first");
  auto const & manifest=catalog.Manifest();
  bool const fine=manifest.Product()==CopernicusProduct::Glo30;
  std::string version;
  for(auto b:manifest.Binding())
  {
    version.push_back("0123456789abcdef"[b>>4]);
    version.push_back("0123456789abcdef"[b&15]);
  }
  api::ResourcePackage package{boundaryDigest,mapVersion,{},{}};
  std::map<TileKey,std::vector<std::uint32_t>,TileKeyLess> membership;
  std::vector<std::uint32_t> metadataRegions;
  // Canonical region order, preserving all actual memberships, including
  // a tile used as primary in one region and as halo in another.
  std::sort(selected.begin(),selected.end(),[](auto const & a,auto const & b){return a.id<b.id;});
  membershipCount=0;
  for(auto const & region:selected)
  {
    CheckCancelled(stop);
    auto const index=static_cast<std::uint32_t>(package.regions.size());
    package.regions.push_back({region.id,names.at(region.id)});
    if(region.tiles.empty()) continue;
    auto const coverage=PlanCoverage(catalog,region.tiles,purpose,stop);
    bool any=false;
    auto add=[&](std::span<TileKey const> keys)
    {
      for(auto key:keys)
      {
        CheckCancelled(stop);
        if(!catalog.Contains(key)) continue;
        if(++membershipCount>1000000) throw std::invalid_argument("Archive membership limit");
        membership[key].push_back(index);any=true;
      }
    };
    add(coverage.primary);add(coverage.halo);
    if(any) metadataRegions.push_back(index);
  }
  for(auto const & record:plan.records)
  {
    CheckCancelled(stop);
    auto const key=record.key.RecordName();
    auto input=directory->Open(key);
    if(!input || input->Size()!=record.info.size)
      throw std::runtime_error("DEM export record changed");
    auto decoded=OpenCopernicusRecord(input,manifest,record.key,stop);
    if(decoded->IndexHash()!=record.info.index)
      throw std::runtime_error("DEM export index changed");
    decoded->VerifyAll(stop);
    package.resources.push_back({fine?api::PackageKind::Dem30:api::PackageKind::Dem90,
        "Copernicus",key,version,license,attribution,record.info.size,
        HashResource(*input,stop,checkpoint),membership.at(record.key)});
  }
  if(membership.size()!=plan.records.size()) throw std::runtime_error("DEM export membership mismatch");
  if(plan.records.empty()) return {std::move(package),std::move(plan)};
  package.resources.push_back({fine?api::PackageKind::Dem30Metadata:api::PackageKind::Dem90Metadata,
      "Copernicus","dataset.esd",version,license,attribution,manifest.Bytes().size(),
      portable_hash::Sha256(manifest.Bytes()),std::move(metadataRegions)});
  std::sort(package.resources.begin(),package.resources.end(),[](auto const & a,auto const & b){
    return std::pair(a.kind,a.key)<std::pair(b.kind,b.key);
  });
  (void)api::ValidateResourcePackage(package);
  return {std::move(package),std::move(plan)};
}

using RegionalOutput=std::function<TerrainPublication(api::ResourcePackage const &,
    api::PackageResourceRead const &,std::stop_token)>;

TerrainPublication PublishRegionalExport(RegionalOutput const & output,api::ResourcePackage const & package,
    std::span<MapArchiveFile const * const> maps,
    FileTerrainDirectory const * fine,FileTerrainDirectory const * coarse,std::stop_token stop,
    std::function<void()> const & checkpoint={})
{
  std::shared_ptr<IHeightBlockReader const> current;
  std::size_t currentIndex=package.resources.size();
  return output(package,
      [&](std::size_t index,std::uint64_t offset,std::span<std::uint8_t> bytes){
        if(checkpoint) checkpoint();
        if(index!=currentIndex)
        {
          auto const & resource=package.resources.at(index);
          if(resource.kind==api::PackageKind::Map)
          {
            // Map is the first canonical kind. Prepared map descriptors
            // are ordered by the same region ID as their manifest entries.
            if(index>=maps.size() || maps[index]->regionId!=resource.key)
              throw std::runtime_error("Missing map export source");
            current=OpenLocal(maps[index]->path,{},resource.bytes,checkpoint);
          }
          else
          {
            bool const isFine=resource.kind==api::PackageKind::Dem30 ||
                resource.kind==api::PackageKind::Dem30Metadata;
            bool const isCoarse=resource.kind==api::PackageKind::Dem90 ||
                resource.kind==api::PackageKind::Dem90Metadata;
            auto const * directory=isFine?fine:isCoarse?coarse:nullptr;
            if(!directory) throw std::runtime_error("Missing DEM export source");
            current=directory->Open(resource.key);
          }
          currentIndex=index;
          if(!current || current->Size()!=resource.bytes)
            throw std::runtime_error("DEM export resource changed");
        }
        current->Read(offset,bytes);
      },stop);
}
RegionalOutput PathRegionalOutput(fs::path const & target)
{
  return [target](api::ResourcePackage const & package,api::PackageResourceRead const & read,
      std::stop_token stop){return ExportResourceArchiveFile(target,package,read,stop);};
}
struct PreparedMapExport
{
  api::ResourcePackage package;
  std::vector<MapArchiveFile const *> chosen;
  std::vector<std::string> missing;
  std::uint64_t bytes;
};
PreparedMapExport PrepareMapExport(
    std::span<api::PackageRegion const> regions,std::span<MapArchiveFile const> installed,
    Sha256Digest const & boundaryDigest,std::uint64_t mapVersion,std::stop_token stop,
    std::function<void()> const & checkpoint={})
{
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  if(regions.empty() || regions.size()>api::kMaxPackageRegions ||
     installed.size()>api::kMaxPackageResources || mapVersion==0)
    throw std::invalid_argument("Invalid map archive selection");
  std::map<std::string,MapArchiveFile const *> files;
  for(auto const & file:installed)
  {
    CheckCancelled(stop);
    if(!files.emplace(file.regionId,&file).second)
      throw std::invalid_argument("Duplicate map catalog identity");
  }
  api::ResourcePackage package{boundaryDigest,mapVersion,{regions.begin(),regions.end()},{}};
  std::sort(package.regions.begin(),package.regions.end(),[](auto const & a,auto const & b){
    return a.id<b.id;
  });
  MapArchiveExportResult out{TerrainPublication::AlreadyExists,{},0};
  std::vector<MapArchiveFile const *> chosen;
  for(std::size_t i=0;i<package.regions.size();++i)
  {
    CheckCancelled(stop);
    auto const & region=package.regions[i];
    if(region.id=="World" || region.id=="WorldCoasts" ||
       (i && package.regions[i-1].id==region.id))
      throw std::invalid_argument("Invalid or duplicate regional map selection");
    auto const it=files.find(region.id);
    if(it==files.end() || it->second->version!=mapVersion)
    {
      out.missing.push_back(region.id);
      continue;
    }
    auto const & file=*it->second;
    if(file.path.extension()!=".mwm" || !file.verify || file.bytes==0 ||
       file.bytes>api::kMaxPackagePayload-out.payloadBytes)
      throw std::invalid_argument("Invalid trusted map descriptor");
    if(checkpoint) checkpoint();
    auto reader=OpenLocal(file.path,{},file.bytes,checkpoint);
    if(reader->Size()!=file.bytes || !file.verify(file.path))
      throw std::runtime_error("Installed map differs from trusted catalog");
    CheckCancelled(stop);
    package.resources.push_back({api::PackageKind::Map,"CoMaps",region.id,
        std::to_string(mapVersion),"ODbL-1.0","OpenStreetMap contributors; CoMaps",
        file.bytes,HashResource(*reader,stop,checkpoint),{static_cast<std::uint32_t>(i)}});
    chosen.push_back(&file);
    out.payloadBytes+=file.bytes;
  }
  return {std::move(package),std::move(chosen),std::move(out.missing),out.payloadBytes};
}
} // namespace

MapArchiveExportResult ExportSelectedMapArchive(fs::path const & target,
    std::span<api::PackageRegion const> regions,std::span<MapArchiveFile const> installed,
    Sha256Digest const & boundaryDigest,std::uint64_t mapVersion,std::stop_token stop)
{
  auto prepared=PrepareMapExport(regions,installed,boundaryDigest,mapVersion,stop);
  if(prepared.chosen.empty()) throw std::runtime_error("No selected current maps installed");
  auto const result=PublishRegionalExport(PathRegionalOutput(target),prepared.package,prepared.chosen,nullptr,nullptr,stop);
  return {result,std::move(prepared.missing),prepared.bytes};
}

namespace
{
api::PackageResource ValidateMapArchiveInput(MapArchiveFile const & destination,
    api::ResourceZip const & archive,std::size_t index,std::stop_token stop)
{
  CheckCancelled(stop);
  auto const & path=destination.path;
  auto const & package=archive.Manifest();
  if(index>=package.resources.size() || !destination.verify || destination.bytes==0 ||
     !path.is_absolute() || path.extension()!=".mwm" ||
     !fs::is_directory(path.parent_path()) || fs::canonical(path.parent_path())!=path.parent_path())
    throw std::invalid_argument("Invalid trusted map destination");
  auto const & resource=package.resources[index];
  if(resource.kind!=api::PackageKind::Map || resource.provider!="CoMaps" ||
     resource.key!=destination.regionId || resource.version!=std::to_string(destination.version) ||
     package.mapVersion!=destination.version || resource.bytes!=destination.bytes ||
     resource.regions.size()!=1 ||
     package.regions.at(resource.regions.front()).id!=destination.regionId ||
     destination.regionId=="World" || destination.regionId=="WorldCoasts")
    throw std::invalid_argument("Archive map does not match trusted destination");
  return resource;
}

std::unique_ptr<NativeStage> VerifyMapStage(MapArchiveFile const & destination,
    api::ResourceZip const & archive,std::size_t index,api::PackageResource const & resource,
    std::stop_token stop,std::function<void()> const & checkpoint={})
{
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  auto stage=std::make_unique<NativeStage>(PackageStagePath(destination.path.parent_path()),resource.bytes);
  archive.CopyVerified(index,[&](std::span<std::uint8_t const> bytes){
    if(checkpoint) checkpoint();
    stage->Write(stage->Size(),bytes);
  },stop);
  if(checkpoint) checkpoint();
  stage->Flush();stage->Close();
  {
    auto staged=OpenLocal(stage->Path(),{},resource.bytes);
    if(staged->Size()!=resource.bytes || HashResource(*staged,stop,checkpoint)!=resource.digest)
      throw std::runtime_error("Staged map differs from archive");
    if(checkpoint) checkpoint();
    if(!destination.verify(stage->Path()))
      throw std::runtime_error("Staged map differs from trusted catalog");
  }
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  return stage;
}
} // namespace

struct PreparedMapArchive::Impl
{
  std::unique_ptr<NativeStage> stage;
  std::string regionId,catalogPin;
  fs::path target;
  std::uint64_t version,bytes;
};
PreparedMapArchive::PreparedMapArchive(std::unique_ptr<Impl> impl):m_impl(std::move(impl)) {}
PreparedMapArchive::~PreparedMapArchive()=default;
PreparedMapArchive::PreparedMapArchive(PreparedMapArchive &&) noexcept=default;
PreparedMapArchive & PreparedMapArchive::operator=(PreparedMapArchive &&) noexcept=default;

PreparedMapArchive StageMapArchiveFile(MapArchiveFile const & destination,
    api::ResourceZip const & archive,std::size_t index,std::stop_token stop,
    std::function<void()> checkpoint)
{
  auto const resource=ValidateMapArchiveInput(destination,archive,index,stop);
  if(destination.catalogPin.empty() || !IsMissing(destination.path))
    throw std::runtime_error("Split map import requires a pinned new destination");
  auto stage=VerifyMapStage(destination,archive,index,resource,stop,checkpoint);
  return PreparedMapArchive(std::make_unique<PreparedMapArchive::Impl>(
      PreparedMapArchive::Impl{std::move(stage),destination.regionId,destination.catalogPin,
          destination.path,destination.version,destination.bytes}));
}
#ifndef _WIN32
PreparedMapArchive StageMapArchiveDescriptor(MapArchiveFile const & destination,
    int fd,portable_hash::Sha256Digest const & manifestPin,std::size_t index,
    std::stop_token stop,std::function<void()> checkpoint)
{
  auto const archive=OpenReviewedResourceArchiveDescriptor(fd,manifestPin,stop,checkpoint);
  return StageMapArchiveFile(destination,archive,index,stop,checkpoint);
}
#endif

TerrainPublication PublishPreparedMapArchive(PreparedMapArchive prepared,
    MapArchiveFile const & current,std::stop_token stop)
{
  CheckCancelled(stop);
  auto const & p=prepared.m_impl;
  if(!p || !current.verify || current.catalogPin.empty() ||
     p->regionId!=current.regionId || p->catalogPin!=current.catalogPin ||
     p->target!=current.path || p->version!=current.version || p->bytes!=current.bytes)
    throw std::runtime_error("Prepared map catalog or destination changed");
  if(fs::canonical(current.path.parent_path())!=current.path.parent_path() ||
     !PlainFile(p->stage->Path()) || fs::file_size(p->stage->Path())!=p->bytes)
    throw std::runtime_error("Prepared map stage changed");
  auto const result=PublishWithoutReplacement(*p->stage,current.path,stop);
  if(result==TerrainPublication::AlreadyExists)
    throw std::runtime_error("Map destination appeared during preparation");
  return result;
}

TerrainPublication ImportMapArchiveFile(MapArchiveFile const & destination,
    api::ResourceZip const & archive,std::size_t index,std::stop_token stop)
{
  auto const resource=ValidateMapArchiveInput(destination,archive,index,stop);
  auto const & path=destination.path;
  if(!IsMissing(path))
  {
    auto existing=OpenLocal(path,{},destination.bytes);
    if(existing->Size()!=destination.bytes || HashResource(*existing,stop)!=resource.digest ||
       !destination.verify(path))
      throw std::runtime_error("Existing map conflicts with archive");
    archive.CopyVerified(index,[](std::span<std::uint8_t const>){},stop);
    return TerrainPublication::AlreadyExists;
  }
  auto stage=VerifyMapStage(destination,archive,index,resource,stop);
  auto const result=PublishWithoutReplacement(*stage,path,stop);
  if(result==TerrainPublication::AlreadyExists)
    throw std::runtime_error("Map destination appeared during publication");
  return result;
}

DemArchivePlan ReviewRegionalDemArchive(fs::path const & root,CopernicusProduct expectedProduct,
    std::span<NamedDemArchiveRegion const> regions,CoveragePurpose purpose,
    std::stop_token stop,std::function<void()> checkpoint)
{
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  auto const selected=DemExportRegions(regions,stop,checkpoint);
  DemExportLease lease(root,stop,checkpoint);
  if(lease.catalog.Manifest().Product()!=expectedProduct)
    throw std::invalid_argument("Wrong DEM review source product");
  auto plan=PlanDemArchive(lease.catalog,selected,purpose,stop);
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  return plan;
}

DemArchiveExportResult ExportSelectedDemArchive(fs::path const & root,fs::path const & target,
    std::span<NamedDemArchiveRegion const> regions,CoveragePurpose purpose,
    Sha256Digest const & reviewedIdentity,Sha256Digest const & boundaryDigest,
    std::uint64_t mapVersion,std::string const & license,std::string const & attribution,
    std::stop_token stop)
{
  DemExportLease source(root,stop);
  auto prepared=PrepareDemExport(source,regions,purpose,reviewedIdentity,boundaryDigest,mapVersion,
      license,attribution,stop);
  bool const fine=source.catalog.Manifest().Product()==CopernicusProduct::Glo30;
  if(prepared.package.resources.empty()) throw std::runtime_error("No selected DEM installed");
  auto const result=PublishRegionalExport(PathRegionalOutput(target),prepared.package,{},fine?source.directory.get():nullptr,
      fine?nullptr:source.directory.get(),stop);
  return {result,std::move(prepared.plan)};
}

CombinedDemArchiveExportResult ExportCombinedDemArchive(
    std::optional<DemArchiveSource> const & fine,std::optional<DemArchiveSource> const & coarse,
    fs::path const & target,std::span<NamedDemArchiveRegion const> regions,CoveragePurpose purpose,
    Sha256Digest const & boundaryDigest,std::uint64_t mapVersion,std::stop_token stop)
{
  auto result=ExportRegionalArchive(std::nullopt,fine,coarse,target,regions,purpose,
      boundaryDigest,mapVersion,stop);
  return {result.publication,std::move(result.demPlans)};
}

namespace
{
RegionalArchiveExportResult ExportRegionalArchiveTo(
    std::optional<std::span<MapArchiveFile const>> maps,
    std::optional<DemArchiveSource> const & fine,std::optional<DemArchiveSource> const & coarse,
    RegionalOutput const & output,std::span<NamedDemArchiveRegion const> regions,CoveragePurpose purpose,
    Sha256Digest const & boundaryDigest,std::uint64_t mapVersion,std::stop_token stop,
    std::function<void()> const & checkpoint={})
{
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  if(!maps && !fine && !coarse) throw std::invalid_argument("No selected resource kind");
  if(regions.empty() || regions.size()>api::kMaxPackageRegions)
    throw std::invalid_argument("Invalid regional selection");
  // Nonblocking cooperative leases, fixed product order. Keep both
  // sources leased through the entire preparation and final readback.
  std::optional<DemExportLease> fineLease,coarseLease;
  if(fine)
  {
    fineLease.emplace(fine->root,stop,checkpoint);
    if(fineLease->catalog.Manifest().Product()!=CopernicusProduct::Glo30)
      throw std::invalid_argument("Wrong GLO30 export source");
  }
  if(coarse)
  {
    coarseLease.emplace(coarse->root,stop,checkpoint);
    if(coarseLease->catalog.Manifest().Product()!=CopernicusProduct::Glo90)
      throw std::invalid_argument("Wrong GLO90 export source");
  }
  api::ResourcePackage package{boundaryDigest,mapVersion,{},{}};
  RegionalArchiveExportResult out{TerrainPublication::AlreadyExists,{},{},0};
  std::vector<MapArchiveFile const *> chosen;
  if(maps)
  {
    std::vector<api::PackageRegion> names;
    names.reserve(regions.size());
    for(auto const & region:regions)
    {
      CheckCancelled(stop);
      names.push_back({region.selection.id,region.name});
    }
    auto prepared=PrepareMapExport(names,*maps,boundaryDigest,mapVersion,stop,checkpoint);
    package=std::move(prepared.package);
    chosen=std::move(prepared.chosen);
    out.missingMaps=std::move(prepared.missing);
    out.mapBytes=prepared.bytes;
  }
  auto add=[&](DemExportLease const & lease,DemArchiveSource const & descriptor){
    auto prepared=PrepareDemExport(lease,regions,purpose,descriptor.reviewedIdentity,
        boundaryDigest,mapVersion,descriptor.license,descriptor.attribution,stop,checkpoint);
    if(package.regions.empty()) package.regions=std::move(prepared.package.regions);
    else if(package.regions!=prepared.package.regions)
      throw std::runtime_error("DEM export region tables differ");
    for(auto & resource:prepared.package.resources)
      package.resources.push_back(std::move(resource));
    out.demPlans.push_back(std::move(prepared.plan));
  };
  if(fine) add(*fineLease,*fine);
  if(coarse) add(*coarseLease,*coarse);
  std::sort(package.resources.begin(),package.resources.end(),[](auto const & a,auto const & b){
    return std::pair(a.kind,a.key)<std::pair(b.kind,b.key);
  });
  out.payloadBytes=api::ValidateResourcePackage(package);
  out.manifestSha256=portable_hash::Sha256(api::EncodeResourcePackage(package));
  out.publication=PublishRegionalExport(output,package,chosen,fineLease?fineLease->directory.get():nullptr,
      coarseLease?coarseLease->directory.get():nullptr,stop,checkpoint);
  return out;
}
} // namespace

RegionalArchiveExportResult ExportRegionalArchive(
    std::optional<std::span<MapArchiveFile const>> maps,
    std::optional<DemArchiveSource> const & fine,std::optional<DemArchiveSource> const & coarse,
    fs::path const & target,std::span<NamedDemArchiveRegion const> regions,
    CoveragePurpose purpose,Sha256Digest const & boundaryDigest,
    std::uint64_t mapVersion,std::stop_token stop)
{
  return ExportRegionalArchiveTo(maps,fine,coarse,PathRegionalOutput(target),regions,purpose,
      boundaryDigest,mapVersion,stop);
}
#ifndef _WIN32
RegionalArchiveExportResult ExportRegionalArchiveDescriptor(
    std::optional<std::span<MapArchiveFile const>> maps,
    std::optional<DemArchiveSource> const & fine,std::optional<DemArchiveSource> const & coarse,
    int fd,std::span<NamedDemArchiveRegion const> regions,
    CoveragePurpose purpose,Sha256Digest const & boundaryDigest,
    std::uint64_t mapVersion,std::stop_token stop,std::function<void()> checkpoint)
{
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  ArchiveDescriptor stage(fd,true,checkpoint);
  return ExportRegionalArchiveTo(maps,fine,coarse,
      [&stage,&checkpoint](api::ResourcePackage const & package,api::PackageResourceRead const & read,
          std::stop_token token){
        (void)WriteResourceArchiveTo(stage,package,read,token,checkpoint);
        return TerrainPublication::Published;
      },regions,purpose,boundaryDigest,mapVersion,stop,checkpoint);
}
#endif

namespace
{
struct ArchiveDemMetadata
{
  CopernicusManifest manifest;
  std::string version;
};
ArchiveDemMetadata ReadArchiveDemMetadata(api::ResourceZip const & archive,
    CopernicusManifest const & destination,std::stop_token stop)
{
  using api::PackageKind;
  auto const kind=destination.Product()==CopernicusProduct::Glo30?
      PackageKind::Dem30Metadata:PackageKind::Dem90Metadata;
  auto const & resources=archive.Manifest().resources;
  auto const it=std::find_if(resources.begin(),resources.end(),[&](auto const & r){
    return r.kind==kind && r.provider=="Copernicus" && r.key=="dataset.esd";
  });
  if(it==resources.end() || it->bytes>CopernicusManifest::kMaxBytes)
    throw std::invalid_argument("Missing or oversized archive DEM manifest");
  std::vector<std::uint8_t> bytes;
  archive.CopyVerified(static_cast<std::size_t>(it-resources.begin()),
      [&](std::span<std::uint8_t const> chunk){bytes.insert(bytes.end(),chunk.begin(),chunk.end());},stop);
  auto source=CopernicusManifest::Parse(bytes);
  if(!SameCopernicusModel(source,destination))
    throw std::invalid_argument("Incompatible archive DEM model");
  return {std::move(source),it->version};
}

// Compare exact source archive bytes with the installed record after
// virtually reversing the local quota binding. All native blocks are
// verified separately. No digest is trusted merely because sizes match.
Sha256Digest HashWithDemBinding(IHeightBlockReader const & reader,
    CopernicusManifest const & from,CopernicusManifest const & to,TileKey key,
    std::stop_token stop)
{
  portable_hash::Sha256Stream hash;
  std::array<std::uint8_t,api::kPackageTransferChunk> buffer{};
  for(std::uint64_t offset=0;offset<reader.Size();)
  {
    CheckCancelled(stop);
    auto const n=static_cast<std::size_t>(
        std::min<std::uint64_t>(buffer.size(),reader.Size()-offset));
    auto chunk=std::span(buffer).first(n);
    reader.Read(offset,chunk);
    if(offset==0) RebindCopernicusRecordHeader(chunk,from,to,key);
    hash.Update(chunk);offset+=n;
  }
  CheckCancelled(stop);
  return hash.Digest();
}

TerrainPublication ImportTerrainArchiveRecordLocked(std::shared_ptr<FileTerrainDirectory> const & directory,
    CopernicusCatalog const & catalog,std::uint64_t used,api::ResourceZip const & archive,
    ArchiveDemMetadata const & metadata,std::size_t index,std::stop_token stop,
    std::function<void()> const & checkpoint={})
{
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  auto const & resources=archive.Manifest().resources;
  if(index>=resources.size()) throw std::invalid_argument("Missing archive record");
  auto const & resource=resources[index];
  using api::PackageKind;
  if(resource.provider!="Copernicus" ||
     (resource.kind!=PackageKind::Dem30 && resource.kind!=PackageKind::Dem90))
    throw std::invalid_argument("Not a supported encoded Copernicus record");
  // Only the canonical tile name is used, never a path from the archive.
  auto const key=ParseRecordName(resource.key);
  auto const & manifest=catalog.Manifest();
  bool const fine=manifest.Product()==CopernicusProduct::Glo30;
  if(resource.kind!=(fine?PackageKind::Dem30:PackageKind::Dem90) ||
     resource.bytes>manifest.MaximumRecordBytes(key))
    throw std::invalid_argument("Wrong DEM product or oversized record");
  if(catalog.Coverage().interruptedImports)
    throw std::runtime_error("Review interrupted DEM imports first");
  auto const & source=metadata.manifest;
  if(resource.version!=metadata.version || resource.bytes>source.Budget())
    throw std::invalid_argument("Wrong archive DEM version or source record length");

  if(auto const present=catalog.RecordInfo(key))
  {
    if(present->size!=resource.bytes) throw std::runtime_error("Existing DEM record conflicts");
    auto local=directory->Open(key.RecordName());
    if(!local || HashWithDemBinding(*local,manifest,source,key,stop)!=resource.digest)
      throw std::runtime_error("Existing DEM record conflicts");
    OpenCopernicusRecord(local,manifest,key,stop)->VerifyAll(stop);
    archive.CopyVerified(index,[](std::span<std::uint8_t const>){},stop);
    if(checkpoint) checkpoint();
    return TerrainPublication::AlreadyExists;
  }
  if(resource.bytes>manifest.Budget()-used)
    throw std::runtime_error("Destination DEM quota exceeded");
  NativeStage stage(StagePath(directory->Root()),resource.bytes,checkpoint);
  archive.CopyVerified(index,[&](std::span<std::uint8_t const> bytes){
    if(stage.Size()==0)
    {
      // CopyVerified hashes the original bytes before this callback.
      // The first chunk contains the whole EST4 envelope.
      std::vector<std::uint8_t> first(bytes.begin(),bytes.end());
      RebindCopernicusRecordHeader(first,source,manifest,key);
      stage.Write(0,first);
    }
    else stage.Write(stage.Size(),bytes);
  },stop);
  stage.Flush();stage.Close();
  {
    auto local=OpenLocal(stage.Path(),{},resource.bytes,checkpoint);
    if(local->Size()!=resource.bytes ||
       HashWithDemBinding(*local,manifest,source,key,stop)!=resource.digest)
      throw std::runtime_error("DEM archive stage readback differs");
    OpenCopernicusRecord(local,manifest,key,stop)->VerifyAll(stop);
  }
  // Last cooperative cancellation point before irreversible publication.
  if(checkpoint) checkpoint();
  auto const result=PublishWithoutReplacement(stage,directory->Root()/key.RecordName(),stop);
  // A concurrent external writer is outside the cooperative lease contract.
  // Never claim that an unexpectedly occupied destination was verified.
  if(result==TerrainPublication::AlreadyExists)
    throw std::runtime_error("Destination DEM appeared during publication");
  return result;
}

}  // namespace

TerrainPublication ImportTerrainArchiveRecord(fs::path const & root,api::ResourceZip const & archive,
    std::size_t index,std::stop_token stop,std::function<void()> checkpoint)
{
  CheckCancelled(stop);
  auto directory=std::make_shared<FileTerrainDirectory>(root);
  CopernicusCatalog catalog(directory,0,stop);
  auto const metadata=ReadArchiveDemMetadata(archive,catalog.Manifest(),stop);
  return ImportTerrainArchiveRecordLocked(directory,catalog,catalog.Coverage().recordBytes,
      archive,metadata,index,stop,checkpoint);
}

DemBatchImportResult ImportSelectedDemArchive(fs::path const & root,api::ResourceZip const & archive,
    std::span<std::size_t const> indices,std::stop_token stop,std::function<void()> checkpoint)
{
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  if(indices.empty() || indices.size()>CopernicusCatalog::kMaxTiles)
    throw std::invalid_argument("Invalid DEM batch selection");
  auto directory=std::make_shared<FileTerrainDirectory>(root);
  CopernicusCatalog catalog(directory,0,stop);
  auto const & manifest=catalog.Manifest();
  auto const & resources=archive.Manifest().resources;
  using api::PackageKind;
  bool const fine=manifest.Product()==CopernicusProduct::Glo30;
  auto const kind=fine?PackageKind::Dem30:PackageKind::Dem90;
  if(catalog.Coverage().interruptedImports)
    throw std::runtime_error("Review interrupted DEM imports first");
  auto const metadata=ReadArchiveDemMetadata(archive,manifest,stop);
  auto const & source=metadata.manifest;
  std::uint64_t used=catalog.Coverage().recordBytes,remaining=manifest.Budget()-used;
  std::vector<bool> existing;
  existing.reserve(indices.size());
  // Preflight entire selection before any publication. No path is taken
  // from a user-controlled name without canonical tile parsing.
  for(std::size_t i=0;i<indices.size();++i)
  {
    CheckCancelled(stop);
    if(checkpoint) checkpoint();
    auto const index=indices[i];
    if(index>=resources.size() || (i && indices[i-1]>=index))
      throw std::invalid_argument("Invalid DEM batch indices");
    auto const & resource=resources[index];
    if(resource.kind!=kind || resource.provider!="Copernicus" || resource.version!=metadata.version ||
       resource.bytes>source.Budget())
      throw std::invalid_argument("Wrong DEM batch product or version");
    auto const key=ParseRecordName(resource.key);
    if(resource.bytes>manifest.MaximumRecordBytes(key))
      throw std::invalid_argument("Oversized DEM record");
    archive.CopyVerified(index,[](std::span<std::uint8_t const>){},stop);
    auto const present=catalog.RecordInfo(key);
    existing.push_back(present.has_value());
    if(present)
    {
      auto local=OpenLocal(directory->Root()/key.RecordName(),directory,
          manifest.MaximumRecordBytes(key),checkpoint);
      if(!local || present->size!=resource.bytes ||
         HashWithDemBinding(*local,manifest,source,key,stop)!=resource.digest)
        throw std::runtime_error("Existing DEM record conflicts");
      OpenCopernicusRecord(local,manifest,key,stop)->VerifyAll(stop);
    }
    else
    {
      if(resource.bytes>remaining) throw std::runtime_error("DEM batch quota exceeded");
      remaining-=resource.bytes;
    }
  }
  CheckCancelled(stop);
  if(checkpoint) checkpoint();
  DemBatchImportResult out;
  out.published.reserve(indices.size());
  out.verifiedExisting.reserve(indices.size());
  for(std::size_t i=0;i<indices.size();++i)
  {
    auto const index=indices[i];
    try
    {
      CheckCancelled(stop);
      if(checkpoint) checkpoint();
      if(existing[i]) {out.verifiedExisting.push_back(index);continue;}
      auto const result=ImportTerrainArchiveRecordLocked(directory,catalog,used,archive,metadata,index,stop,checkpoint);
      if(result==TerrainPublication::UnknownOutcome)
      {
        out.state=DemBatchState::UnknownOutcome;out.stoppedAt=index;return out;
      }
      if(result!=TerrainPublication::Published)
        throw std::runtime_error("Unexpected DEM batch publication state");
      used+=resources[index].bytes;
      out.published.push_back(index);
    }
    catch(std::exception const & error)
    {
      out.state=stop.stop_requested()?DemBatchState::Cancelled:DemBatchState::Failed;
      out.stoppedAt=index;out.error=error.what();return out;
    }
  }
  return out;
}

api::ReferenceResource CopernicusAwsResource(CopernicusProduct product,TileKey key)
{
  std::string provider,code;
  switch(product)
  {
  case CopernicusProduct::Glo30: provider="copernicus-aws-30"; code="10"; break;
  case CopernicusProduct::Glo90: provider="copernicus-aws-90"; code="30"; break;
  default: throw std::invalid_argument("Unknown Copernicus product");
  }
  auto const name=key.RecordName();
  return {api::ReferenceKind::Terrain,provider,"2021-Copernicus_DSM_COG_"+code+"_"+
      name.substr(0,3)+"_00_"+name.substr(3,4)+"_00_DEM"};
}
TerrainDownloadResult DownloadCopernicusTile(fs::path const & root,TileKey key,api::ReferenceGate & gate,
    std::optional<Sha256Digest> expectedDigest,std::stop_token stop)
{
  using api::FetchStatus;
  CheckCancelled(stop);
  auto directory=std::make_shared<FileTerrainDirectory>(root);
  auto const manifest=CopernicusManifest::Read(*OpenLocal(directory->Root()/"dataset.esd",{},
      CopernicusManifest::kMaxBytes),stop);
  if(manifest.Layout()!=CopernicusLayout::CroppedCog || manifest.Release()!=u"2021 AWS")
    throw std::invalid_argument("Wrong AWS dataset identity");
  auto const attribution=std::u16string(u"produced using Copernicus WorldDEM-")+
      (manifest.Product()==CopernicusProduct::Glo30 ? u"30" : u"90")+
      u" \u00a9 DLR e.V. 2010-2014 and \u00a9 Airbus Defence and Space GmbH 2014-2018 "
      u"provided under COPERNICUS by the European Union and ESA; all rights reserved. "
      u"Source: https://registry.opendata.aws/copernicus-dem/";
  if(manifest.Attribution()!=attribution) throw std::invalid_argument("Wrong AWS attribution");
  std::uint64_t used=0;
  {
    CopernicusCatalog catalog(directory,0,stop);
    if(catalog.Contains(key))
    {
      OpenCopernicusRecord(directory->Open(key.RecordName()),manifest,key,stop)->VerifyAll(stop);
      return {FetchStatus::Ok,TerrainPublication::AlreadyExists,{}};
    }
    used=catalog.Coverage().recordBytes;
  }
  auto const resource=CopernicusAwsResource(manifest.Product(),key);
  auto const size=gate.SizeOf(resource);
  if(!size) return {FetchStatus::Denied,{},{}};
  if(*size==0 || *size>CopernicusImportGrid::kMaxFileBytes)
    return {FetchStatus::InvalidRange,{},{}};
  auto const remaining=manifest.Budget()-used;
  auto const reserve=std::min(remaining,manifest.MaximumRecordBytes(key));
  if(reserve==0 || fs::space(directory->Root()).available<*size+reserve)
    throw std::runtime_error("Insufficient DEM staging space");
  NativeStage download(StagePath(directory->Root()),*size);
  portable_hash::Sha256Stream hash;
  constexpr std::size_t chunk=256*1024;
  for(std::uint64_t offset=0;offset<*size;)
  {
    CheckCancelled(stop);
    auto const n=static_cast<std::size_t>(std::min<std::uint64_t>(chunk,*size-offset));
    auto result=gate.Read(resource,offset,n);
    CheckCancelled(stop);
    if(result.status!=FetchStatus::Ok) return {result.status,{},{}};
    if(result.bytes.size()!=n) return {FetchStatus::InvalidResponse,{},{}};
    download.Write(offset,result.bytes);
    hash.Update(result.bytes);
    offset+=n;
  }
  auto const digest=hash.Digest();
  if(expectedDigest && *expectedDigest!=digest) return {FetchStatus::InvalidResponse,{},{}};
  download.Flush();
  download.Close();
  auto reader=OpenLocal(download.Path(),{},*size);
  if(reader->Size()!=*size) throw std::runtime_error("DEM scratch length changed");
  // Independently hash staged bytes before decoding; never allocate a whole
  // compressed TIFF merely for its checksum.
  portable_hash::Sha256Stream verified;
  std::vector<std::uint8_t> buffer(chunk);
  for(std::uint64_t offset=0;offset<*size;)
  {
    CheckCancelled(stop);
    auto const n=static_cast<std::size_t>(std::min<std::uint64_t>(buffer.size(),*size-offset));
    auto part=std::span(buffer).first(n);
    reader->Read(offset,part);
    verified.Update(part);
    offset+=n;
  }
  if(verified.Digest()!=digest) throw std::runtime_error("DEM scratch checksum mismatch");
  auto const grid=CopernicusImportGrid::Read(*reader,key,manifest.Product(),manifest.Layout(),stop);
  reader.reset();
  auto const publication=WriteTile(*directory,manifest,used,key,grid,stop);
  return {FetchStatus::Ok,publication,digest};
}
Egm2008Grid OpenInstalledGeoid(fs::path const & file,std::stop_token stop)
{
  CheckCancelled(stop);
  return Egm2008Grid::ReadResource(*OpenLocal(file,{},36+Egm2008Grid::kSampleBytes+
      Egm2008Grid::kMaxHeader),stop);
}
namespace
{
class GeoidRangeReader final : public IHeightBlockReader
{
public:
  GeoidRangeReader(std::shared_ptr<IHeightBlockReader const> file,
      std::uint64_t offset,std::uint64_t length)
    : m_file(std::move(file)),m_offset(offset),m_length(length)
  {
    if(offset>m_file->Size() || length>m_file->Size()-offset)
      throw std::invalid_argument("Geoid package range outside file");
  }
  std::uint64_t Size() const override { return m_length; }
  void Read(std::uint64_t offset,std::span<std::uint8_t> bytes) const override
  {
    if(offset>m_length || bytes.size()>m_length-offset)
      throw std::runtime_error("Geoid package read outside resource");
    m_file->Read(m_offset+offset,bytes);
  }
private:
  std::shared_ptr<IHeightBlockReader const> m_file;
  std::uint64_t m_offset,m_length;
};
}
Egm2008Grid OpenGeoidRange(fs::path const & package,std::uint64_t offset,
    std::uint64_t length,Sha256Digest const & pgmDigest,std::stop_token stop)
{
  CheckCancelled(stop);
  if(length<36+Egm2008Grid::kSampleBytes ||
     length>36+Egm2008Grid::kSampleBytes+Egm2008Grid::kMaxHeader)
    throw std::invalid_argument("Invalid bundled geoid length");
  GeoidRangeReader const range(OpenLocal(package,{},
      static_cast<std::uint64_t>(std::numeric_limits<std::streamoff>::max())),offset,length);
  std::array<std::uint8_t,36> header{};
  range.Read(0,header);
  if(!std::equal(pgmDigest.begin(),pgmDigest.end(),header.begin()+4))
    throw std::runtime_error("Bundled geoid digest mismatch");
  // Installed application package is immutable for the process lifetime.
  // ReadResource checks the same envelope and hashes every PGM byte.
  return Egm2008Grid::ReadResource(range,stop);
}
}  // namespace exploresense::platform
