// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/resource_package.hpp"
#include <algorithm>
#include <map>
#include <stdexcept>
#include <tuple>
#include <string_view>
#include <utility>

namespace exploresense::api
{
namespace
{
[[noreturn]] void Invalid() { throw std::invalid_argument("Invalid ESPM1 resource package"); }
using Bytes=std::vector<std::uint8_t>;
using Digest=portable_hash::Sha256Digest;
constexpr std::size_t kMaxMemberships=1000000;
constexpr std::size_t kMaxText=4096;
bool ValidText(std::string const & s,std::size_t limit)
{
  if(s.empty() || s.size()>limit) return false;
  // Strict UTF-8, no ASCII controls, C1 controls or surrogate scalars.
  for(std::size_t i=0;i<s.size();)
  {
    unsigned const first=static_cast<unsigned char>(s[i++]);
    unsigned code=first,n=0,minimum=0;
    if(first<128) {}
    else if(first>=0xc2 && first<=0xdf) {code=first&31;n=1;minimum=128;}
    else if(first>=0xe0 && first<=0xef) {code=first&15;n=2;minimum=2048;}
    else if(first>=0xf0 && first<=0xf4) {code=first&7;n=3;minimum=65536;}
    else return false;
    if(n>s.size()-i) return false;
    for(unsigned j=0;j<n;++j)
    {
      unsigned const next=static_cast<unsigned char>(s[i++]);
      if((next&192)!=128) return false;
      code=(code<<6)|(next&63);
    }
    if(code<minimum || code>0x10ffff || (code>=0xd800 && code<=0xdfff) ||
       code<32 || (code>=127 && code<=159)) return false;
  }
  return true;
}
bool Kind(PackageKind k)
{
  return k>=PackageKind::Map && k<=PackageKind::Dem90Metadata;
}
template<class T> auto Key(T const & r) { return std::tie(r.kind,r.provider,r.key); }
template<class T> bool ValidIdentity(T const & r)
{
  return Kind(r.kind) && ValidText(r.provider,128) && ValidText(r.key,512) &&
      ValidText(r.version,128) && r.bytes>0 && r.bytes<=kMaxPackagePayload;
}
struct Writer
{
  Bytes bytes;
  void Byte(std::uint8_t value)
  {
    if(bytes.size()>=kMaxPackageManifest-32) Invalid();
    bytes.push_back(value);
  }
  void U32(std::uint32_t v) { for(int i=24;i>=0;i-=8) Byte(static_cast<std::uint8_t>(v>>i)); }
  void U64(std::uint64_t v) { for(int i=56;i>=0;i-=8) Byte(static_cast<std::uint8_t>(v>>i)); }
  void Hash(Digest const & d) { for(auto b:d) Byte(b); }
  void Text(std::string const & s)
  {
    U32(static_cast<std::uint32_t>(s.size()));
    for(char c:s) Byte(static_cast<std::uint8_t>(c));
  }
};
struct Reader
{
  std::span<std::uint8_t const> bytes;
  std::size_t pos=0;
  std::uint8_t Byte() { if(pos==bytes.size()) Invalid(); return bytes[pos++]; }
  std::uint32_t U32()
  {
    std::uint32_t v=0;for(int i=0;i<4;++i) v=(v<<8)|Byte();return v;
  }
  std::uint64_t U64()
  {
    std::uint64_t v=0;for(int i=0;i<8;++i) v=(v<<8)|Byte();return v;
  }
  Digest Hash()
  {
    Digest d{};for(auto & b:d) b=Byte();return d;
  }
  std::string Text(std::size_t limit)
  {
    auto const n=U32();
    if(n>limit || n>bytes.size()-pos) Invalid();
    std::string s; s.reserve(n);
    for(std::uint32_t i=0;i<n;++i) s.push_back(static_cast<char>(Byte()));
    return s;
  }
};
void Cancel(std::stop_token stop)
{
  if(stop.stop_requested()) throw std::runtime_error("Resource package review cancelled");
}
} // namespace

std::uint64_t ValidateResourcePackage(ResourcePackage const & p)
{
  if(p.mapVersion==0 || p.regions.size()>kMaxPackageRegions ||
     p.resources.empty() || p.resources.size()>kMaxPackageResources) Invalid();
  for(std::size_t i=0;i<p.regions.size();++i)
  {
    auto const & region=p.regions[i];
    if(!ValidText(region.id,512) || !ValidText(region.name,512) ||
       (i && p.regions[i-1].id>=region.id)) Invalid();
  }
  std::uint64_t total=0;
  std::size_t memberships=0;
  for(std::size_t i=0;i<p.resources.size();++i)
  {
    auto const & r=p.resources[i];
    if(!ValidIdentity(r) || !ValidText(r.license,512) || !ValidText(r.attribution,kMaxText) ||
       (i && !(Key(p.resources[i-1])<Key(r))) ||
       r.bytes>kMaxPackagePayload-total ||
       r.regions.size()>kMaxMemberships-memberships ||
       (r.kind==PackageKind::Overview)!=r.regions.empty()) Invalid();
    memberships+=r.regions.size();total+=r.bytes;
    for(std::size_t j=0;j<r.regions.size();++j)
      if(r.regions[j]>=p.regions.size() || (j && r.regions[j-1]>=r.regions[j])) Invalid();
  }
  return total;
}

std::vector<std::uint8_t> EncodeResourcePackage(ResourcePackage const & p)
{
  (void)ValidateResourcePackage(p);
  Writer w;
  for(char c:std::string_view("ESPM1")) w.Byte(static_cast<std::uint8_t>(c));
  w.Hash(p.boundaryDigest);w.U64(p.mapVersion);
  w.U32(static_cast<std::uint32_t>(p.regions.size()));
  w.U32(static_cast<std::uint32_t>(p.resources.size()));
  for(auto const & region:p.regions) {w.Text(region.id);w.Text(region.name);}
  for(auto const & r:p.resources)
  {
    w.Byte(static_cast<std::uint8_t>(r.kind));
    w.Text(r.provider);w.Text(r.key);w.Text(r.version);w.Text(r.license);w.Text(r.attribution);
    w.U64(r.bytes);w.Hash(r.digest);
    w.U32(static_cast<std::uint32_t>(r.regions.size()));
    for(auto region:r.regions) w.U32(region);
  }
  auto const hash=portable_hash::Sha256(w.bytes);
  w.bytes.insert(w.bytes.end(),hash.begin(),hash.end());
  return w.bytes;
}

ResourcePackage DecodeResourcePackage(std::span<std::uint8_t const> bytes)
{
  if(bytes.size()<5+32+8+8+32 || bytes.size()>kMaxPackageManifest) Invalid();
  auto const body=bytes.first(bytes.size()-32);
  auto const hash=portable_hash::Sha256(body);
  if(!std::equal(hash.begin(),hash.end(),bytes.end()-32)) Invalid();
  Reader r{body};
  for(char c:std::string_view("ESPM1")) if(r.Byte()!=static_cast<std::uint8_t>(c)) Invalid();
  ResourcePackage p{r.Hash(),r.U64(),{},{}};
  auto const regions=r.U32(),resources=r.U32();
  if(regions>kMaxPackageRegions || resources>kMaxPackageResources || resources==0 ||
     regions>(body.size()-r.pos)/10 || resources>(body.size()-r.pos)/70) Invalid();
  p.regions.reserve(regions);p.resources.reserve(resources);
  for(std::uint32_t i=0;i<regions;++i) p.regions.push_back({r.Text(512),r.Text(512)});
  std::size_t memberships=0;
  for(std::uint32_t i=0;i<resources;++i)
  {
    PackageResource item{static_cast<PackageKind>(r.Byte()),r.Text(128),r.Text(512),
        r.Text(128),r.Text(512),r.Text(kMaxText),r.U64(),r.Hash(),{}};
    auto const count=r.U32();
    if(count>kMaxMemberships-memberships || count>(body.size()-r.pos)/4) Invalid();
    memberships+=count;
    item.regions.reserve(count);
    for(std::uint32_t j=0;j<count;++j) item.regions.push_back(r.U32());
    p.resources.push_back(std::move(item));
  }
  if(r.pos!=body.size()) Invalid();
  (void)ValidateResourcePackage(p);
  return p;
}

std::string PackagePayloadEntry(std::size_t index)
{
  if(index>=kMaxPackageResources) Invalid();
  return "payload/"+std::to_string(index)+".bin";
}

void ValidatePackageEntries(ResourcePackage const & p,std::uint64_t manifestBytes,
    std::span<PackageEntry const> entries)
{
  (void)ValidateResourcePackage(p);
  if(manifestBytes!=EncodeResourcePackage(p).size() || entries.size()!=p.resources.size()+1) Invalid();
  std::map<std::string,std::uint64_t> expected;
  expected.emplace(kPackageManifestEntry,manifestBytes);
  for(std::size_t i=0;i<p.resources.size();++i)
    expected.emplace(PackagePayloadEntry(i),p.resources[i].bytes);
  for(auto const & entry:entries)
  {
    auto const it=expected.find(entry.name);
    if(!entry.storedRegular || it==expected.end() || it->second!=entry.bytes) Invalid();
    expected.erase(it);
  }
  if(!expected.empty()) Invalid();
}

RegionalPackageSelection SelectRegionalPackageResources(ResourcePackage const & p,
    std::span<std::uint32_t const> regions,bool maps,bool dem30,bool dem90,std::stop_token stop)
{
  Cancel(stop);
  (void)ValidateResourcePackage(p);
  if(regions.empty() || regions.size()>p.regions.size() || (!maps && !dem30 && !dem90)) Invalid();
  // One bounded byte per archive region: selected bit and presence bits.
  constexpr unsigned selected=8,mapBit=1,fineBit=2,coarseBit=4;
  std::vector<std::uint8_t> flags(p.regions.size(),0);
  for(std::size_t i=0;i<regions.size();++i)
  {
    Cancel(stop);
    auto const region=regions[i];
    if(region>=flags.size() || (i && regions[i-1]>=region)) Invalid();
    flags[region]=selected;
  }
  RegionalPackageSelection out;
  std::optional<std::size_t> fineMetadata,coarseMetadata;
  for(std::size_t i=0;i<p.resources.size();++i)
  {
    Cancel(stop);
    auto const & r=p.resources[i];
    if(r.kind==PackageKind::Dem30Metadata && r.provider=="Copernicus" && r.key=="dataset.esd")
      fineMetadata=i;
    if(r.kind==PackageKind::Dem90Metadata && r.provider=="Copernicus" && r.key=="dataset.esd")
      coarseMetadata=i;
    unsigned bit=0;
    std::vector<std::size_t> * records=nullptr;
    if(maps && r.kind==PackageKind::Map) {bit=mapBit;records=&out.maps;}
    if(dem30 && r.kind==PackageKind::Dem30) {bit=fineBit;records=&out.dem30;}
    if(dem90 && r.kind==PackageKind::Dem90) {bit=coarseBit;records=&out.dem90;}
    if(!records) continue;
    bool included=false;
    for(auto region:r.regions)
    {
      Cancel(stop);
      if(flags[region]&selected)
      {
        flags[region]=static_cast<std::uint8_t>(flags[region]|bit);
        included=true;
      }
    }
    if(!included) continue;
    if(bit==mapBit)
    {
      if(r.provider!="CoMaps" || r.version!=std::to_string(p.mapVersion) ||
          r.regions.size()!=1 || r.key!=p.regions[r.regions.front()].id) Invalid();
    }
    else if(r.provider!="Copernicus") Invalid();
    records->push_back(i);
    out.payloadBytes+=r.bytes;
  }
  auto requireMetadata=[&](std::vector<std::size_t> const & records,
      std::optional<std::size_t> metadata,unsigned bit)
  {
    if(records.empty()) return std::optional<std::size_t>{};
    if(!metadata) Invalid();
    auto const & m=p.resources[*metadata];
    for(auto index:records)
    {
      Cancel(stop);
      if(p.resources[index].version!=m.version) Invalid();
    }
    // Required metadata must cover every selected region represented by
    // these records, even if it also covers other archive regions.
    for(auto region:regions)
    {
      Cancel(stop);
      if((flags[region]&bit) && !std::binary_search(m.regions.begin(),m.regions.end(),region)) Invalid();
    }
    out.payloadBytes+=m.bytes;
    return metadata;
  };
  out.dem30Metadata=requireMetadata(out.dem30,fineMetadata,fineBit);
  out.dem90Metadata=requireMetadata(out.dem90,coarseMetadata,coarseBit);
  for(auto region:regions)
  {
    Cancel(stop);
    if(maps && !(flags[region]&mapBit)) out.missing.push_back({region,PackageKind::Map});
    if(dem30 && !(flags[region]&fineBit)) out.missing.push_back({region,PackageKind::Dem30});
    if(dem90 && !(flags[region]&coarseBit)) out.missing.push_back({region,PackageKind::Dem90});
  }
  Cancel(stop);
  return out;
}

PackageImportReview ReviewPackageImport(ResourcePackage const & p,
    std::span<InstalledPackageResource const> installed,std::stop_token stop)
{
  Cancel(stop);
  (void)ValidateResourcePackage(p);
  if(installed.size()>kMaxPackageResources) Invalid();
  using Identity=std::tuple<PackageKind,std::string,std::string>;
  std::map<Identity,InstalledPackageResource const *> index;
  for(auto const & r:installed)
  {
    Cancel(stop);
    if(!ValidIdentity(r) || !index.emplace(Key(r),&r).second) Invalid();
  }
  PackageImportReview out;
  out.actions.reserve(p.resources.size());
  for(auto const & r:p.resources)
  {
    Cancel(stop);
    auto const it=index.find(Key(r));
    if(it==index.end())
    {
      out.actions.push_back(PackageImportAction::Install);out.newBytes+=r.bytes;
    }
    else if(it->second->version==r.version && it->second->bytes==r.bytes && it->second->digest==r.digest)
      out.actions.push_back(PackageImportAction::VerifyExisting);
    else
    {
      out.actions.push_back(PackageImportAction::Conflict);out.hasConflict=true;
    }
  }
  Cancel(stop);
  return out;
}
} // namespace exploresense::api
