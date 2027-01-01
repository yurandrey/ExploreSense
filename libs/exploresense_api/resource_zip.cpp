// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/resource_zip.hpp"
#include <zlib.h>
#include <algorithm>
#include <array>
#include <stdexcept>
#include <string_view>
#include <utility>

namespace exploresense::api
{
namespace
{
using Bytes=std::vector<std::uint8_t>;
constexpr std::uint64_t kMaxZipBytes=kMaxPackagePayload+kMaxPackageManifest+128ULL*1024*1024;
constexpr std::uint64_t kFooterBytes=98;
[[noreturn]] void InvalidZip() {throw std::invalid_argument("Invalid ESPM1 ZIP64 container");}
void CancelZip(std::stop_token stop)
{
  if(stop.stop_requested()) throw std::runtime_error("Resource archive cancelled");
}
void Put(Bytes & b,std::uint64_t v,unsigned count)
{
  for(unsigned i=0;i<count;++i) b.push_back(static_cast<std::uint8_t>(v>>(8*i)));
}
void Name(Bytes & b,std::string_view s)
{
  for(char c:s) b.push_back(static_cast<std::uint8_t>(c));
}
std::uint64_t Get(std::span<std::uint8_t const> b,std::size_t p,unsigned n)
{
  if(p>b.size() || n>b.size()-p) InvalidZip();
  std::uint64_t v=0;
  for(unsigned i=0;i<n;++i) v|=static_cast<std::uint64_t>(b[p+i])<<(8*i);
  return v;
}
Bytes Local(std::string_view name)
{
  Bytes b;
  Put(b,0x04034b50,4);Put(b,45,2);Put(b,8,2);Put(b,0,2);
  Put(b,0,2);Put(b,33,2);Put(b,0,4);
  Put(b,0xffffffff,4);Put(b,0xffffffff,4);
  Put(b,name.size(),2);Put(b,20,2);Name(b,name);
  Put(b,1,2);Put(b,16,2);Put(b,0,8);Put(b,0,8);
  return b;
}
Bytes Descriptor(std::uint64_t size,std::uint32_t crc)
{
  Bytes b;Put(b,0x08074b50,4);Put(b,crc,4);Put(b,size,8);Put(b,size,8);return b;
}
Bytes Central(std::string_view name,std::uint64_t size,std::uint32_t crc,std::uint64_t offset)
{
  Bytes b;
  Put(b,0x02014b50,4);Put(b,0x032d,2);Put(b,45,2);Put(b,8,2);Put(b,0,2);
  Put(b,0,2);Put(b,33,2);Put(b,crc,4);
  Put(b,0xffffffff,4);Put(b,0xffffffff,4);
  Put(b,name.size(),2);Put(b,28,2);Put(b,0,2);Put(b,0,2);Put(b,0,2);
  Put(b,0x81a40000,4);Put(b,0xffffffff,4);Name(b,name);
  Put(b,1,2);Put(b,24,2);Put(b,size,8);Put(b,size,8);Put(b,offset,8);
  return b;
}
Bytes Footer(std::uint64_t count,std::uint64_t centralSize,std::uint64_t centralOffset)
{
  Bytes b;
  Put(b,0x06064b50,4);Put(b,44,8);Put(b,0x032d,2);Put(b,45,2);
  Put(b,0,4);Put(b,0,4);Put(b,count,8);Put(b,count,8);
  Put(b,centralSize,8);Put(b,centralOffset,8);
  Put(b,0x07064b50,4);Put(b,0,4);Put(b,centralOffset+centralSize,8);Put(b,1,4);
  Put(b,0x06054b50,4);Put(b,0,2);Put(b,0,2);Put(b,0xffff,2);Put(b,0xffff,2);
  Put(b,0xffffffff,4);Put(b,0xffffffff,4);Put(b,0,2);return b;
}
std::uint32_t UpdateCrc(std::uint32_t previous,std::span<std::uint8_t const> bytes)
{
  return static_cast<std::uint32_t>(crc32(previous,bytes.data(),static_cast<uInt>(bytes.size())));
}
struct CheckedRead
{
  std::uint64_t size;
  PackageReadAt const & read;
  void Into(std::uint64_t offset,std::span<std::uint8_t> bytes) const
  {
    if(offset>size || bytes.size()>size-offset) InvalidZip();
    if(!bytes.empty()) read(offset,bytes);
  }
  Bytes At(std::uint64_t offset,std::size_t count) const
  {
    if(offset>size || count>size-offset) InvalidZip();
    Bytes b(count);Into(offset,b);return b;
  }
  void Expect(std::uint64_t offset,Bytes const & expected) const
  {
    if(At(offset,expected.size())!=expected) InvalidZip();
  }
};
} // namespace

std::uint64_t ResourceZipSize(ResourcePackage const & package)
{
  auto const manifest=EncodeResourcePackage(package);
  std::uint64_t total=kFooterBytes+manifest.size();
  auto const overhead=[](std::string const & name){
    return Local(name).size()+Descriptor(0,0).size()+Central(name,0,0,0).size();
  };
  total+=overhead(kPackageManifestEntry);
  for(std::size_t i=0;i<package.resources.size();++i)
    total+=package.resources[i].bytes+overhead(PackagePayloadEntry(i));
  if(total>kMaxZipBytes) InvalidZip();
  return total;
}

std::uint64_t WriteResourceZip(ResourcePackage const & package,
    PackageResourceRead const & read,PackageAppend const & append,std::stop_token stop)
{
  CancelZip(stop);
  if(!read || !append) InvalidZip();
  auto const manifest=EncodeResourcePackage(package);
  std::uint64_t position=0;
  auto emit=[&](std::span<std::uint8_t const> bytes)
  {
    CancelZip(stop);
    if(bytes.size()>kMaxZipBytes-position) InvalidZip();
    append(bytes);position+=bytes.size();
  };
  struct Written {std::uint64_t offset,size;std::uint32_t crc;};
  std::vector<Written> written;
  written.reserve(package.resources.size()+1);
  auto add=[&](std::string const & name,std::uint64_t size,
      std::function<void(std::uint64_t,std::span<std::uint8_t>)> const & source,
      portable_hash::Sha256Digest const & expected)
  {
    auto const offset=position;
    emit(Local(name));
    std::array<std::uint8_t,kPackageTransferChunk> buffer{};
    portable_hash::Sha256Stream hash;
    std::uint32_t crc=0;
    for(std::uint64_t done=0;done<size;)
    {
      CancelZip(stop);
      auto const count=static_cast<std::size_t>(std::min<std::uint64_t>(buffer.size(),size-done));
      auto chunk=std::span(buffer).first(count);
      source(done,chunk);hash.Update(chunk);crc=UpdateCrc(crc,chunk);
      emit(chunk);done+=count;
    }
    if(hash.Digest()!=expected) throw std::runtime_error("Resource changed during archive export");
    emit(Descriptor(size,crc));written.push_back({offset,size,crc});
  };
  add(kPackageManifestEntry,manifest.size(),[&](std::uint64_t at,std::span<std::uint8_t> out){
    std::copy_n(manifest.data()+static_cast<std::size_t>(at),out.size(),out.data());
  },portable_hash::Sha256(manifest));
  for(std::size_t i=0;i<package.resources.size();++i)
  {
    auto const & r=package.resources[i];
    add(PackagePayloadEntry(i),r.bytes,[&](std::uint64_t at,std::span<std::uint8_t> out){
      read(i,at,out);
    },r.digest);
  }
  auto const start=position;
  for(std::size_t i=0;i<written.size();++i)
  {
    auto const & w=written[i];
    emit(Central(i==0?kPackageManifestEntry:PackagePayloadEntry(i-1),w.size,w.crc,w.offset));
  }
  emit(Footer(written.size(),position-start,start));
  CancelZip(stop);
  return position;
}

ResourceZip ResourceZip::Open(std::uint64_t size,PackageReadAt read,std::stop_token stop)
{
  CancelZip(stop);
  if(!read || size<kFooterBytes || size>kMaxZipBytes) InvalidZip();
  CheckedRead const input{size,read};
  auto const footer=input.At(size-kFooterBytes,static_cast<std::size_t>(kFooterBytes));
  auto const count=Get(footer,32,8),cdSize=Get(footer,40,8),cdOffset=Get(footer,48,8);
  if(count<2 || count>kMaxPackageResources+1 || cdSize>count*128 ||
     cdOffset>size-kFooterBytes || cdSize!=size-kFooterBytes-cdOffset ||
     footer!=Footer(count,cdSize,cdOffset)) InvalidZip();
  ResourceZip out;
  out.m_entries.reserve(static_cast<std::size_t>(count-1));
  std::uint64_t local=0,central=cdOffset;
  for(std::size_t i=0;i<static_cast<std::size_t>(count);++i)
  {
    CancelZip(stop);
    auto const name=i==0?std::string(kPackageManifestEntry):PackagePayloadEntry(i-1);
    auto const centralLength=Central(name,0,0,0).size();
    if(central>size-kFooterBytes || centralLength>size-kFooterBytes-central) InvalidZip();
    auto const c=input.At(central,centralLength);
    auto const length=Get(c,46+name.size()+4,8);
    auto const crc=static_cast<std::uint32_t>(Get(c,16,4));
    if(c!=Central(name,length,crc,local) || length==0 ||
       (i==0 && length>kMaxPackageManifest) || length>kMaxPackagePayload) InvalidZip();
    auto const h=Local(name);
    if(local>cdOffset || h.size()>cdOffset-local) InvalidZip();
    input.Expect(local,h);
    auto const data=local+h.size();
    if(length>cdOffset-data || 24>cdOffset-data-length) InvalidZip();
    input.Expect(data+length,Descriptor(length,crc));
    local=data+length+24;central+=centralLength;
    if(i==0)
    {
      auto const manifest=input.At(data,static_cast<std::size_t>(length));
      if(UpdateCrc(0,manifest)!=crc) InvalidZip();
      out.m_package=DecodeResourcePackage(manifest);
      if(out.m_package.resources.size()+1!=count) InvalidZip();
    }
    else
    {
      if(out.m_package.resources[i-1].bytes!=length) InvalidZip();
      out.m_entries.push_back({data,length,crc});
    }
  }
  if(local!=cdOffset || central!=size-kFooterBytes) InvalidZip();
  out.m_read=std::move(read);
  CancelZip(stop);
  return out;
}

void ResourceZip::CopyVerified(std::size_t index,PackageAppend const & append,std::stop_token stop) const
{
  CancelZip(stop);
  if(index>=m_entries.size() || !append) InvalidZip();
  auto const & e=m_entries[index];
  std::array<std::uint8_t,kPackageTransferChunk> buffer{};
  portable_hash::Sha256Stream hash;
  std::uint32_t crc=0;
  for(std::uint64_t done=0;done<e.size;)
  {
    CancelZip(stop);
    auto const count=static_cast<std::size_t>(std::min<std::uint64_t>(buffer.size(),e.size-done));
    auto chunk=std::span(buffer).first(count);
    m_read(e.offset+done,chunk);hash.Update(chunk);crc=UpdateCrc(crc,chunk);
    CancelZip(stop);append(chunk);done+=count;
  }
  if(crc!=e.crc || hash.Digest()!=m_package.resources[index].digest)
    throw std::runtime_error("Resource archive payload checksum mismatch");
  CancelZip(stop);
}
void ResourceZip::VerifyAll(std::stop_token stop) const
{
  CancelZip(stop);
  for(std::size_t i=0;i<m_entries.size();++i)
    CopyVerified(i,[](std::span<std::uint8_t const>){},stop);
}
} // namespace exploresense::api
