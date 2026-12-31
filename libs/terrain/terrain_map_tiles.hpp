// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_raster.hpp"
#include "terrain/terrain_visibility.hpp"

#include <compare>
#include <functional>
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

// Exact projected tile bounds in the engine's Mercator degree units.
struct MapTileBounds
{
  double west, south, east, north;
};
MapTileBounds ProjectedTileBounds(MapTileKey key);

// Exact visible XYZ tiles for a projected north-up bounding rectangle.
// A capped selection is explicitly marked truncated. No wrapping beyond
// the engine's world bounds, and no work proportional to world size.
struct MapViewportSelection
{
  std::vector<MapTileKey> keys;
  bool truncated = false;
  friend bool operator==(MapViewportSelection const &,MapViewportSelection const &) = default;
};
MapViewportSelection SelectMapViewport(MapTileBounds bounds,int zoom,std::size_t limit=32);
struct MapViewportSnapshot
{
  std::uint64_t revision = 0;
  MapViewportSelection selection;
};
class MapViewportTracker
{
public:
  bool Update(MapViewportSelection selection);
  MapViewportSnapshot const & Get() const { return m_snapshot; }
private:
  MapViewportSnapshot m_snapshot;
};

struct MapTileStyle
{
  int side = 256;
  MapRasterLayer layer = MapRasterLayer::Hillshade;
  double azimuth = 315, elevation = 45;
  std::int64_t solarUtcMs=kFixedMapLighting;
  auto operator<=>(MapTileStyle const &) const = default;
  void Validate() const;
};

// Complete texture payload. Pixels are straight ARGB8888, north-up.
// GPU upload, blending, filtering and context loss are renderer concerns.
struct MapTileImage
{
  std::vector<std::uint32_t> argb;
};

// Texture upload uses explicit byte channels, independent of CPU endian.
// Straight alpha matches the existing Drape texturing shader.
std::vector<std::uint8_t> MapTileRgba(MapTileImage const & image, int side);

// The viewshed is a separate observer-dependent, transient overlay, not a
// terrain style or a persistent derived tile. Colors represent nearest
// sampled polar cells, not a new line-of-sight calculation at every pixel.
enum class ViewshedMapState { Outside, Visible, Blocked, Unknown };
std::uint32_t ViewshedMapArgb(ViewshedMapState state);

// Own and validate a snapshot once. Panning and zooming only project the
// existing polar samples; no surface, JNI, renderer or file access.
// The unsampled inner half-ring is Unknown, and beyond radius is Outside.
class ViewshedMapSampler
{
public:
  explicit ViewshedMapSampler(ViewshedResult result);
  // Projection-only input; analytical provenance stays with the caller.
  ViewshedMapSampler(Point observer,ViewshedSettings settings,bool observerAvailable,
                    std::vector<std::uint8_t> cells);
  ViewshedMapState Classify(Point const & point) const;
  MapTileImage RenderTile(MapTileKey key,int side,std::stop_token stop = {},
                         std::function<void()> const & checkpoint = {}) const;
private:
  Point m_observer;
  ViewshedSettings m_settings;
  bool m_observerAvailable;
  std::vector<std::uint8_t> m_cells;
};

struct MapTileFrameEntry
{
  MapTileKey key;
  std::shared_ptr<MapTileImage const> image;
};

// Immutable-by-contract CPU snapshot for one render pass. One zoom only,
// no overlap or cross-zoom alpha accumulation. Revision is monotonically
// allocated by the render owner, generation identifies dataset/style.
// Empty entries clear the layer. The frame holds shared pixel ownership.
struct MapTileFrame
{
  std::uint64_t revision, generation;
  int side;
  float opacity;
  std::vector<MapTileFrameEntry> entries;
  void Validate() const;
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
  bool Wants(MapTileJob const & job) const;
  void RetryFailures();
  std::shared_ptr<MapTileImage const> Find(MapTileKey key);
  MapTileFrame Snapshot(std::uint64_t revision, float opacity) const;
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
// Single owner adapter to an external serial worker. A physical ticket
// remains occupied until acknowledged, even after invalidation. The
// worker never touches the driver. Source revision 0 disables the layer.
class MapTileDriver
{
public:
  void Update(std::uint64_t source,MapTileStyle style,float opacity,
              MapViewportSelection const & selection);
  std::optional<MapTileJob> Next();
  bool Wants(std::uint64_t ticket) const;
  bool Complete(std::uint64_t ticket,std::optional<MapTileImage> image);
  std::optional<MapTileFrame> TakeFrame();
private:
  MapTileCache m_cache;
  std::uint64_t m_source=0,m_revision=0;
  MapTileStyle m_style;
  float m_opacity=0;
  std::vector<MapTileKey> m_keys;
  std::optional<MapTileJob> m_active;
  bool m_dirty=false;
};
}  // namespace terrain
