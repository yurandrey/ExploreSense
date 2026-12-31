// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_map_tiles.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numbers>
#include <stdexcept>
#include <utility>

namespace terrain
{
void MapTileKey::Validate() const
{
  MapRasterRequest{zoom,x,y,1,315,45}.Validate();
}
MapTileKey FromCenteredMapTile(int engineZoom,int x,int y)
{
  if(engineZoom<2 || engineZoom>23)
    throw std::invalid_argument("Unsupported centered tile zoom");
  int const half=1<<(engineZoom-2);
  if(x < -half || x >= half || y < -half || y >= half)
    throw std::invalid_argument("Centered tile outside world");
  return {engineZoom-1,x+half,half-1-y};
}
MapTileBounds ProjectedTileBounds(MapTileKey key)
{
  key.Validate();
  double const step=360.0/static_cast<double>(1<<key.zoom);
  double const west=-180.0+key.x*step;
  double const north=180.0-key.y*step;
  return {west,north-step,west+step,north};
}

MapViewportSelection SelectMapViewport(MapTileBounds bounds,int zoom,std::size_t limit)
{
  MapTileKey{zoom,0,0}.Validate();
  if(limit==0 || limit>MapTileCache::kMaxVisible ||
      !std::isfinite(bounds.west) || !std::isfinite(bounds.east) ||
      !std::isfinite(bounds.south) || !std::isfinite(bounds.north) ||
      bounds.west>bounds.east || bounds.south>bounds.north)
    throw std::invalid_argument("Invalid terrain viewport");
  double const west=std::max(-180.0,bounds.west),east=std::min(180.0,bounds.east);
  double const south=std::max(-180.0,bounds.south),north=std::min(180.0,bounds.north);
  if(west>=east || south>=north) return {};
  int const n=1<<zoom;
  double const step=360.0/n;
  auto const first=[&](double v){return std::clamp(static_cast<int>(std::floor(v/step)),0,n-1);};
  auto const last=[&](double v){return std::clamp(static_cast<int>(std::ceil(v/step))-1,0,n-1);};
  int const x0=first(west+180),x1=last(east+180);
  int const y0=first(180-north),y1=last(180-south);
  double const cx=((west+east)*0.5+180)/step,cy=(180-(south+north)*0.5)/step;
  int const ix=std::clamp(static_cast<int>(std::floor(cx)),x0,x1);
  int const iy=std::clamp(static_cast<int>(std::floor(cy)),y0,y1);
  int const radius=static_cast<int>(limit);
  struct Candidate { MapTileKey key; double distance; };
  std::vector<Candidate> candidates;
  // Any tile farther than limit columns/rows has at least limit closer
  // candidates along its axis, so cannot belong to the nearest limit.
  for(int y=std::max(y0,iy-radius);y<=std::min(y1,iy+radius);++y)
    for(int x=std::max(x0,ix-radius);x<=std::min(x1,ix+radius);++x)
    {
      double const dx=x+0.5-cx,dy=y+0.5-cy;
      candidates.push_back({{zoom,x,y},dx*dx+dy*dy});
    }
  auto const less=[](Candidate const & a,Candidate const & b) {
    return a.distance!=b.distance?a.distance<b.distance:a.key<b.key;
  };
  auto const count=std::min(limit,candidates.size());
  std::partial_sort(candidates.begin(),candidates.begin()+static_cast<std::ptrdiff_t>(count),
                    candidates.end(),less);
  MapViewportSelection result;
  result.truncated=static_cast<std::uint64_t>(x1-x0+1)*static_cast<std::uint64_t>(y1-y0+1)>limit;
  result.keys.reserve(count);
  for(std::size_t i=0;i<count;++i) result.keys.push_back(candidates[i].key);
  return result;
}

bool MapViewportTracker::Update(MapViewportSelection selection)
{
  if(selection.keys.size()>MapTileCache::kMaxVisible)
    throw std::invalid_argument("Too many viewport tiles");
  std::set<MapTileKey> unique;
  for(auto key:selection.keys)
  {
    key.Validate();
    if(key.zoom!=selection.keys.front().zoom || !unique.insert(key).second)
      throw std::invalid_argument("Invalid viewport selection");
  }
  if(m_snapshot.selection==selection) return false;
  if(m_snapshot.revision==std::numeric_limits<std::uint64_t>::max())
    throw std::overflow_error("Viewport revision exhausted");
  ++m_snapshot.revision;
  m_snapshot.selection=std::move(selection);
  return true;
}

std::vector<std::uint8_t> MapTileRgba(MapTileImage const & image,int side)
{
  if(side<1 || side>Raster::kMaxSide ||
      image.argb.size()!=static_cast<std::size_t>(side*side))
    throw std::invalid_argument("Invalid texture image");
  std::vector<std::uint8_t> bytes;
  bytes.reserve(image.argb.size()*4);
  for(auto pixel:image.argb)
  {
    bytes.push_back(static_cast<std::uint8_t>(pixel>>16));
    bytes.push_back(static_cast<std::uint8_t>(pixel>>8));
    bytes.push_back(static_cast<std::uint8_t>(pixel));
    bytes.push_back(static_cast<std::uint8_t>(pixel>>24));
  }
  return bytes;
}

std::uint32_t ViewshedMapArgb(ViewshedMapState state)
{
  switch(state)
  {
  case ViewshedMapState::Outside: return 0;
  case ViewshedMapState::Visible: return 0xff259d80u;
  case ViewshedMapState::Blocked: return 0xffcc6942u;
  case ViewshedMapState::Unknown: return 0xff85858bu;
  }
  throw std::invalid_argument("Invalid viewshed map state");
}

ViewshedMapSampler::ViewshedMapSampler(ViewshedResult result)
  : ViewshedMapSampler(result.observer,result.settings,result.observerGround.IsAvailable(),
                     std::move(result.cells))
{
  RequireObserverOffset(result.observerOffsetMeters);
  RequireObserverOffset(result.targetOffsetMeters);
  if(result.elevationReads!=(m_observerAvailable?m_settings.MaximumReads():1))
    throw std::invalid_argument("Invalid viewshed read count");
}

ViewshedMapSampler::ViewshedMapSampler(Point observer,ViewshedSettings settings,bool observerAvailable,
                                     std::vector<std::uint8_t> cells)
  : m_observer(observer),m_settings(settings),m_observerAvailable(observerAvailable),
    m_cells(std::move(cells))
{
  m_settings.Validate();
  if(std::abs(m_observer.latitude())==90.0 || m_cells.size()!=m_settings.bearings*m_settings.rings)
    throw std::invalid_argument("Invalid viewshed map snapshot");
  for(auto const cell:m_cells)
  {
    if(cell!=0 && cell!=5 && cell!=2 && cell!=6)
      throw std::invalid_argument("Invalid viewshed map cell");
    if(!m_observerAvailable && cell!=2)
      throw std::invalid_argument("Viewshed has no observer height");
  }
}

ViewshedMapState ViewshedMapSampler::Classify(Point const & point) const
{
  auto const & s=m_settings;
  double const distance=Distance(m_observer,point);
  // A sub-micrometre tolerance includes the nominal outer sample even
  // after spherical destination/inverse roundoff at the date line.
  if(distance>s.radiusMeters+1e-6) return ViewshedMapState::Outside;
  double const step=s.RadialSpacingMeters();
  if(distance<step*0.5 || !m_observerAvailable)
    return ViewshedMapState::Unknown;
  constexpr double rad=std::numbers::pi_v<double>/180.0;
  double const lat0=m_observer.latitude()*rad,lat1=point.latitude()*rad;
  double const dlon=std::remainder((point.longitude()-m_observer.longitude())*rad,
                                   2*std::numbers::pi_v<double>);
  double const half=std::sin(dlon*0.5);
  double const east=std::sin(dlon)*std::cos(lat1);
  // Stable north component of the initial great-circle tangent.
  double const north=std::sin(lat1-lat0)+2*std::sin(lat0)*std::cos(lat1)*half*half;
  double const angle=std::atan2(east,north)/rad;
  double const bearing=angle<0?angle+360.0:angle;
  auto const b=static_cast<std::size_t>(std::floor(bearing/s.AngularSpacingDegrees()+0.5))%s.bearings;
  auto const r=std::clamp(static_cast<std::size_t>(std::floor(distance/step+0.5)),
                          std::size_t{1},s.rings)-1;
  switch(static_cast<VisibilityStatus>(m_cells[b*s.rings+r]&3))
  {
  case VisibilityStatus::Visible: return ViewshedMapState::Visible;
  case VisibilityStatus::Blocked: return ViewshedMapState::Blocked;
  case VisibilityStatus::Unknown: return ViewshedMapState::Unknown;
  }
  throw std::runtime_error("Invalid viewshed map status");
}

MapTileImage ViewshedMapSampler::RenderTile(MapTileKey key,int side,std::stop_token stop,
    std::function<void()> const & checkpoint) const
{
  MapRasterRequest const request{key.zoom,key.x,key.y,side,315,45};
  request.Validate();
  CheckCancelled(stop);
  MapTileImage image;
  image.argb.reserve(static_cast<std::size_t>(side*side));
  for(int row=0;row<side;++row)
  {
    CheckCancelled(stop);
    if(checkpoint) checkpoint();
    for(int col=0;col<side;++col)
    {
      CheckCancelled(stop);
      image.argb.push_back(ViewshedMapArgb(Classify(request.PointAt(row,col))));
    }
  }
  if(checkpoint) checkpoint();
  CheckCancelled(stop);
  return image;
}

void MapTileFrame::Validate() const
{
  if(revision==0 || generation==0 || side<1 || side>Raster::kMaxSide ||
      !(opacity>=0.0f && opacity<=1.0f) || entries.size()>MapTileCache::kMaxVisible)
    throw std::invalid_argument("Invalid terrain render frame");
  std::set<MapTileKey> keys;
  for(auto const & entry:entries)
  {
    entry.key.Validate();
    if(entry.key.zoom!=entries.front().key.zoom ||
        !keys.insert(entry.key).second || !entry.image ||
        entry.image->argb.size()!=static_cast<std::size_t>(side*side))
      throw std::invalid_argument("Invalid terrain frame tile");
  }
}

void MapTileStyle::Validate() const
{
  MapRasterRequest{0,0,0,side,azimuth,elevation,solarUtcMs}.Validate();
  if(!IsMapRasterLayer(layer))
    throw std::invalid_argument("Invalid tile style");
}
MapRasterRequest MapTileJob::Request() const
{
  style.Validate();key.Validate();
  return {key.zoom,key.x,key.y,style.side,style.azimuth,style.elevation,style.solarUtcMs};
}
MapTileImage CalculateMapTile(IElevationSurface const & surface,MapTileJob const & job,std::stop_token stop)
{
  auto const request=job.Request();
  auto const info=surface.GetInfo();
  MapTileImage image;
  image.argb.reserve(static_cast<std::size_t>(request.side*request.side));
  // One bounded row window at a time; no intermediate full-tile float image.
  for(int row=0;row<request.side;row+=8)
  {
    auto pixels=CalculateMapRasterRows(surface,request,row,std::min(8,request.side-row),stop);
    for(auto const & pixel:pixels)
      image.argb.push_back(MapRasterArgb(job.style.layer,pixel));
  }
  CheckCancelled(stop);
  if(!(info==surface.GetInfo())) throw std::runtime_error("Tile source changed");
  return image;
}
MapTileCache::MapTileCache(std::size_t limit) : m_limit(limit)
{
  if(limit==0 || limit>kMaxCached) throw std::invalid_argument("Invalid tile cache limit");
}
void MapTileCache::Invalidate(MapTileStyle style)
{
  style.Validate();
  if(m_generation==std::numeric_limits<std::uint64_t>::max())
    throw std::overflow_error("Tile generation exhausted");
  ++m_generation;
  m_style=style;
  m_pending.reset();
  m_cache.clear();
  m_failed.clear();
  m_age=0;
}
bool MapTileCache::Visible(MapTileKey key) const
{
  return std::find(m_visible.begin(),m_visible.end(),key)!=m_visible.end();
}
void MapTileCache::SetViewport(std::span<MapTileKey const> orderedKeys)
{
  if(orderedKeys.size()>kMaxVisible || orderedKeys.size()>m_limit)
    throw std::invalid_argument("Too many visible terrain tiles");
  std::set<MapTileKey> unique;
  for(auto key:orderedKeys)
  {
    key.Validate();
    if(!unique.insert(key).second) throw std::invalid_argument("Duplicate visible tile");
  }
  std::vector<MapTileKey> next(orderedKeys.begin(),orderedKeys.end());
  if(next==m_visible) return;
  m_visible=std::move(next);
  if(m_pending && !Visible(m_pending->key)) m_pending.reset();
  // Retain failures while visible; moving away and back permits retry.
  std::erase_if(m_failed,[&](auto const & key){return !Visible(key);});
}
std::optional<MapTileJob> MapTileCache::Next()
{
  if(m_pending) return {};
  for(auto key:m_visible)
  {
    if(m_cache.contains(key) || m_failed.contains(key)) continue;
    if(m_nextTicket==std::numeric_limits<std::uint64_t>::max())
      throw std::overflow_error("Tile ticket exhausted");
    m_pending=MapTileJob{m_nextTicket++,m_generation,key,m_style};
    return m_pending;
  }
  return {};
}
void MapTileCache::Touch(Entry & entry)
{
  if(m_age==std::numeric_limits<std::uint64_t>::max())
    throw std::overflow_error("Tile cache age exhausted");
  entry.age=++m_age;
}
void MapTileCache::Evict()
{
  // With visible count <= limit and insertion only for visible tiles,
  // there is always a non-visible victim whenever the cache is full.
  if(m_cache.size()<m_limit) return;
  auto victim=m_cache.end();
  for(auto it=m_cache.begin();it!=m_cache.end();++it)
    if(!Visible(it->first) && (victim==m_cache.end() || it->second.age<victim->second.age))
      victim=it;
  if(victim==m_cache.end()) throw std::logic_error("No terrain cache victim");
  m_cache.erase(victim);
}
bool MapTileCache::Publish(MapTileJob const & job,MapTileImage image)
{
  if(!m_pending || *m_pending!=job || !Visible(job.key)) return false;
  auto const count=static_cast<std::size_t>(m_style.side*m_style.side);
  if(image.argb.size()!=count)
    throw std::invalid_argument("Incomplete terrain tile");
  // Copy into exact-sized owned storage so a worker's oversized capacity
  // cannot defeat the cache budget. Do not retain worker allocations.
  auto owned=std::make_shared<MapTileImage const>(MapTileImage{
      std::vector<std::uint32_t>(image.argb.begin(),image.argb.end())});
  Entry entry{std::move(owned),0};
  Touch(entry);
  Evict();
  m_cache.emplace(job.key,std::move(entry));
  m_pending.reset();
  return true;
}
bool MapTileCache::Wants(MapTileJob const & job) const
{
  return m_pending && *m_pending==job && Visible(job.key);
}
bool MapTileCache::Fail(MapTileJob const & job)
{
  if(!m_pending || *m_pending!=job) return false;
  m_failed.insert(job.key);
  m_pending.reset();
  return true;
}
void MapTileCache::RetryFailures() { m_failed.clear(); }
std::shared_ptr<MapTileImage const> MapTileCache::Find(MapTileKey key)
{
  auto it=m_cache.find(key);
  if(it==m_cache.end()) return {};
  Touch(it->second);
  return it->second.image;
}
MapTileFrame MapTileCache::Snapshot(std::uint64_t revision,float opacity) const
{
  MapTileFrame frame{revision,m_generation,m_style.side,opacity,{}};
  for(auto key:m_visible)
  {
    auto const it=m_cache.find(key);
    if(it!=m_cache.end()) frame.entries.push_back({key,it->second.image});
  }
  frame.Validate();
  return frame;
}
std::size_t MapTileCache::CachedBytes() const
{
  return m_cache.size()*static_cast<std::size_t>(m_style.side*m_style.side)*sizeof(std::uint32_t);
}
void MapTileDriver::Update(std::uint64_t source,MapTileStyle style,float opacity,
                           MapViewportSelection const & selection)
{
  style.Validate();
  if(!(opacity>=0.0f && opacity<=1.0f)) throw std::invalid_argument("Terrain opacity");
  if(source==0 || opacity==0) { source=0;opacity=0; }
  std::vector<MapTileKey> keys=source==0?std::vector<MapTileKey>{}:selection.keys;
  // Validate before invalidating existing state.
  if(keys.size()>MapTileCache::kMaxVisible) throw std::invalid_argument("Terrain viewport size");
  std::set<MapTileKey> unique;
  for(auto key:keys)
  {
    key.Validate();
    if(key.zoom!=keys.front().zoom || !unique.insert(key).second)
      throw std::invalid_argument("Invalid terrain viewport");
  }
  if(m_source!=source || m_style!=style)
  {
    m_cache.Invalidate(style);
    m_source=source;m_style=style;m_dirty=true;
  }
  if(m_keys!=keys)
  {
    m_cache.SetViewport(keys);
    m_keys=std::move(keys);m_dirty=true;
  }
  if(m_opacity!=opacity) { m_opacity=opacity;m_dirty=true; }
}
std::optional<MapTileJob> MapTileDriver::Next()
{
  if(m_active || m_source==0) return {};
  m_active=m_cache.Next();
  return m_active;
}
bool MapTileDriver::Wants(std::uint64_t ticket) const
{
  return m_active && m_active->ticket==ticket && m_cache.Wants(*m_active);
}
bool MapTileDriver::Complete(std::uint64_t ticket,std::optional<MapTileImage> image)
{
  if(!m_active || m_active->ticket!=ticket) return false;
  auto job=*m_active;
  m_active.reset();
  if(!m_cache.Wants(job)) return false;
  if(!image)
  {
    m_cache.Fail(job);
    return false;
  }
  try
  {
    bool const accepted=m_cache.Publish(job,std::move(*image));
    m_dirty|=accepted;
    return accepted;
  }
  catch(...)
  {
    m_cache.Fail(job);
    throw;
  }
}
std::optional<MapTileFrame> MapTileDriver::TakeFrame()
{
  if(!m_dirty) return {};
  if(m_revision==std::numeric_limits<std::uint64_t>::max())
    throw std::overflow_error("Terrain frame revision exhausted");
  auto frame=m_cache.Snapshot(m_revision+1,m_opacity);
  ++m_revision;m_dirty=false;
  return frame;
}
}  // namespace terrain
