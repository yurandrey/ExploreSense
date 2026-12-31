// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_platform/file_terrain_cache.hpp"
#include "exploresense_platform/local_file_ops.hpp"
#include <algorithm>
#include <string>
#include <utility>
#include <fstream>
#include <limits>
#include <stdexcept>
#include <string_view>

namespace exploresense::platform
{
namespace fs=std::filesystem;
namespace
{
using Cache=FileTerrainCache;
using Digest=Cache::Digest;
using Bytes=Cache::Bytes;
constexpr char kHex[]="0123456789abcdef";
constexpr char kStage[]=".stage";
constexpr char kOwner[]=".owner";
std::string Hex(std::span<std::uint8_t const> bytes)
{
  std::string s;
  s.reserve(bytes.size()*2);
  for(auto b:bytes) { s.push_back(kHex[b>>4]);s.push_back(kHex[b&15]); }
  return s;
}
int Digit(char c)
{
  if(c>='0' && c<='9') return c-'0';
  if(c>='a' && c<='f') return c-'a'+10;
  throw std::runtime_error("Invalid cache filename");
}
Digest ParseDigest(std::string_view s)
{
  if(s.size()!=64) throw std::runtime_error("Invalid cache digest");
  Digest d{};
  for(std::size_t i=0;i<d.size();++i)
    d[i]=static_cast<std::uint8_t>(Digit(s[2*i])*16+Digit(s[2*i+1]));
  return d;
}
std::string AgeName(std::uint64_t age)
{
  std::string s(16,'0');
  for(int i=15;i>=0;--i) { s[static_cast<std::size_t>(i)]=kHex[age&15];age>>=4; }
  return s;
}
struct Name { Digest generation,key;std::uint64_t age; };
Name ParseName(std::string const & s)
{
  if(s.size()!=150 || s[64]!='-' || s[81]!='-' || !s.ends_with(".esc"))
    throw std::runtime_error("Unexpected cache directory entry");
  std::uint64_t age=0;
  for(std::size_t i=65;i<81;++i) age=(age<<4)|static_cast<std::uint64_t>(Digit(s[i]));
  if(age==0) throw std::runtime_error("Invalid cache age");
  return {ParseDigest(std::string_view(s).substr(0,64)),
          ParseDigest(std::string_view(s).substr(82,64)),age};
}
void RequirePlain(fs::path const & path)
{
  if(!fs::is_regular_file(fs::symlink_status(path)) || fs::hard_link_count(path)!=1)
    throw std::runtime_error("Cache entry not a plain file");
}
void Delete(fs::path const & path)
{
  if(!fs::remove(path)) throw std::runtime_error("Cache removal failed");
}
Bytes Encode(Digest const & generation,Digest const & key,std::span<std::uint8_t const> payload)
{
  Bytes b{'E','S','C','4'};
  b.reserve(Cache::kOverhead+payload.size());
  b.insert(b.end(),generation.begin(),generation.end());
  b.insert(b.end(),key.begin(),key.end());
  b.insert(b.end(),payload.begin(),payload.end());
  auto const hash=portable_hash::Sha256(b);
  b.insert(b.end(),hash.begin(),hash.end());
  return b;
}
std::optional<Bytes> Read(fs::path const & path,Digest const & generation,Digest const & key,
    std::uint64_t size)
{
  RequirePlain(path);
  if(size<Cache::kOverhead || size>Cache::kOverhead+Cache::kMaxPayload || fs::file_size(path)!=size)
    return {};
  Bytes b(static_cast<std::size_t>(size));
  std::ifstream in(path,std::ios::binary);
  if(!in.read(reinterpret_cast<char *>(b.data()),static_cast<std::streamsize>(b.size())) ||
     in.peek()!=std::char_traits<char>::eof() || in.bad()) return {};
  if(b[0]!='E' || b[1]!='S' || b[2]!='C' || b[3]!='4' ||
     !std::equal(generation.begin(),generation.end(),b.begin()+4) ||
     !std::equal(key.begin(),key.end(),b.begin()+36)) return {};
  auto const hash=portable_hash::Sha256(std::span<std::uint8_t const>(b).first(b.size()-32));
  if(!std::equal(hash.begin(),hash.end(),b.end()-32)) return {};
  return Bytes(b.begin()+68,b.end()-32);
}
}  // namespace

struct FileTerrainCache::Lock : detail::LocalFileLock
{ using detail::LocalFileLock::LocalFileLock; };

FileTerrainCache::FileTerrainCache(fs::path directory,Digest generation,std::uint64_t limit)
  : m_directory(std::move(directory)),m_generation(generation),m_limit(limit)
{
  if(limit>kMaxLimit) throw std::invalid_argument("Terrain cache limit");
  try
  {
    if(!fs::is_directory(fs::symlink_status(m_directory))) return;
    m_directory=fs::canonical(m_directory);
    auto const owner=m_directory/kOwner;
    if(fs::symlink_status(owner).type()!=fs::file_type::not_found) RequirePlain(owner);
    m_lock=std::make_unique<Lock>(owner);
    if(!m_lock->Held()) return;
    // On Windows the exclusive owner handle forbids reopening for link-count
    // inspection. The owner was validated before opening (trusted directory).
    Scan();
    Trim(0,0);
    m_ready=true;
  }
  catch(std::exception const &) { m_ready=false; }
}
FileTerrainCache::~FileTerrainCache()=default;
fs::path FileTerrainCache::Path(std::uint64_t age,Digest const & key) const
{ return m_directory/(Hex(m_generation)+"-"+AgeName(age)+"-"+Hex(key)+".esc"); }

void FileTerrainCache::Scan()
{
  // Validate all names/types before deleting even obsolete cache files.
  std::vector<fs::path> discard;
  std::size_t count=0;
  for(auto const & dir:fs::directory_iterator(m_directory))
  {
    if(++count>kMaxEntries+2) throw std::runtime_error("Cache inventory limit");
    auto const path=dir.path();
    auto const name=path.filename().string();
    if(name==kOwner) continue;
    RequirePlain(path);
    if(name==kStage) { discard.push_back(path);continue; }
    auto const n=ParseName(name);
    auto const size=fs::file_size(path);
    if(n.generation!=m_generation || size<kOverhead || size>kMaxPayload+kOverhead)
    { discard.push_back(path);continue; }
    if(!m_entries.emplace(n.age,Entry{n.key,size}).second)
      throw std::runtime_error("Duplicate cache age");
    m_age=std::max(m_age,n.age);
    m_used+=size;
  }
  // Recover duplicate keys by keeping the most recent complete filename.
  for(auto it=m_entries.rbegin();it!=m_entries.rend();++it)
    if(!m_byKey.emplace(it->second.key,it->first).second)
      discard.push_back(Path(it->first,it->second.key));
  for(auto it=m_entries.begin();it!=m_entries.end();)
  {
    if(m_byKey.at(it->second.key)!=it->first)
    { m_used-=it->second.bytes;it=m_entries.erase(it); }
    else ++it;
  }
  for(auto const & path:discard) Delete(path);
}
std::uint64_t FileTerrainCache::NextAge()
{
  if(m_age==std::numeric_limits<std::uint64_t>::max()) throw std::runtime_error("Cache age exhausted");
  return ++m_age;
}
void FileTerrainCache::Remove(Entries::iterator it)
{
  Delete(Path(it->first,it->second.key));
  m_used-=it->second.bytes;
  m_byKey.erase(it->second.key);
  m_entries.erase(it);
}
void FileTerrainCache::Trim(std::uint64_t incoming,std::size_t count)
{
  while(!m_entries.empty() &&
        (m_used>m_limit-incoming || m_entries.size()>kMaxEntries-count))
    Remove(m_entries.begin());
}
bool FileTerrainCache::SetLimit(std::uint64_t bytes)
{
  if(!m_ready || bytes>kMaxLimit) return false;
  try { m_limit=bytes;Trim(0,0);return true; }
  catch(std::exception const &) { m_ready=false;return false; }
}
std::optional<FileTerrainCache::Bytes> FileTerrainCache::Get(Digest const & key)
{
  if(!m_ready || m_limit==0) return {};
  try
  {
    auto const hit=m_byKey.find(key);
    if(hit==m_byKey.end()) return {};
    auto const it=m_entries.find(hit->second);
    auto const old=Path(it->first,key);
    auto bytes=Read(old,m_generation,key,it->second.bytes);
    if(!bytes) { Remove(it);return {}; }
    auto const age=NextAge();
    fs::rename(old,Path(age,key));
    auto node=m_entries.extract(it);
    node.key()=age;
    m_entries.insert(std::move(node));
    hit->second=age;
    return bytes;
  }
  catch(std::exception const &) { m_ready=false;return {}; }
}
bool FileTerrainCache::Put(Digest const & key,std::span<std::uint8_t const> payload)
{
  if(!m_ready || payload.size()>kMaxPayload || payload.size()+kOverhead>m_limit) return false;
  auto const hit=Get(key);
  if(hit) return std::ranges::equal(*hit,payload);
  if(!m_ready) return false;
  auto const stage=m_directory/kStage;
  try
  {
    auto bytes=Encode(m_generation,key,payload);
    Trim(bytes.size(),1);
    auto const age=NextAge();
    // Only the cooperative private owner may create stage. It never
    // becomes a hit before close + rename. No fsync: data is disposable.
    if(fs::symlink_status(stage).type()!=fs::file_type::not_found)
      throw std::runtime_error("Unexpected cache stage");
    std::ofstream out(stage,std::ios::binary|std::ios::out|std::ios::trunc);
    out.write(reinterpret_cast<char const *>(bytes.data()),static_cast<std::streamsize>(bytes.size()));
    out.close();
    if(!out) throw std::runtime_error("Cache write failed");
    fs::rename(stage,Path(age,key));
    m_entries.emplace(age,Entry{key,bytes.size()});
    m_byKey.emplace(key,age);
    m_used+=bytes.size();
    return true;
  }
  catch(std::exception const &) { m_ready=false;return false; }
}
}  // namespace exploresense::platform
