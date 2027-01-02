// SPDX-License-Identifier: GPL-3.0-or-later
#include "storage/resource_regions.hpp"
#include "storage/country_info_getter.hpp"
#include "storage/storage.hpp"
#include "coding/sha1.hpp"
#include "platform/platform.hpp"
#include "defines.hpp"

#include <algorithm>
#include <array>

#include <set>
#include <stdexcept>

namespace storage
{
CountriesVec ResolveResourceLeaves(Storage const & storage,
    std::span<CountryId const> selected,std::stop_token stop)
{
  constexpr std::size_t kMaxNodes=65536;
  if(selected.empty() || selected.size()>kMaxNodes)
    throw std::invalid_argument("Invalid resource region selection");
  terrain::CheckCancelled(stop);
  CountriesVec pending(selected.begin(),selected.end());
  std::set<CountryId> visited,leaves;
  while(!pending.empty())
  {
    terrain::CheckCancelled(stop);
    auto id=std::move(pending.back());pending.pop_back();
    if(!visited.insert(id).second) continue;
    if(visited.size()>kMaxNodes || id=="World" || id=="WorldCoasts" || !storage.IsNode(id))
      throw std::invalid_argument("Unknown or excessive resource regions");
    if(storage.IsLeaf(id)) leaves.insert(id);
    else
    {
      CountriesVec children;
      storage.GetChildren(id,children);
      if(children.empty() || children.size()>kMaxNodes-pending.size())
        throw std::invalid_argument("Invalid resource region hierarchy");
      pending.insert(pending.end(),children.begin(),children.end());
    }
  }
  if(leaves.empty()) throw std::invalid_argument("No resource region leaves");
  terrain::CheckCancelled(stop);
  return {leaves.begin(),leaves.end()};
}

namespace
{
void ValidateResourceLeaves(std::span<CountryId const> leaves,std::stop_token stop)
{
  terrain::CheckCancelled(stop);
  if(leaves.empty() || leaves.size()>exploresense::api::kMaxPackageRegions ||
     !std::is_sorted(leaves.begin(),leaves.end()) ||
     std::adjacent_find(leaves.begin(),leaves.end())!=leaves.end())
    throw std::invalid_argument("Invalid canonical resource leaves");
  for(auto const & id:leaves)
  {
    terrain::CheckCancelled(stop);
    if(id.empty() || id=="World" || id=="WorldCoasts")
      throw std::invalid_argument("Invalid regional geometry ID");
  }
}

std::vector<terrain::DemArchiveRegion> ResolveGeometry(
    CountryInfoReader const & boundaries,std::span<CountryId const> leaves,std::stop_token stop,
    std::function<void()> const & checkpoint={})
{
  constexpr std::size_t kMaxMemberships=1000000;
  ValidateResourceLeaves(leaves,stop);
  std::vector<terrain::DemArchiveRegion> out;
  out.reserve(leaves.size());
  std::size_t memberships=0;
  for(auto const & id:leaves)
  {
    terrain::CheckCancelled(stop);
    if(checkpoint) checkpoint();
    auto const index=boundaries.GetRegionId(id);
    if(index==CountryInfoGetterBase::kInvalidId)
      throw std::runtime_error("Missing packed boundary for selected map region");
    auto const regions=boundaries.LoadRegionsFromDisk(index);
    std::vector<terrain::RegionMapPolygon> polygons;
    std::size_t vertices=0;
    for(auto const & region:regions)
    {
      terrain::CheckCancelled(stop);
      if(region.Size()>2000000-vertices)
        throw std::invalid_argument("Excessive packed region vertices");
      vertices+=region.Size();
      auto & polygon=polygons.emplace_back();
      polygon.reserve(region.Size());
      for(auto const & point:region.Data())
      {
        terrain::CheckCancelled(stop);
        polygon.push_back({point.x,point.y});
      }
    }
    auto tiles=terrain::RegionPolygonTiles(polygons,stop);
    if(tiles.size()>kMaxMemberships-memberships)
      throw std::invalid_argument("Excessive resource tile memberships");
    memberships+=tiles.size();
    out.push_back({id,std::move(tiles)});
  }
  terrain::CheckCancelled(stop);
  return out;
}
}  // namespace

ResourceRegionGeometry ResolveResourceGeometry(Platform const & platform,
    std::span<CountryId const> leaves,std::stop_token stop,std::function<void()> checkpoint)
{
  if(checkpoint) checkpoint();
  ValidateResourceLeaves(leaves,stop);
  // No writable override or second path lookup. The bundled resource
  // is immutable for the running application.
  ModelReaderPtr source(platform.GetReader(PACKED_POLYGONS_FILE,"r"));
  auto const size=source.Size();
  if(size==0 || size>512ULL*1024*1024)
    throw std::runtime_error("Invalid packed boundary resource size");
  portable_hash::Sha256Stream hash;
  std::array<std::uint8_t,32768> buffer;
  for(std::uint64_t offset=0;offset<size;)
  {
    terrain::CheckCancelled(stop);
    if(checkpoint) checkpoint();
    auto const count=static_cast<std::size_t>(std::min<std::uint64_t>(buffer.size(),size-offset));
    source.Read(offset,buffer.data(),count);
    hash.Update(std::span<std::uint8_t const>(buffer.data(),count));
    offset+=count;
  }
  terrain::CheckCancelled(stop);
  auto reader=CountryInfoReader::CreateFromImmutableResource(source);
  auto regions=ResolveGeometry(*reader,leaves,stop,checkpoint);
  if(checkpoint) checkpoint();
  return {hash.Digest(),std::move(regions)};
}

ResourceRegionSelection ResolveResourceRegions(Storage const & storage,
    CountryInfoReader const & boundaries,std::span<CountryId const> selected,
    std::stop_token stop)
{
  auto leaves=ResolveResourceLeaves(storage,selected,stop);
  auto regions=ResolveGeometry(boundaries,leaves,stop);
  return {storage.GetCurrentDataVersion(),std::move(leaves),std::move(regions)};
}

namespace
{
bool IsRegionalLeaf(Storage const & storage,CountryId const & id)
{
  return id!="World" && id!="WorldCoasts" && storage.IsNode(id) && storage.IsLeaf(id);
}
}
exploresense::platform::MapArchiveFile DescribeMapArchiveDestination(Storage const & storage,
    CountryId const & leaf,std::filesystem::path const & path)
{
  if(!IsRegionalLeaf(storage,leaf) || storage.GetCurrentDataVersion()<=0)
    throw std::invalid_argument("Unknown current regional map");
  auto const & country=storage.GetCountryFile(leaf);
  auto const sha=country.GetSha1();
  auto const bytes=country.GetRemoteSize();
  if(bytes==0 || sha.empty())
    throw std::runtime_error("Missing trusted map catalog checksum");
  return {leaf,path,static_cast<std::uint64_t>(storage.GetCurrentDataVersion()),bytes,
      [sha](std::filesystem::path const & file){
        auto const utf8=file.u8string();
        return coding::SHA1::CalculateBase64(std::string(utf8.begin(),utf8.end()))==sha;
      },sha};
}

MapArchiveSelection ResolveMapArchiveSelection(Storage const & storage,
    std::span<CountryId const> selectedLeaves,std::stop_token stop)
{
  if(selectedLeaves.empty() || selectedLeaves.size()>exploresense::api::kMaxPackageRegions ||
     storage.GetCurrentDataVersion()<=0)
    throw std::invalid_argument("Invalid map archive leaf selection");
  std::set<CountryId> leaves(selectedLeaves.begin(),selectedLeaves.end());
  MapArchiveSelection out{static_cast<std::uint64_t>(storage.GetCurrentDataVersion()),{},{}};
  for(auto const & id:leaves)
  {
    terrain::CheckCancelled(stop);
    if(!IsRegionalLeaf(storage,id))
      throw std::invalid_argument("Map archive requires known regional leaf");
    NodeAttrs attrs;
    storage.GetNodeAttrs(id,attrs);
    out.regions.push_back({id,attrs.m_nodeLocalName.empty()?id:attrs.m_nodeLocalName});
    auto file=storage.GetLatestLocalFile(id);
    if(!file || file->IsInBundle() || !file->OnDisk(MapFileType::Map) ||
       file->GetVersion()!=storage.GetCurrentDataVersion() ||
       attrs.m_status!=NodeStatus::OnDisk)
      continue;
    auto descriptor=DescribeMapArchiveDestination(storage,id,
        std::filesystem::u8path(file->GetPath(MapFileType::Map)));
    if(file->GetSize(MapFileType::Map)!=descriptor.bytes)
      throw std::runtime_error("Map size differs from current catalog");
    out.installed.push_back(std::move(descriptor));
  }
  terrain::CheckCancelled(stop);
  return out;
}
}  // namespace storage
