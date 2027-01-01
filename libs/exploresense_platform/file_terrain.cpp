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
#include <stdexcept>
#include <utility>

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

FileTerrainDirectory::FileTerrainDirectory(fs::path root)
{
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
    if(result.size()>=limit) throw std::runtime_error("DEM inventory limit");
    auto const regular=PlainFile(entry.path());
    result.push_back({AsciiName(entry.path()),regular ? fs::file_size(entry.path()) : 0,regular});
  }
  return result;
}
std::shared_ptr<IHeightBlockReader const> FileTerrainDirectory::Open(std::string const & name) const
{
  if(!CanonicalName(name)) throw std::invalid_argument("Invalid DEM resource name");
  auto const path=m_root/name;
  if(IsMissing(path)) return {};
  return OpenLocal(path,m_lock,name=="dataset.esd" ? CopernicusManifest::kMaxBytes :
                                                   CopernicusImportGrid::kMaxFileBytes);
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
  // No cancellation after this point. POSIX link is atomic and refuses
  // an existing destination, unlike ordinary rename. On filesystems
  // without hard links, fail rather than risk replacing an existing file.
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
  if(link(stage.Path().c_str(),target.c_str())!=0)
  {
    if(errno==EEXIST) return TerrainPublication::AlreadyExists;
    throw std::runtime_error("Archive publication needs same-filesystem no-replace link support");
  }
  stage.Retain();
  if(unlink(stage.Path().c_str())!=0) return TerrainPublication::UnknownOutcome;
#endif
  return SyncDirectory(target.parent_path())?TerrainPublication::Published:
      TerrainPublication::UnknownOutcome;
}

Sha256Digest HashResource(IHeightBlockReader const & reader,std::stop_token stop)
{
  portable_hash::Sha256Stream hash;
  std::array<std::uint8_t,api::kPackageTransferChunk> buffer{};
  for(std::uint64_t offset=0;offset<reader.Size();)
  {
    CheckCancelled(stop);
    auto const n=static_cast<std::size_t>(
        std::min<std::uint64_t>(buffer.size(),reader.Size()-offset));
    auto chunk=std::span(buffer).first(n);
    reader.Read(offset,chunk);hash.Update(chunk);offset+=n;
  }
  CheckCancelled(stop);
  return hash.Digest();
}
}  // namespace

api::ResourceZip OpenResourceArchiveFile(fs::path const & path,std::stop_token stop)
{
  CheckCancelled(stop);
  auto reader=OpenLocal(path,{},kArchiveFileLimit);
  return api::ResourceZip::Open(reader->Size(),
      [reader](std::uint64_t offset,std::span<std::uint8_t> bytes){reader->Read(offset,bytes);},stop);
}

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

TerrainPublication ImportTerrainArchiveRecord(fs::path const & root,api::ResourceZip const & archive,
    std::size_t index,std::stop_token stop)
{
  CheckCancelled(stop);
  auto const & resources=archive.Manifest().resources;
  if(index>=resources.size()) throw std::invalid_argument("Missing archive record");
  auto const & resource=resources[index];
  using api::PackageKind;
  if(resource.provider!="Copernicus" ||
     (resource.kind!=PackageKind::Dem30 && resource.kind!=PackageKind::Dem90))
    throw std::invalid_argument("Not a supported encoded Copernicus record");
  // Only the canonical tile name is used, never a path from the archive.
  auto const key=ParseRecordName(resource.key);
  auto directory=std::make_shared<FileTerrainDirectory>(root);
  CopernicusCatalog catalog(directory,0,stop);
  auto const & manifest=catalog.Manifest();
  bool const fine=manifest.Product()==CopernicusProduct::Glo30;
  if(resource.kind!=(fine?PackageKind::Dem30:PackageKind::Dem90) ||
     resource.bytes>manifest.MaximumRecordBytes(key))
    throw std::invalid_argument("Wrong DEM product or oversized record");
  if(catalog.Coverage().interruptedImports)
    throw std::runtime_error("Review interrupted DEM imports first");
  // Require exact destination ESD4 metadata, including quota and model
  // provenance. Cross-binding import is not silently allowed.
  auto const metadataKind=fine?PackageKind::Dem30Metadata:PackageKind::Dem90Metadata;
  auto const it=std::find_if(resources.begin(),resources.end(),[&](auto const & r){
    return r.kind==metadataKind && r.provider==resource.provider &&
        r.key=="dataset.esd" && r.version==resource.version;
  });
  if(it==resources.end() || it->bytes!=manifest.Bytes().size() ||
     it->digest!=portable_hash::Sha256(manifest.Bytes()))
    throw std::invalid_argument("Missing or incompatible archive DEM manifest");
  std::vector<std::uint8_t> metadata;
  archive.CopyVerified(static_cast<std::size_t>(it-resources.begin()),
      [&](std::span<std::uint8_t const> bytes){metadata.insert(metadata.end(),bytes.begin(),bytes.end());},stop);
  if(metadata!=manifest.Bytes()) throw std::runtime_error("Archive DEM metadata differs");

  if(auto const present=catalog.RecordInfo(key))
  {
    if(present->size!=resource.bytes) throw std::runtime_error("Existing DEM record conflicts");
    auto local=directory->Open(key.RecordName());
    if(!local || HashResource(*local,stop)!=resource.digest)
      throw std::runtime_error("Existing DEM record conflicts");
    OpenCopernicusRecord(local,manifest,key,stop)->VerifyAll(stop);
    archive.CopyVerified(index,[](std::span<std::uint8_t const>){},stop);
    return TerrainPublication::AlreadyExists;
  }
  if(resource.bytes>manifest.Budget()-catalog.Coverage().recordBytes)
    throw std::runtime_error("Destination DEM quota exceeded");
  NativeStage stage(StagePath(directory->Root()),resource.bytes);
  archive.CopyVerified(index,[&](std::span<std::uint8_t const> bytes){
    stage.Write(stage.Size(),bytes);
  },stop);
  stage.Flush();stage.Close();
  {
    auto local=OpenLocal(stage.Path(),{},resource.bytes);
    if(local->Size()!=resource.bytes || HashResource(*local,stop)!=resource.digest)
      throw std::runtime_error("DEM archive stage readback differs");
    OpenCopernicusRecord(local,manifest,key,stop)->VerifyAll(stop);
  }
  auto const result=PublishWithoutReplacement(stage,directory->Root()/key.RecordName(),stop);
  // A concurrent external writer is outside the cooperative lease contract.
  // Never claim that an unexpectedly occupied destination was verified.
  if(result==TerrainPublication::AlreadyExists)
    throw std::runtime_error("Destination DEM appeared during publication");
  return result;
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
