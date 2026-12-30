// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_platform/file_record_storage.hpp"
#include "portable_hash/sha256.hpp"

#include <algorithm>
#include <cerrno>
#include <fstream>
#include <limits>
#include <set>
#include <utility>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#else
#include <fcntl.h>
#include <sys/file.h>
#include <unistd.h>
#endif

namespace exploresense::platform
{
namespace fs=std::filesystem;
using namespace api;
namespace
{
constexpr std::uint64_t kMaxRecordBytes=16*1024*1024;
constexpr std::uint64_t kMaxOverhead=4+8+1+128+4+32;
constexpr char kLock[]=".owner";
constexpr char kStage[]=".stage";
using Bytes=std::vector<std::uint8_t>;

bool ValidKey(std::string_view key)
{
  return !key.empty() && key.size()<=128 && key!="." && key!=".." &&
      std::all_of(key.begin(),key.end(),[](char c) {
        return (c>='a' && c<='z') || (c>='A' && c<='Z') ||
               (c>='0' && c<='9') || c=='_' || c=='-' || c=='.';
      });
}
std::string Name(std::string_view key)
{
  auto const digest=portable_hash::Sha256(std::span(
      reinterpret_cast<std::uint8_t const *>(key.data()),key.size()));
  std::string name;
  name.reserve(68);
  for(auto b:digest)
  {
    name.push_back("0123456789abcdef"[b>>4]);
    name.push_back("0123456789abcdef"[b&15]);
  }
  return name+".esr";
}
bool Missing(std::error_code const & ec)
{
  return ec==std::errc::no_such_file_or_directory;
}
RecordStatus Type(fs::path const & path)
{
  std::error_code ec;
  auto const status=fs::symlink_status(path,ec);
  if(Missing(ec) || (!ec && status.type()==fs::file_type::not_found)) return RecordStatus::Missing;
  if(ec) return RecordStatus::Io;
  return fs::is_regular_file(status) ? RecordStatus::Ok : RecordStatus::Invalid;
}
Bytes Encode(std::string_view key,RecordVersion version,std::span<std::uint8_t const> payload)
{
  Bytes result;
  result.reserve(payload.size()+static_cast<std::size_t>(kMaxOverhead));
  result={'E','S','R','S'};
  for(int shift=56;shift>=0;shift-=8) result.push_back(static_cast<std::uint8_t>(version>>shift));
  result.push_back(static_cast<std::uint8_t>(key.size()));
  for(char c:key) result.push_back(static_cast<std::uint8_t>(c));
  for(int shift=24;shift>=0;shift-=8) result.push_back(static_cast<std::uint8_t>(payload.size()>>shift));
  result.insert(result.end(),payload.begin(),payload.end());
  auto const digest=portable_hash::Sha256(result);
  result.insert(result.end(),digest.begin(),digest.end());
  return result;
}
struct DiskRecord
{
  RecordStatus status;
  std::string key;
  std::optional<Record> record;
};
DiskRecord ReadDisk(fs::path const & path,std::uint64_t limit)
{
  auto const type=Type(path);
  if(type!=RecordStatus::Ok) return {type,{},{}};
  std::error_code ec;
  auto const size=fs::file_size(path,ec);
  if(ec) return {RecordStatus::Io,{},{}};
  if(size<50 || size>limit+kMaxOverhead) return {RecordStatus::Invalid,{},{}};
  Bytes bytes(static_cast<std::size_t>(size));
  std::ifstream in(path,std::ios::binary);
  if(!in || !in.read(reinterpret_cast<char *>(bytes.data()),static_cast<std::streamsize>(bytes.size())))
    return {RecordStatus::Io,{},{}};
  if(in.peek()!=std::char_traits<char>::eof() || in.bad()) return {RecordStatus::Io,{},{}};
  auto const body=std::span<std::uint8_t const>(bytes).first(bytes.size()-32);
  auto const hash=portable_hash::Sha256(body);
  if(!std::equal(hash.begin(),hash.end(),bytes.end()-32) ||
     bytes[0]!='E' || bytes[1]!='S' || bytes[2]!='R' || bytes[3]!='S')
    return {RecordStatus::Invalid,{},{}};
  RecordVersion version=0;
  for(std::size_t i=4;i<12;++i) version=(version<<8)|bytes[i];
  std::size_t const n=bytes[12];
  if(version==0 || n==0 || n>128 || body.size()<17+n) return {RecordStatus::Invalid,{},{}};
  std::string key(reinterpret_cast<char const *>(bytes.data()+13),n);
  if(!ValidKey(key) || path.filename()!=fs::path(Name(key))) return {RecordStatus::Invalid,{},{}};
  std::uint64_t payloadSize=0;
  for(std::size_t i=13+n;i<17+n;++i) payloadSize=(payloadSize<<8)|bytes[i];
  if(payloadSize>limit || payloadSize!=body.size()-17-n) return {RecordStatus::Invalid,{},{}};
  auto const payload=body.subspan(17+n);
  return {RecordStatus::Ok,std::move(key),Record{version,Bytes(payload.begin(),payload.end())}};
}

#ifdef _WIN32
RecordStatus LastWriteError()
{
  auto const err=GetLastError();
  return err==ERROR_DISK_FULL || err==ERROR_HANDLE_DISK_FULL ? RecordStatus::NoSpace : RecordStatus::Io;
}
RecordStatus Stage(fs::path const & path,std::span<std::uint8_t const> bytes)
{
  auto h=CreateFileW(path.c_str(),GENERIC_WRITE,0,nullptr,CREATE_NEW,
                     FILE_ATTRIBUTE_NORMAL,nullptr);
  if(h==INVALID_HANDLE_VALUE) return LastWriteError();
  DWORD written=0;
  auto result=RecordStatus::Ok;
  if(!WriteFile(h,bytes.data(),static_cast<DWORD>(bytes.size()),&written,nullptr))
    result=LastWriteError();
  else if(written!=bytes.size()) result=RecordStatus::Io;
  else if(!FlushFileBuffers(h)) result=LastWriteError();
  if(!CloseHandle(h) && result==RecordStatus::Ok) result=RecordStatus::Io;
  return result;
}
bool Publish(fs::path const & from,fs::path const & to)
{
  // No COPY_ALLOWED: this is a same-volume replacement, not copy/delete.
  return MoveFileExW(from.c_str(),to.c_str(),MOVEFILE_REPLACE_EXISTING|MOVEFILE_WRITE_THROUGH)!=0;
}
// The write-through replacement above is the Windows acknowledgement.
// Windows does not provide the POSIX directory-fsync contract here.
bool SyncDirectory(fs::path const &) { return true; }
#else
RecordStatus LastWriteError()
{
  return errno==ENOSPC || errno==EDQUOT ? RecordStatus::NoSpace : RecordStatus::Io;
}
bool Sync(int fd)
{
  int result;
  do { result=fsync(fd); } while(result<0 && errno==EINTR);
  return result==0;
}
RecordStatus Stage(fs::path const & path,std::span<std::uint8_t const> bytes)
{
  int const fd=open(path.c_str(),O_WRONLY|O_CREAT|O_EXCL|O_CLOEXEC|O_NOFOLLOW,0600);
  if(fd<0) return LastWriteError();
  auto result=RecordStatus::Ok;
  while(!bytes.empty())
  {
    auto const n=write(fd,bytes.data(),bytes.size());
    if(n<0 && errno==EINTR) continue;
    if(n<0) { result=LastWriteError(); break; }
    if(n==0) { result=RecordStatus::Io; break; }
    bytes=bytes.subspan(static_cast<std::size_t>(n));
  }
  if(result==RecordStatus::Ok && !Sync(fd)) result=LastWriteError();
  if(close(fd)!=0 && result==RecordStatus::Ok) result=RecordStatus::Io;
  return result;
}
bool Publish(fs::path const & from,fs::path const & to)
{
  // std::filesystem::rename invokes the OS rename operation, not copy.
  std::error_code ec;
  fs::rename(from,to,ec);
  return !ec;
}
bool SyncDirectory(fs::path const & path)
{
  int const fd=open(path.c_str(),O_RDONLY|O_DIRECTORY|O_CLOEXEC|O_NOFOLLOW);
  if(fd<0) return false;
  bool const synced=Sync(fd);
  return close(fd)==0 && synced;
}
#endif
}  // namespace

struct FileRecordStorage::Lock
{
#ifdef _WIN32
  HANDLE handle=INVALID_HANDLE_VALUE;
  explicit Lock(fs::path const & path)
    : handle(CreateFileW(path.c_str(),GENERIC_READ|GENERIC_WRITE,0,nullptr,OPEN_ALWAYS,
                         FILE_ATTRIBUTE_NORMAL,nullptr)) {}
  bool Held() const { return handle!=INVALID_HANDLE_VALUE; }
  ~Lock() { if(Held()) CloseHandle(handle); }
#else
  int fd=-1;
  explicit Lock(fs::path const & path)
  {
    fd=open(path.c_str(),O_RDWR|O_CREAT|O_CLOEXEC|O_NOFOLLOW,0600);
    if(fd>=0 && flock(fd,LOCK_EX|LOCK_NB)!=0) { close(fd); fd=-1; }
  }
  bool Held() const { return fd>=0; }
  ~Lock() { if(Held()) close(fd); }
#endif
};
FileRecordStorage::FileRecordStorage(fs::path directory,FileRecordLimits limits)
  : m_directory(std::move(directory)),m_limits(limits)
{
  if(limits.maxRecords==0 || limits.maxRecords>65536 || limits.maxRecordBytes==0 ||
     limits.maxRecordBytes>kMaxRecordBytes || limits.maxRecordBytes>limits.capacityBytes)
  {
    m_status=RecordStatus::Invalid;
    return;
  }
  std::error_code ec;
  if(!fs::is_directory(fs::symlink_status(m_directory,ec)))
  {
    m_status=ec ? RecordStatus::Io : RecordStatus::Invalid;
    return;
  }
  // Stabilize relative paths for the lifetime of the owner.
  m_directory=fs::absolute(m_directory,ec);
  if(ec) return;
  auto const lockType=Type(m_directory/kLock);
  if(lockType!=RecordStatus::Ok && lockType!=RecordStatus::Missing)
  {
    m_status=lockType;
    return;
  }
  m_lock=std::make_unique<Lock>(m_directory/kLock);
  if(!m_lock->Held()) { m_status=RecordStatus::Conflict; return; }
  m_status=Scan();
}
FileRecordStorage::~FileRecordStorage()=default;
fs::path FileRecordStorage::Path(std::string_view key) const { return m_directory/Name(key); }
RecordStatus FileRecordStorage::Scan()
{
  std::set<RecordVersion> versions;
  RecordVersion maxVersion=0;
  try
  {
    for(auto const & entry:fs::directory_iterator(m_directory))
    {
      auto const name=entry.path().filename();
      if(name==kLock || name==kStage)
      {
        if(Type(entry.path())!=RecordStatus::Ok) return RecordStatus::Invalid;
        continue;
      }
      if(m_index.size()>=m_limits.maxRecords) return RecordStatus::NoSpace;
      auto disk=ReadDisk(entry.path(),m_limits.maxRecordBytes);
      if(disk.status!=RecordStatus::Ok) return disk.status;
      auto const & record=*disk.record;
      auto const size=static_cast<std::uint64_t>(record.bytes.size());
      if(size>m_limits.capacityBytes-m_used) return RecordStatus::NoSpace;
      if(!versions.insert(record.version).second ||
         !m_index.emplace(disk.key,Metadata{record.version,size}).second) return RecordStatus::Invalid;
      maxVersion=std::max(maxVersion,record.version);
      m_used+=size;
    }
  }
  catch(fs::filesystem_error const &) { return RecordStatus::Io; }
  auto const stage=Type(m_directory/kStage);
  if(stage!=RecordStatus::Missing)
  {
    if(stage!=RecordStatus::Ok) return stage;
    std::error_code ec;
    // Stage never authorizes publication. Discard only the reserved private
    // stage after validating all committed records.
    if(!fs::remove(m_directory/kStage,ec) || ec) return RecordStatus::Io;
  }
  if(!SyncDirectory(m_directory)) return RecordStatus::Io;
  m_next=maxVersion==std::numeric_limits<RecordVersion>::max() ? 0 : maxVersion+1;
  return RecordStatus::Ok;
}
ReadRecordResult FileRecordStorage::ReadRecord(std::string_view key) const
{
  if(!ValidKey(key)) return {RecordStatus::Invalid,{}};
  if(m_status!=RecordStatus::Ok) return {m_status,{}};
  auto const it=m_index.find(key);
  auto disk=ReadDisk(Path(key),m_limits.maxRecordBytes);
  if(it==m_index.end())
    return {disk.status==RecordStatus::Ok ? RecordStatus::Invalid : disk.status,{}};
  if(disk.status!=RecordStatus::Ok)
    return {disk.status==RecordStatus::Missing ? RecordStatus::Invalid : disk.status,{}};
  if(disk.key!=key || disk.record->version!=it->second.version ||
     disk.record->bytes.size()!=it->second.size) return {RecordStatus::Invalid,{}};
  return {RecordStatus::Ok,std::move(disk.record)};
}
WriteRecordResult FileRecordStorage::ReplaceRecord(std::string_view key,RecordVersion expected,
                                                  std::span<std::uint8_t const> bytes)
{
  if(!ValidKey(key) || bytes.size()>m_limits.maxRecordBytes) return {RecordStatus::Invalid,{}};
  if(m_status!=RecordStatus::Ok) return {m_status,{}};
  if(m_next==0) return {RecordStatus::Io,{}};
  auto const current=ReadRecord(key);
  if(current.status!=RecordStatus::Ok && current.status!=RecordStatus::Missing)
    return {current.status,{}};
  auto const version=current.record ? current.record->version : RecordVersion{0};
  if(version!=expected) return {RecordStatus::Conflict,{}};
  if((!current.record && m_index.size()>=m_limits.maxRecords) ||
     bytes.size()>m_limits.capacityBytes-m_used) return {RecordStatus::NoSpace,{}};
  auto const stage=m_directory/kStage;
  auto const target=Path(key);
  auto const encoded=Encode(key,m_next,bytes);
  if(Type(stage)!=RecordStatus::Missing) { m_status=RecordStatus::Io; return {m_status,{}}; }
  auto const staged=Stage(stage,encoded);
  if(staged!=RecordStatus::Ok)
  {
    std::error_code ec;
    fs::remove(stage,ec);
    if(ec) m_status=RecordStatus::Io;
    return {staged,{}};
  }
  // From this point even an error is treated as an uncertain publication.
  // Never delete/replace the target to repair a failed rename.
  m_status=RecordStatus::Io;
  if(!Publish(stage,target) || !SyncDirectory(m_directory)) return {RecordStatus::UnknownOutcome,{}};
  auto const published=m_next++;
  auto const previous=current.record ? static_cast<std::uint64_t>(current.record->bytes.size()) : 0;
  m_index.insert_or_assign(std::string(key),Metadata{published,static_cast<std::uint64_t>(bytes.size())});
  m_used=m_used-previous+bytes.size();
  m_status=RecordStatus::Ok;
  return {RecordStatus::Ok,published};
}
}  // namespace exploresense::platform
