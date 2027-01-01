// SPDX-License-Identifier: GPL-3.0-or-later
#include "storage/resource_regions.hpp"
#include "storage/country_info_getter.hpp"
#include "storage/storage.hpp"

#include <set>
#include <stdexcept>

namespace storage
{
ResourceRegionSelection ResolveResourceRegions(Storage const & storage,
    CountryInfoReader const & boundaries,std::span<CountryId const> selected,
    std::stop_token stop)
{
  constexpr std::size_t kMaxNodes=65536,kMaxMemberships=1000000;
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
    if(visited.size()>kMaxNodes || !storage.IsNode(id))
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
  ResourceRegionSelection out{storage.GetCurrentDataVersion(),
      {leaves.begin(),leaves.end()},{}};
  std::size_t memberships=0;
  for(auto const & id:out.leafIds)
  {
    terrain::CheckCancelled(stop);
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
    out.demRegions.push_back({id,std::move(tiles)});
  }
  terrain::CheckCancelled(stop);
  return out;
}
}  // namespace storage
