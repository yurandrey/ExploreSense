// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_raster.hpp"

#include <compare>
#include <map>
#include <memory>
#include <optional>
#include <set>
#include <span>

namespace terrain
{
struct MapTileKey
{
  int zoom, x, y;
  auto operator<=>(MapTileKey const &) const = default;
  void Validate() const;
};

// Matches df::TileKey::GetGlobalRect(false): centered signed x/y,
// y points north, engine zoom is XYZ zoom + 1. No data-zoom clipping.
// The zoom-1 engine grid is offset by half a world and cannot be mapped
// to one standard XYZ tile. The adapter rejects it instead of shifting.
MapTileKey FromCenteredMapTile(int engineZoom, int x, int y);

struct MapTileStyle
{
  int side = 256;
  MapRasterLayer layer = MapRasterLayer::Hillshade;
  double azimuth = 315, elevation = 45;
  auto operator<=>(MapTileStyle const &) const = default;
  void Validate() const;
};

// Complete texture payload. Pixels are straight ARGB8888, north-up.
// GPU upload, blending, filtering and context loss are renderer concerns.
struct MapTileImage
{
  std::vector<std::uint32_t> argb;
};

struct MapTileJob
{
  std::uint64_t ticket;
  std::uint64_t generation;
  MapTileKey key;
  MapTileStyle style;
  MapRasterRequest Request() const;
  friend bool operator==(MapTileJob const &, MapTileJob const &) = default;
};

MapTileImage CalculateMapTile(IElevationSurface const & surface, MapTileJob const & job,
                              std::stop_token stop = {});

// Single owner (e.g. renderer coordinator). Worker receives value jobs,
// returns value images; it never accesses this state. One outstanding
// ticket; a cancelled worker may finish later but cannot publish stale
// results. Call Invalidate on dataset selection/content/style changes,
// including same-ID imports and removals. No hidden network or threads.
// Cache budget covers images owned by this coordinator, not copies held
// by GPU/consumers. No disk cache or cross-process persistence.
class MapTileCache
{
public:
  static constexpr std::size_t kMaxVisible = 32;
  static constexpr std::size_t kMaxCached = 64;
  explicit MapTileCache(std::size_t limit = kMaxCached);
  void Invalidate(MapTileStyle style);
  void SetViewport(std::span<MapTileKey const> orderedKeys);
  std::optional<MapTileJob> Next();
  bool Publish(MapTileJob const & job, MapTileImage image);
  bool Fail(MapTileJob const & job);
  void RetryFailures();
  std::shared_ptr<MapTileImage const> Find(MapTileKey key);
  std::uint64_t Generation() const { return m_generation; }
  std::size_t CachedCount() const { return m_cache.size(); }
  std::size_t CachedBytes() const;
private:
  struct Entry { std::shared_ptr<MapTileImage const> image; std::uint64_t age; };
  bool Visible(MapTileKey key) const;
  void Touch(Entry & entry);
  void Evict();
  std::size_t m_limit;
  MapTileStyle m_style;
  std::uint64_t m_generation = 1, m_nextTicket = 1, m_age = 0;
  std::vector<MapTileKey> m_visible;
  std::map<MapTileKey,Entry> m_cache;
  std::set<MapTileKey> m_failed;
  std::optional<MapTileJob> m_pending;
};
}  // namespace terrain
