// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_map_tiles.hpp"

#include <algorithm>
#include <limits>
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
  MapRasterRequest{0,0,0,side,azimuth,elevation}.Validate();
  if(layer!=MapRasterLayer::Slope && layer!=MapRasterLayer::Aspect && layer!=MapRasterLayer::Hillshade)
    throw std::invalid_argument("Invalid tile style");
}
MapRasterRequest MapTileJob::Request() const
{
  style.Validate();key.Validate();
  return {key.zoom,key.x,key.y,style.side,style.azimuth,style.elevation};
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
}  // namespace terrain
