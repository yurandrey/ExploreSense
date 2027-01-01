// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_coverage.hpp"

#include "terrain/terrain_profile.hpp"
#include "terrain/terrain_visibility.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <map>
#include <tuple>
#include <utility>
#include <numbers>
#include <set>
#include <stdexcept>

namespace terrain
{
namespace
{
using Keys = std::set<TileKey, TileKeyLess>;
constexpr double kRad = std::numbers::pi_v<double> / 180.0;
constexpr double kSubarc = 1000.0, kEpsDegrees = 1e-9, kEpsDot = 2e-14;
constexpr std::size_t kMaxCaps = 100000, kMaxCandidates = 5000000;

void Add(Keys & keys, int south, int west)
{
  if (south >= -90 && south <= 89)
    keys.emplace(south, ((west + 180) % 360 + 360) % 360 - 180);
}

std::vector<TileKey> Vector(Keys const & keys) { return {keys.begin(), keys.end()}; }

bool Intersects(Point const & center, double angle, TileKey key)
{
  double distance = 180.0;
  for (int shift = -1; shift <= 1; ++shift)
  {
    double const x = center.longitude() + 360.0 * shift;
    double const closest = std::clamp(x, static_cast<double>(key.West()),
                                     static_cast<double>(key.West() + 1));
    distance = std::min(distance, std::abs(x - closest));
  }
  double const phi = center.latitude() * kRad;
  double const a = std::sin(phi), b = std::cos(phi) * std::cos(distance * kRad);
  double const lo = key.South() * kRad, hi = (key.South() + 1) * kRad;
  double best = std::max(a * std::sin(lo) + b * std::cos(lo),
                         a * std::sin(hi) + b * std::cos(hi));
  double const optimum = std::atan2(a, b);
  if (optimum >= lo && optimum <= hi) best = std::max(best, std::hypot(a, b));
  return best + kEpsDot >= std::cos(angle);
}

void AddCap(Point const & center, double radius, Keys & result, std::size_t & candidates,
            std::stop_token stop)
{
  double const angle = radius / kEarthRadiusMeters;
  double const delta = angle / kRad;
  double const lat = center.latitude(), lon = center.longitude();
  int const s0 = std::max(-90, static_cast<int>(std::floor(lat - delta - kEpsDegrees)));
  int const s1 = std::min(89, static_cast<int>(std::floor(lat + delta + kEpsDegrees)));
  double const spread = std::abs(lat) + delta >= 90.0 - kEpsDegrees ? 180.0 :
      std::asin(std::min(1.0, std::sin(angle) / std::cos(lat * kRad))) / kRad;
  int const w0 = spread >= 180.0 ? -180 : static_cast<int>(std::floor(lon - spread - kEpsDegrees));
  int const w1 = spread >= 180.0 ? 179 : static_cast<int>(std::floor(lon + spread + kEpsDegrees));
  for (int s = s0; s <= s1; ++s)
    for (int w = w0; w <= w1; ++w)
    {
      CheckCancelled(stop);
      if (++candidates > kMaxCandidates) throw std::invalid_argument("Corridor work limit");
      TileKey const key(s, ((w + 180) % 360 + 360) % 360 - 180);
      if (!result.contains(key) && Intersects(center, angle, key))
      {
        result.insert(key);
        if (result.size() > kMaxRouteOwnerTiles) throw std::invalid_argument("Corridor tile limit");
      }
    }
}

double Snap(double value)
{
  double const nearest = std::round(value);
  return std::abs(value - nearest) < 1e-9 ? nearest : value;
}

void RowOwners(CopernicusProduct product, TileKey key, double longitude, Keys & keys)
{
  double const n = static_cast<double>(CopernicusColumns(product, key) - 1);
  double const lon = key.West() == 179 && longitude == -180.0 ? 180.0 : longitude;
  double const x = Snap((lon - key.West()) * n);
  if (!(x >= 0.0 && x <= n)) throw std::invalid_argument("Invalid COG sampling coordinate");
  if (x < n) keys.insert(key);
  if (x > n - 1.0) Add(keys, key.South(), key.West() + 1);
}
}  // namespace

std::vector<TileKey> RouteCorridorTiles(std::span<Point const> vertices, double radius,
    std::stop_token stop)
{
  if (vertices.size() < 2 || vertices.size() > kMaxProfileSamples ||
      !(radius > 0.0 && radius <= kMaxVisibilityDistanceMeters))
    throw std::invalid_argument("Invalid route corridor");
  CheckCancelled(stop);
  Keys result;
  std::size_t caps = 0, candidates = 0;
  for (std::size_t i = 1; i < vertices.size(); ++i)
  {
    CheckCancelled(stop);
    Arc const arc(vertices[i - 1], vertices[i]);
    double const length = arc.DistanceMeters();
    if (length == 0.0) continue;
    double const countValue = std::ceil(length / kSubarc);
    if (countValue > static_cast<double>(kMaxCaps - caps))
      throw std::invalid_argument("Corridor cap limit");
    auto const count = static_cast<std::size_t>(countValue);
    caps += count;
    double const capRadius = radius + length / (2.0 * static_cast<double>(count));
    for (std::size_t j = 0; j < count; ++j)
      AddCap(arc.At((static_cast<double>(j) + 0.5) / static_cast<double>(count)),
             capRadius, result, candidates, stop);
  }
  if (caps == 0) throw std::invalid_argument("Empty route geometry");
  CheckCancelled(stop);
  return Vector(result);
}

std::vector<TileKey> CroppedSampleOwners(CopernicusProduct product, Point const & point)
{
  auto const n = static_cast<double>(CopernicusRows(product) - 1);
  if (point.latitude() == -90.0) return {};
  int const south = static_cast<int>(std::ceil(point.latitude())) - 1;
  int const west = static_cast<int>(std::floor(point.longitude()));
  double const y = Snap((south + 1 - point.latitude()) * n);
  Keys keys;
  if (y == n)
  {
    if (south > -90) RowOwners(product, TileKey(south - 1, west), point.longitude(), keys);
  }
  else
  {
    double const row = std::floor(y);
    RowOwners(product, TileKey(south, west), point.longitude(), keys);
    if (y != row && row + 1.0 == n && south > -90)
      RowOwners(product, TileKey(south - 1, west), point.longitude(), keys);
  }
  return Vector(keys);
}

CoveragePlan PlanCoverage(CopernicusCatalog const & catalog, std::span<TileKey const> primary,
    CoveragePurpose purpose, std::stop_token stop)
{
  if (primary.empty() || primary.size() > CopernicusCatalog::kMaxTiles ||
      (purpose != CoveragePurpose::Interior && purpose != CoveragePurpose::Interpolation &&
       purpose != CoveragePurpose::Derivatives))
    throw std::invalid_argument("Invalid coverage request");
  CheckCancelled(stop);
  Keys main(primary.begin(), primary.end()), required = main;
  auto const & manifest = catalog.Manifest();
  auto const & inventory = catalog.Coverage();
  bool const cropped = manifest.Layout() == CopernicusLayout::CroppedCog;
  for (auto key : main)
  {
    CheckCancelled(stop);
    if (purpose == CoveragePurpose::Derivatives)
      for (int ds = -1; ds <= 1; ++ds)
        for (int dw = -1; dw <= 1; ++dw)
          Add(required, key.South() + ds, key.West() + dw);
    else if (purpose == CoveragePurpose::Interpolation && cropped)
    {
      Add(required, key.South(), key.West() + 1);
      Add(required, key.South() - 1, key.West());
      Add(required, key.South() - 1, key.West() + 1);
    }
    if (purpose != CoveragePurpose::Interior)
    {
      if (key.South() == 89) Add(required, 89, 0);
      if (key.South() == -90 && !cropped) Add(required, -90, 0);
    }
  }
  CoveragePlan plan{};
  plan.manifestBinding = manifest.Binding();
  plan.primary = Vector(main);
  plan.remainingBudget = inventory.budget - inventory.recordBytes;
  plan.interruptedImports = inventory.interruptedImports;
  for (auto key : required)
  {
    CheckCancelled(stop);
    bool const isPrimary = main.contains(key);
    if (!isPrimary) plan.halo.push_back(key);
    if (!catalog.Contains(key))
    {
      (isPrimary ? plan.missingPrimary : plan.missingHalo).push_back(key);
      auto const bytes = manifest.MaximumRecordBytes(key);
      if (bytes > std::numeric_limits<std::uint64_t>::max() - plan.missingRecordBytes)
        throw std::runtime_error("Coverage size overflow");
      plan.missingRecordBytes += bytes;
    }
  }
  CheckCancelled(stop);
  return plan;
}

CoveragePlan PlanRouteCoverage(CopernicusCatalog const & catalog, std::span<Point const> vertices,
    double radius, std::stop_token stop)
{
  if (vertices.size() < 2 || vertices.size() > kMaxProfileSamples ||
      !(radius >= 0.0 && radius <= kMaxVisibilityDistanceMeters))
    throw std::invalid_argument("Invalid route coverage");
  if (radius > 0.0)
    return PlanCoverage(catalog, RouteCorridorTiles(vertices, radius, stop),
                        CoveragePurpose::Interpolation, stop);
  // Managed download products use cropped COG. A closed grid has alternative
  // owners on boundaries, so do not silently apply the cropped owner model.
  if (catalog.Manifest().Layout() != CopernicusLayout::CroppedCog)
    throw std::invalid_argument("Profile acquisition requires cropped COG");
  auto const product = catalog.Manifest().Product();
  auto const positions = SampleProfileGeometry(std::vector<Point>(vertices.begin(), vertices.end()),
      product == CopernicusProduct::Glo30 ? 30.0 : 90.0, kMaxProfileSamples, stop);
  if (!(positions.back().distanceMeters > 0.0)) throw std::invalid_argument("Empty route geometry");
  Keys keys;
  for (auto const & position : positions)
  {
    CheckCancelled(stop);
    auto const owners = CroppedSampleOwners(product, position.point);
    keys.insert(owners.begin(), owners.end());
    if (keys.size() > kMaxRouteOwnerTiles) throw std::invalid_argument("Route tile limit");
  }
  return PlanCoverage(catalog, Vector(keys), CoveragePurpose::Interior, stop);
}
DemPointReview ReviewDemPoint(CopernicusCatalog const & catalog,Point const & point,
    std::stop_token stop)
{
  CheckCancelled(stop);
  if(catalog.Manifest().Layout()!=CopernicusLayout::CroppedCog)
    return {DemPointReadiness::UnsupportedLayout,{},{}};
  auto const product=catalog.Manifest().Product();
  auto required=CroppedSampleOwners(product,point);
  // Cropped data omits the south pole row; even where the northern
  // interpolation node exists, the positive-weight southern node is absent.
  auto const n=static_cast<double>(CopernicusRows(product)-1);
  bool const missingBoundary=point.latitude()==-90 ||
      (point.latitude()<-89 && Snap((-89-point.latitude())*n)>n-1);
  DemPointReview out{missingBoundary?DemPointReadiness::MissingBoundary:
      DemPointReadiness::RecordsPresent,std::move(required),{}};
  for(auto key:out.required)
  {
    CheckCancelled(stop);
    if(!catalog.Contains(key)) out.missing.push_back(key);
  }
  if(!missingBoundary && !out.missing.empty())
    out.readiness=DemPointReadiness::MissingRecords;
  CheckCancelled(stop);
  return out;
}

std::vector<TileKey> ObserverRadiusTiles(Point const & observer,double radius,
    std::stop_token stop)
{
  if(!(radius>=0.002 && radius<=kMaxVisibilityDistanceMeters))
    throw std::invalid_argument("Invalid observer radius");
  CheckCancelled(stop);
  Keys result;
  std::size_t candidates=0;
  AddCap(observer,radius,result,candidates,stop);
  CheckCancelled(stop);
  return Vector(result);
}

CoveragePlan PlanObserverCoverage(CopernicusCatalog const & catalog,Point const & observer,
    double radius,std::stop_token stop)
{
  return PlanCoverage(catalog,ObserverRadiusTiles(observer,radius,stop),
      CoveragePurpose::Interpolation,stop);
}

SightlineCoverage PlanSightlineCoverage(CopernicusCatalog const & catalog,
    Point const & observer,Point const & target,VisibilitySettings const & settings,
    std::stop_token stop)
{
  if(catalog.Manifest().Layout()!=CopernicusLayout::CroppedCog)
    throw std::invalid_argument("Sightline acquisition requires cropped COG");
  CheckCancelled(stop);
  Arc const arc(observer,target);
  auto const intervals=VisibilityIntervals(arc.DistanceMeters(),settings);
  Keys keys;
  bool missingBoundary=false;
  for(std::size_t i=0;i<=intervals;++i)
  {
    CheckCancelled(stop);
    auto const point=arc.At(static_cast<double>(i)/static_cast<double>(intervals));
    auto const review=ReviewDemPoint(catalog,point,stop);
    missingBoundary=missingBoundary || review.readiness==DemPointReadiness::MissingBoundary;
    keys.insert(review.required.begin(),review.required.end());
    if(keys.size()>kMaxRouteOwnerTiles) throw std::invalid_argument("Sightline tile limit");
  }
  CheckCancelled(stop);
  return {PlanCoverage(catalog,Vector(keys),CoveragePurpose::Interior,stop),
      intervals+1,missingBoundary};
}

void DemArea::Validate() const
{
  if(!(south>=-90 && north<=90 && south<north &&
       west>=-180 && west<=180 && east>=-180 && east<=180) ||
     west==east || (west==180 && east==-180))
    throw std::invalid_argument("Invalid geographic DEM area");
}

std::vector<TileKey> AreaTiles(DemArea const & area,std::stop_token stop)
{
  area.Validate();
  CheckCancelled(stop);
  // Integer edges are exact. floor/ceil gives positive-area intersection
  // without a tolerance that could accidentally request adjacent tiles.
  int const south=static_cast<int>(std::floor(area.south));
  int const north=static_cast<int>(std::ceil(area.north));
  std::vector<TileKey> out;
  auto appendRow=[&](int row,double west,double east)
  {
    if(west>=east) return;
    int const first=static_cast<int>(std::floor(west));
    int const last=static_cast<int>(std::ceil(east));
    for(int column=first;column<last;++column)
    {
      CheckCancelled(stop);
      out.emplace_back(row,column);
    }
  };
  for(int row=south;row<north;++row)
  {
    CheckCancelled(stop);
    if(area.west<area.east)
      appendRow(row,area.west,area.east);
    else
    {
      // Canonical catalog order even when the user selected across the seam.
      appendRow(row,-180,area.east);
      // Very wide wrapped intervals may touch the same one-degree tile
      // on both ends when both edges are in that tile. Avoid duplication.
      double const start=std::max(area.west,std::ceil(area.east));
      appendRow(row,start,180);
    }
  }
  CheckCancelled(stop);
  return out;
}

CoveragePlan PlanAreaCoverage(CopernicusCatalog const & catalog,DemArea const & area,
    CoveragePurpose purpose,std::stop_token stop)
{
  auto const keys=AreaTiles(area,stop);
  return PlanCoverage(catalog,keys,purpose,stop);
}

bool CoverageOffer::FitsDeviceSpace() const
{
  if(plan.RecordsPresent()) return true;
  return space.reserveBytes<=space.availableBytes &&
      plan.missingRecordBytes<=space.availableBytes-space.reserveBytes;
}

namespace
{
CoverageOffer MakeOffer(CopernicusCatalog const & catalog,CoveragePurpose purpose,
    CoveragePlan plan,CoverageSpace space,std::stop_token stop)
{
  CheckCancelled(stop);
  auto const identity=catalog.ContentIdentity();
  CheckCancelled(stop);
  return {catalog.Manifest().Product(),purpose,identity,std::move(plan),space};
}

void ValidateProductSlots(CopernicusCatalog const * glo30,CopernicusCatalog const * glo90)
{
  if((glo30 && glo30->Manifest().Product()!=CopernicusProduct::Glo30) ||
     (glo90 && glo90->Manifest().Product()!=CopernicusProduct::Glo90))
    throw std::invalid_argument("DEM coverage product slot mismatch");
}
}  // namespace

CoverageOffer ReviewCoverage(CopernicusCatalog const & catalog,
    std::span<TileKey const> primary,CoveragePurpose purpose,CoverageSpace space,
    std::stop_token stop)
{
  return MakeOffer(catalog,purpose,PlanCoverage(catalog,primary,purpose,stop),space,stop);
}

CoverageOptions ReviewAreaOptions(CopernicusCatalog const * glo30,
    CopernicusCatalog const * glo90,DemArea const & area,CoveragePurpose purpose,
    CoverageSpace space,std::stop_token stop)
{
  CheckCancelled(stop);
  ValidateProductSlots(glo30,glo90);
  if(purpose!=CoveragePurpose::Interior && purpose!=CoveragePurpose::Interpolation &&
     purpose!=CoveragePurpose::Derivatives)
    throw std::invalid_argument("Invalid coverage purpose");
  auto const keys=AreaTiles(area,stop);
  CoverageOptions out;
  if(glo30) out.glo30=ReviewCoverage(*glo30,keys,purpose,space,stop);
  if(glo90) out.glo90=ReviewCoverage(*glo90,keys,purpose,space,stop);
  CheckCancelled(stop);
  return out;
}

CoverageOptions ReviewRouteOptions(CopernicusCatalog const * glo30,
    CopernicusCatalog const * glo90,std::span<Point const> vertices,
    double radius,CoverageSpace space,std::stop_token stop)
{
  CheckCancelled(stop);
  ValidateProductSlots(glo30,glo90);
  if(vertices.size()<2 || vertices.size()>kMaxProfileSamples ||
     !(radius>=0 && radius<=kMaxVisibilityDistanceMeters))
    throw std::invalid_argument("Invalid route coverage");
  CoverageOptions out;
  if(radius>0)
  {
    // Same corridor for both resolutions, compute its geometry once.
    auto const keys=RouteCorridorTiles(vertices,radius,stop);
    if(glo30) out.glo30=ReviewCoverage(*glo30,keys,CoveragePurpose::Interpolation,space,stop);
    if(glo90) out.glo90=ReviewCoverage(*glo90,keys,CoveragePurpose::Interpolation,space,stop);
  }
  else
  {
    // Profile sample steps differ between products; do not reuse the
    // coarse point lattice for the fine alternative.
    if(glo30) out.glo30=MakeOffer(*glo30,CoveragePurpose::Interior,
        PlanRouteCoverage(*glo30,vertices,0,stop),space,stop);
    if(glo90) out.glo90=MakeOffer(*glo90,CoveragePurpose::Interior,
        PlanRouteCoverage(*glo90,vertices,0,stop),space,stop);
  }
  CheckCancelled(stop);
  return out;
}

CoverageRecheck RecheckCoverage(CopernicusCatalog const & catalog,
    CoverageOffer const & prior,CoverageSpace space,std::stop_token stop)
{
  CheckCancelled(stop);
  if(catalog.Manifest().Product()!=prior.product)
    throw std::invalid_argument("Cannot recheck a different DEM product");
  auto updated=ReviewCoverage(catalog,prior.plan.primary,prior.purpose,space,stop);
  bool const unchanged=updated.catalogIdentity==prior.catalogIdentity && updated.plan==prior.plan;
  return {std::move(updated),unchanged};
}

std::vector<TileKey> RegionPolygonTiles(std::span<RegionMapPolygon const> polygons,
    std::stop_token stop)
{
  constexpr std::size_t kMaxVertices=2000000,kMaxWork=100000000;
  if(polygons.empty() || polygons.size()>65536)
    throw std::invalid_argument("Invalid map region polygons");
  CheckCancelled(stop);
  // Match the CoMaps Mercator clamp and straight edges in that plane,
  // rather than approximating them by straight latitude/longitude lines.
  auto yFor=[](int lat)
  {
    double const s=std::sin(std::clamp(static_cast<double>(lat),-86.0,86.0)*kRad);
    return std::clamp(.5*std::log((1+s)/(1-s))/kRad,-180.0,180.0);
  };
  Keys result;
  std::size_t vertices=0,work=0;
  auto addSpan=[&](int row,double a,double b)
  {
    if(a>b) std::swap(a,b);
    int const first=std::max(-180,static_cast<int>(std::ceil(a-1e-10))-1);
    int const last=std::min(179,static_cast<int>(std::floor(b+1e-10)));
    for(int col=first;col<=last;++col)
    {
      CheckCancelled(stop);
      if(++work>kMaxWork) throw std::invalid_argument("Region tile work limit");
      result.emplace(row,col);
    }
  };
  for(auto const & polygon:polygons)
  {
    CheckCancelled(stop);
    if(polygon.size()<3 || polygon.size()>kMaxVertices-vertices)
      throw std::invalid_argument("Invalid map region vertex count");
    vertices+=polygon.size();
    double low=180,high=-180,left=180,right=-180;
    for(auto const & p:polygon)
    {
      CheckCancelled(stop);
      if(!(p.x>=-180 && p.x<=180 && p.y>=-180 && p.y<=180))
        throw std::invalid_argument("Invalid map region coordinate");
      low=std::min(low,p.y);high=std::max(high,p.y);
      left=std::min(left,p.x);right=std::max(right,p.x);
    }
    if(!(low<high && left<right))
      throw std::invalid_argument("Degenerate map region");
    for(int row=-90;row<90;++row)
    {
      CheckCancelled(stop);
      double const bottom=yFor(row),top=yFor(row+1);
      if(!(bottom<top) || top<low || bottom>high) continue;
      if(polygon.size()>kMaxWork-work)
        throw std::invalid_argument("Region polygon work limit");
      work+=polygon.size();
      double const mid=(bottom+top)/2;
      std::vector<double> crossings;
      // Every edge's intersection with this horizontal strip projects
      // to an interval of x. Mark all touched cells, including tiny
      // islands that do not contain a tile center.
      for(std::size_t i=0,j=polygon.size()-1;i<polygon.size();j=i++)
      {
        CheckCancelled(stop);
        auto a=polygon[j],b=polygon[i];
        if(a.y>b.y) std::swap(a,b);
        if(b.y<bottom || a.y>top) continue;
        if(a.y==b.y)
        {
          addSpan(row,a.x,b.x);
          continue;
        }
        auto xAt=[&](double y)
        {
          return std::clamp(std::lerp(a.x,b.x,(y-a.y)/(b.y-a.y)),-180.0,180.0);
        };
        addSpan(row,xAt(std::max(bottom,a.y)),xAt(std::min(top,b.y)));
        if(a.y<=mid && mid<b.y) crossings.push_back(xAt(mid));
      }
      // Cells wholly inside a polygon may have no edge in this strip.
      // Fill paired even-odd scanline intervals to include those cells.
      std::sort(crossings.begin(),crossings.end());
      if(crossings.size()%2!=0)
        throw std::invalid_argument("Unpaired map region crossings");
      for(std::size_t i=0;i<crossings.size();i+=2)
        addSpan(row,crossings[i],crossings[i+1]);
    }
  }
  CheckCancelled(stop);
  return Vector(result);
}

DemArchivePlan PlanDemArchive(CopernicusCatalog const & catalog,
    std::span<DemArchiveRegion const> regions,CoveragePurpose purpose,std::stop_token stop)
{
  constexpr std::size_t kMaxRegions=65536,kMaxMemberships=1000000;
  if(regions.empty() || regions.size()>kMaxRegions ||
     (purpose!=CoveragePurpose::Interior && purpose!=CoveragePurpose::Interpolation &&
      purpose!=CoveragePurpose::Derivatives))
    throw std::invalid_argument("Invalid DEM archive selection");
  CheckCancelled(stop);
  Keys keys;
  std::set<std::string> ids;
  std::size_t memberships=0;
  for(auto const & region:regions)
  {
    CheckCancelled(stop);
    if(region.id.empty() || region.id.size()>512 || !ids.insert(region.id).second ||
       region.tiles.size()>CopernicusCatalog::kMaxTiles ||
       region.tiles.size()>kMaxMemberships-memberships)
      throw std::invalid_argument("Invalid DEM archive region membership");
    memberships+=region.tiles.size();
    for(auto key:region.tiles)
    {
      CheckCancelled(stop);
      keys.insert(key);
    }
  }
  auto const & manifest=catalog.Manifest();
  DemArchivePlan out{manifest.Product(),catalog.ContentIdentity(),manifest.Binding(),
      {ids.begin(),ids.end()},{},{},{},0,0,catalog.Coverage().interruptedImports};
  // Empty geographic membership (e.g. an ocean-only resource) is not
  // an instruction to export the entire inventory.
  if(keys.empty()) return out;
  auto const plan=PlanCoverage(catalog,Vector(keys),purpose,stop);
  out.missingPrimary=plan.missingPrimary;
  out.missingHalo=plan.missingHalo;
  auto const add=[&](std::span<TileKey const> selected,bool halo)
  {
    for(auto key:selected)
    {
      CheckCancelled(stop);
      if(auto info=catalog.RecordInfo(key))
      {
        out.records.push_back({key,*info,halo});
        out.recordBytes+=info->size;
      }
    }
  };
  add(plan.primary,false);
  add(plan.halo,true);
  std::sort(out.records.begin(),out.records.end(),[](auto const & a,auto const & b){
    return TileKeyLess{}(a.key,b.key);
  });
  if(!out.records.empty()) out.manifestBytes=manifest.Bytes().size();
  CheckCancelled(stop);
  return out;
}

DemRemovalPlan ReviewDemRemoval(CopernicusCatalog const & catalog,
    std::span<TileKey const> requested,std::span<TileKey const> protectedKeys,
    std::stop_token stop)
{
  if(requested.empty() || requested.size()>CopernicusCatalog::kMaxTiles ||
     protectedKeys.size()>CopernicusCatalog::kMaxTiles)
    throw std::invalid_argument("Invalid DEM removal selection");
  CheckCancelled(stop);
  Keys const selection(requested.begin(),requested.end());
  Keys const keep(protectedKeys.begin(),protectedKeys.end());
  DemRemovalPlan out{catalog.Manifest().Product(),catalog.ContentIdentity(),
      Vector(selection),{},{},{},0,catalog.Coverage().interruptedImports};
  for(auto key:selection)
  {
    CheckCancelled(stop);
    auto const record=catalog.RecordInfo(key);
    if(!record) out.absent.push_back(key);
    else if(keep.contains(key)) out.protectedRecords.push_back(key);
    else
    {
      out.removable.push_back(key);
      // A subset of the validated catalog's bounded aggregate bytes.
      out.recordBytes+=record->size;
    }
  }
  CheckCancelled(stop);
  return out;
}

DemRemovalPlan ReviewDemAreaRemoval(CopernicusCatalog const & catalog,
    DemArea const & area,std::span<TileKey const> protectedKeys,std::stop_token stop)
{
  auto const keys=AreaTiles(area,stop);
  return ReviewDemRemoval(catalog,keys,protectedKeys,stop);
}

DemRemovalRecheck RecheckDemRemoval(CopernicusCatalog const & catalog,
    DemRemovalPlan const & prior,std::span<TileKey const> protectedKeys,
    std::stop_token stop)
{
  CheckCancelled(stop);
  if(catalog.Manifest().Product()!=prior.product)
    throw std::invalid_argument("Cannot remove a different DEM product");
  auto updated=ReviewDemRemoval(catalog,prior.requested,protectedKeys,stop);
  bool const unchanged=updated==prior;
  return {std::move(updated),unchanged};
}

DemCatalogDelta CompareDemCatalogs(CopernicusCatalog const & previous,
    CopernicusCatalog const & current,std::stop_token stop)
{
  CheckCancelled(stop);
  if(previous.Manifest().Product()!=current.Manifest().Product())
    throw std::invalid_argument("Cannot compare different DEM products");
  DemCatalogDelta out{current.Manifest().Product(),
      previous.Manifest().Binding()!=current.Manifest().Binding(),
      previous.ContentIdentity(),current.ContentIdentity(),{},{},{},
      previous.Coverage().recordBytes,current.Coverage().recordBytes,
      previous.Coverage().interruptedImports,current.Coverage().interruptedImports};
  auto const & oldKeys=previous.Coverage().tiles;
  auto const & newKeys=current.Coverage().tiles;
  TileKeyLess less;
  std::size_t i=0,j=0;
  while(i<oldKeys.size() || j<newKeys.size())
  {
    CheckCancelled(stop);
    if(j==newKeys.size() || (i<oldKeys.size() && less(oldKeys[i],newKeys[j])))
      out.removed.push_back(oldKeys[i++]);
    else if(i==oldKeys.size() || less(newKeys[j],oldKeys[i]))
      out.added.push_back(newKeys[j++]);
    else
    {
      if(previous.RecordInfo(oldKeys[i])!=current.RecordInfo(newKeys[j]))
        out.replaced.push_back(newKeys[j]);
      ++i;++j;
    }
  }
  CheckCancelled(stop);
  return out;
}

namespace
{
std::size_t CoverageIndex(TileKey key)
{
  return static_cast<std::size_t>(key.South()+90)*360+
      static_cast<std::size_t>(key.West()+180);
}
}  // namespace

DemCoverageField::DemCoverageField()
  : m_cells(CopernicusCatalog::kMaxTiles,InstalledDem::None)
{}

DemCoverageField DemCoverageField::Build(std::span<TileKey const> glo30,
    std::span<TileKey const> glo90,std::stop_token stop)
{
  if(glo30.size()>CopernicusCatalog::kMaxTiles || glo90.size()>CopernicusCatalog::kMaxTiles)
    throw std::invalid_argument("DEM coverage inventory limit");
  CheckCancelled(stop);
  DemCoverageField out;
  auto add=[&](std::span<TileKey const> keys,InstalledDem product)
  {
    for(auto key:keys)
    {
      CheckCancelled(stop);
      auto & cell=out.m_cells[CoverageIndex(key)];
      cell=static_cast<InstalledDem>(static_cast<unsigned>(cell)|static_cast<unsigned>(product));
    }
  };
  add(glo30,InstalledDem::Glo30);
  add(glo90,InstalledDem::Glo90);
  for(int south=-90;south<90;++south)
  {
    CheckCancelled(stop);
    for(int west=-180;west<180;)
    {
      auto const state=out.At(TileKey(south,west));
      int east=west+1;
      while(east<180 && out.At(TileKey(south,east))==state) ++east;
      if(state!=InstalledDem::None) out.m_strips.push_back({south,west,east,state});
      west=east;
    }
  }
  // Each rectangle is extended only by the same run in the next
  // latitude row. Store indices, never references into a growing vector.
  using Run=std::tuple<int,int,InstalledDem>;
  std::map<Run,std::size_t> last;
  for(auto const & strip:out.m_strips)
  {
    CheckCancelled(stop);
    Run const run{strip.west,strip.east,strip.installed};
    auto const it=last.find(run);
    if(it!=last.end() && out.m_rectangles[it->second].north==strip.south)
      out.m_rectangles[it->second].north=strip.south+1;
    else
    {
      last[run]=out.m_rectangles.size();
      out.m_rectangles.push_back({static_cast<double>(strip.south),
          static_cast<double>(strip.west),static_cast<double>(strip.south+1),
          static_cast<double>(strip.east),strip.installed});
    }
  }
  CheckCancelled(stop);
  return out;
}

DemCoverageField DemCoverageField::FromCatalogs(CopernicusCatalog const * glo30,
    CopernicusCatalog const * glo90,std::stop_token stop)
{
  CheckCancelled(stop);
  ValidateProductSlots(glo30,glo90);
  auto const fine=glo30?std::span<TileKey const>(glo30->Coverage().tiles):std::span<TileKey const>{};
  auto const coarse=glo90?std::span<TileKey const>(glo90->Coverage().tiles):std::span<TileKey const>{};
  return Build(fine,coarse,stop);
}

InstalledDem DemCoverageField::At(TileKey key) const
{
  return m_cells.at(CoverageIndex(key));
}
InstalledDem DemCoverageField::At(Point const & point) const
{
  int const south=std::min(89,static_cast<int>(std::floor(point.latitude())));
  int const west=static_cast<int>(std::floor(point.longitude()));
  return At(TileKey(south,west));
}
std::vector<DemCoverageRectangle> DemCoverageField::Clip(DemArea const & area,
    std::stop_token stop) const
{
  area.Validate();
  CheckCancelled(stop);
  std::vector<DemCoverageRectangle> out;
  auto append=[&](DemCoverageRectangle const & rect,double west,double east)
  {
    DemCoverageRectangle const clipped{std::max(rect.south,area.south),
        std::max(rect.west,west),std::min(rect.north,area.north),
        std::min(rect.east,east),rect.installed};
    if(clipped.south<clipped.north && clipped.west<clipped.east)
      out.push_back(clipped);
  };
  for(auto const & rect:m_rectangles)
  {
    CheckCancelled(stop);
    if(area.west<area.east)
      append(rect,area.west,area.east);
    else
    {
      append(rect,-180,area.east);
      append(rect,area.west,180);
    }
  }
  CheckCancelled(stop);
  return out;
}
namespace
{
double FootprintArea(double south,double north,double width)
{
  // sin(north)-sin(south) in a form that remains stable near poles.
  double const band=2*std::cos((north+south)*kRad/2)*std::sin((north-south)*kRad/2);
  return kEarthRadiusMeters*kEarthRadiusMeters*(width*kRad)*band;
}
}  // namespace

DemCoverageSummary DemCoverageField::Summarize(DemArea const & area,std::stop_token stop) const
{
  area.Validate();
  CheckCancelled(stop);
  DemCoverageSummary out;
  double const width=area.west<area.east?area.east-area.west:
      (180-area.west)+(area.east+180);
  out.totalSquareMeters=FootprintArea(area.south,area.north,width);
  for(auto const & rect:Clip(area,stop))
  {
    CheckCancelled(stop);
    double const squareMeters=FootprintArea(rect.south,rect.north,rect.east-rect.west);
    switch(rect.installed)
    {
    case InstalledDem::Glo30: out.fineOnlySquareMeters+=squareMeters;break;
    case InstalledDem::Glo90: out.coarseOnlySquareMeters+=squareMeters;break;
    case InstalledDem::Both: out.bothSquareMeters+=squareMeters;break;
    case InstalledDem::None: break;
    }
  }
  // Rounding of disjoint floating-point areas can produce tiny negatives.
  out.missingSquareMeters=std::max(0.0,out.totalSquareMeters-
      out.fineOnlySquareMeters-out.coarseOnlySquareMeters-out.bothSquareMeters);
  CheckCancelled(stop);
  return out;
}

std::vector<DemCoverageChange> DemCoverageField::ChangesSince(
    DemCoverageField const & previous,std::stop_token stop) const
{
  CheckCancelled(stop);
  std::vector<DemCoverageChange> out;
  for(int south=-90;south<90;++south)
  {
    CheckCancelled(stop);
    for(int west=-180;west<180;++west)
    {
      TileKey const key(south,west);
      auto const oldState=previous.At(key),newState=At(key);
      if(oldState!=newState) out.push_back({key,oldState,newState});
    }
  }
  CheckCancelled(stop);
  return out;
}
}  // namespace terrain
