// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_copernicus_catalog.hpp"
#include "terrain/terrain_geometry.hpp"
#include "terrain/terrain_visibility.hpp"

#include <span>
#include <optional>
#include <cstdint>
#include <vector>
#include <string>

namespace terrain
{
inline constexpr std::size_t kMaxRouteOwnerTiles = 512;

enum class CoveragePurpose { Interior, Interpolation, Derivatives };

struct CoveragePlan
{
  Sha256Digest manifestBinding;
  std::vector<TileKey> primary, halo, missingPrimary, missingHalo;
  std::uint64_t missingRecordBytes = 0, remainingBudget = 0;
  std::size_t interruptedImports = 0;
  bool FitsBudget() const { return missingRecordBytes <= remainingBudget; }
  bool RecordsPresent() const { return missingPrimary.empty() && missingHalo.empty(); }
  bool CanImport() const { return FitsBudget() && interruptedImports == 0; }
  friend bool operator==(CoveragePlan const &,CoveragePlan const &) = default;
};

// Presence-only review of the immutable selected catalog. Sizes are upper
// bounds, not actual transfer sizes; provider existence is not inferred.
CoveragePlan PlanCoverage(CopernicusCatalog const & catalog, std::span<TileKey const> primary,
    CoveragePurpose purpose, std::stop_token stop = {});

// Continuous shortest-arc route corridor. Each <=1 km segment is enclosed
// in a cap centered at its midpoint, radius R + half segment length.
// Intersect caps with closed geographic tiles, including seams and poles.
// The cap union overreaches by at most 1 km before whole-tile rounding.
std::vector<TileKey> RouteCorridorTiles(std::span<Point const> vertices, double radiusMeters,
    std::stop_token stop = {});

// Exact positive-weight COG node owners for the shared native grid rules.
std::vector<TileKey> CroppedSampleOwners(CopernicusProduct product, Point const & point);

// Profile-only plan at the existing 30/90 m nominal sampling step, or
// continuous corridor for positive radius. No network, no dataset switch.
CoveragePlan PlanRouteCoverage(CopernicusCatalog const & catalog, std::span<Point const> vertices,
    double radiusMeters, std::stop_token stop = {});
// Closed spherical cap for an observer-centred viewshed or horizon.
// Conservative whole-tile intersection (including touching edges).
// Uses the same bounded tile/candidate budgets as a route corridor.
std::vector<TileKey> ObserverRadiusTiles(Point const & observer,double radiusMeters,
    std::stop_token stop = {});
CoveragePlan PlanObserverCoverage(CopernicusCatalog const & catalog,Point const & observer,
    double radiusMeters,std::stop_token stop = {});

// Exact positive-weight owner inventory for the LOS kernel's actual
// sampled points. No DEM reads. MissingBoundary identifies a cropped
// southern boundary that cannot be repaired by downloading files.
struct SightlineCoverage
{
  CoveragePlan plan;
  std::size_t samples;
  bool missingBoundary;
};
SightlineCoverage PlanSightlineCoverage(CopernicusCatalog const & catalog,
    Point const & observer,Point const & target,VisibilitySettings const & settings,
    std::stop_token stop = {});

// Explicit geographic area, not a projected viewport. West > east
// denotes an eastward antimeridian crossing. [-180,+180] is full longitude;
// equal edges and the empty wrapped [+180,-180] are invalid. Return all
// one-degree tiles having positive area overlap; merely touching a border
// does not add a tile. PlanCoverage handles optional analytic halo.
struct DemArea
{
  double south,west,north,east;
  void Validate() const;
};
std::vector<TileKey> AreaTiles(DemArea const & area,std::stop_token stop = {});
CoveragePlan PlanAreaCoverage(CopernicusCatalog const & catalog,DemArea const & area,
    CoveragePurpose purpose,std::stop_token stop = {});

// Application-supplied free bytes on the destination filesystem and
// additional temporary/staging headroom. No implicit platform queries.
// The plan's missingRecordBytes bounds installed record growth, NOT
// downloaded source bytes, actual compression, or all staging costs.
struct CoverageSpace
{
  std::uint64_t availableBytes, reserveBytes;
};
struct CoverageOffer
{
  CopernicusProduct product;
  CoveragePurpose purpose;
  Sha256Digest catalogIdentity;
  CoveragePlan plan;
  CoverageSpace space;
  bool FitsDeviceSpace() const;
  bool CanStartDownload() const
  {
    return !plan.RecordsPresent() && plan.CanImport() && FitsDeviceSpace();
  }
};
CoverageOffer ReviewCoverage(CopernicusCatalog const & catalog,
    std::span<TileKey const> primary,CoveragePurpose purpose,CoverageSpace space,
    std::stop_token stop = {});
struct CoverageOptions
{
  std::optional<CoverageOffer> glo30,glo90;
};
// No automatic choice or transfer. A missing catalog slot is an
// unavailable option, not a zero-byte download estimate. Both options
// are alternatives and must not be treated as a joint space reservation.
CoverageOptions ReviewAreaOptions(CopernicusCatalog const * glo30,
    CopernicusCatalog const * glo90,DemArea const & area,CoveragePurpose purpose,
    CoverageSpace space,std::stop_token stop = {});
CoverageOptions ReviewRouteOptions(CopernicusCatalog const * glo30,
    CopernicusCatalog const * glo90,std::span<Point const> vertices,
    double radiusMeters,CoverageSpace space,std::stop_token stop = {});
struct CoverageRecheck
{
  CoverageOffer updated;
  bool inventoryUnchanged;
};
// Rebuild against a newly acquired immutable catalog and fresh space
// estimate. If inventoryUnchanged is false, caller must review the new
// plan rather than execute the previous approval. This is not a
// filesystem reservation; transfer still requires atomic publication
// and current quota/space checks under the platform's write lease.
CoverageRecheck RecheckCoverage(CopernicusCatalog const & catalog,
    CoverageOffer const & prior,CoverageSpace space,std::stop_token stop = {});

// Native packed map region outer paths in CoMaps Mercator degrees.
// Coordinates retain both +/-180 world edges. The adapter supplies the
// original planar polygons (seam-split as encoded by the map catalog);
// never reinterpret long edges as shortest spherical arcs. Multiple
// paths are a union, as in CountryInfoReader. No hole reconstruction.
// Only the represented Mercator latitude domain is covered.
struct RegionMapPoint { double x,y; };
using RegionMapPolygon=std::vector<RegionMapPoint>;
// Conservative closed intersection: boundary-only contacts may add a
// tile, but a polygon wholly inside a tile and a tile wholly inside a
// polygon are both included. Bounded scanline work; cancellation throws.
std::vector<TileKey> RegionPolygonTiles(std::span<RegionMapPolygon const> polygons,
    std::stop_token stop = {});

// Archive selection consumes resolved leaf-region tile membership from
// the region geometry adapter. Stable IDs are metadata, never paths.
// A selected group is expanded to leaves by the caller. No implicit
// selection of the whole catalog, no implicit download or file I/O.
struct DemArchiveRegion
{
  std::string id;
  std::vector<TileKey> tiles;
};
struct DemArchiveRecord
{
  TileKey key;
  CatalogRecordInfo info;
  bool halo;
  friend bool operator==(DemArchiveRecord const &,DemArchiveRecord const &) = default;
};
struct DemArchivePlan
{
  CopernicusProduct product;
  Sha256Digest catalogIdentity,manifestBinding;
  std::vector<std::string> regionIds;
  std::vector<DemArchiveRecord> records;
  std::vector<TileKey> missingPrimary,missingHalo;
  std::uint64_t recordBytes=0,manifestBytes=0;
  std::size_t interruptedImports=0;
  // Payload only; ZIP64 metadata, package manifest and temporary space
  // are accounted by the archive writer. Missing tiles are reported,
  // not fetched. Export requires a fresh immutable lease and verification.
  bool CanExport() const { return !records.empty() && interruptedImports==0; }
  std::uint64_t PayloadBytes() const { return recordBytes+manifestBytes; }
};
DemArchivePlan PlanDemArchive(CopernicusCatalog const & catalog,
    std::span<DemArchiveRegion const> regions,CoveragePurpose purpose,
    std::stop_token stop = {});

// Read-only local removal review. Never delete analysis halos implicitly.
// Protected keys are supplied by the caller (e.g. another retained region).
// All estimates use existing logical record lengths, not free disk blocks.
struct DemRemovalPlan
{
  CopernicusProduct product;
  Sha256Digest catalogIdentity;
  std::vector<TileKey> requested, removable, absent, protectedRecords;
  std::uint64_t recordBytes=0;
  std::size_t interruptedImports=0;
  // All-or-nothing approval of the proposed removable subset; absent and
  // protected records are shown separately and are never deleted.
  bool CanRemove() const { return !removable.empty() && interruptedImports==0; }
  friend bool operator==(DemRemovalPlan const &,DemRemovalPlan const &) = default;
};
DemRemovalPlan ReviewDemRemoval(CopernicusCatalog const & catalog,
    std::span<TileKey const> requested,std::span<TileKey const> protectedKeys={},
    std::stop_token stop = {});
DemRemovalPlan ReviewDemAreaRemoval(CopernicusCatalog const & catalog,
    DemArea const & area,std::span<TileKey const> protectedKeys={},
    std::stop_token stop = {});
struct DemRemovalRecheck
{
  DemRemovalPlan updated;
  bool unchanged;
};
// Obtain fresh approval if any field differs. Caller must enforce actual
// protected keys, device scope, write lease and safe deletion on platform.
DemRemovalRecheck RecheckDemRemoval(CopernicusCatalog const & catalog,
    DemRemovalPlan const & prior,std::span<TileKey const> protectedKeys={},
    std::stop_token stop = {});

struct DemCatalogDelta
{
  CopernicusProduct product;
  bool manifestChanged;
  Sha256Digest previousIdentity,currentIdentity;
  std::vector<TileKey> added,removed,replaced;
  // Bytes of committed records only. Stage changes do not alter analysis
  // identity but are reported for management/UI refresh.
  std::uint64_t previousRecordBytes,currentRecordBytes;
  std::size_t previousInterruptedImports,currentInterruptedImports;
  bool RequiresAnalysisInvalidation() const
  {
    return previousIdentity!=currentIdentity;
  }
};
// Diff one product on fresh immutable catalog leases. Manifest changes
// require full source invalidation even if some index hashes match. The
// lists alone are not sufficient to determine every dependent analysis.
DemCatalogDelta CompareDemCatalogs(CopernicusCatalog const & previous,
    CopernicusCatalog const & current,std::stop_token stop = {});

// Point interpolation readiness is more precise than nominal footprint.
// Only cropped COG has a unique required-owner set in this review.
// Presence is NOT proof of valid values or integrity of all sample blocks.
enum class DemPointReadiness { RecordsPresent, MissingRecords, UnsupportedLayout, MissingBoundary };
struct DemPointReview
{
  DemPointReadiness readiness;
  std::vector<TileKey> required,missing;
};
DemPointReview ReviewDemPoint(CopernicusCatalog const & catalog,Point const & point,
    std::stop_token stop = {});

// Download inventory, not proof of complete valid samples, interpolation
// coverage or provider availability. Both products are retained; display
// prefers GLO30 wherever it is installed. No elevation reads.
enum class InstalledDem : std::uint8_t { None=0, Glo30=1, Glo90=2, Both=3 };
struct DemCoverageStrip
{
  int south,west,east; // Closed geographic bounds [south,south+1], [west,east].
  InstalledDem installed;
  friend bool operator==(DemCoverageStrip const &,DemCoverageStrip const &) = default;
};
// Geographic area patch, not a four-vertex GPU polygon. Bounds follow
// parallels and meridians; globe consumers must tessellate them. In
// particular a full-longitude rectangle must not collapse at the seam.
struct DemCoverageRectangle
{
  double south,west,north,east;
  InstalledDem installed;
  friend bool operator==(DemCoverageRectangle const &,DemCoverageRectangle const &) = default;
};
struct DemCoverageSummary
{
  // Spherical horizontal footprint areas, NOT terrain surface areas.
  // Exclusive states; overlap counted once in bothSquareMeters.
  double totalSquareMeters=0, fineOnlySquareMeters=0, coarseOnlySquareMeters=0,
      bothSquareMeters=0, missingSquareMeters=0;
};
struct DemCoverageChange
{
  TileKey key;
  InstalledDem previous,current;
  friend bool operator==(DemCoverageChange const &,DemCoverageChange const &) = default;
};
class DemCoverageField
{
public:
  // Inventory-only constructor. Duplicate keys are harmless. Each input
  // is bounded by the number of one-degree tiles on Earth.
  static DemCoverageField Build(std::span<TileKey const> glo30,
      std::span<TileKey const> glo90,std::stop_token stop = {});
  // Optional immutable catalog leases; validate product slots before use.
  static DemCoverageField FromCatalogs(CopernicusCatalog const * glo30,
      CopernicusCatalog const * glo90,std::stop_token stop = {});
  InstalledDem At(TileKey key) const;
  // Nominal tile footprint only, NOT CroppedSampleOwners. Half-open
  // coordinate convention with the north pole assigned to the last row.
  InstalledDem At(Point const & point) const;
  // Ordered nonempty, horizontally merged strips. Never merge across
  // +/-180. Exact inventory states, including Both, stay distinct.
  std::span<DemCoverageStrip const> Strips() const { return m_strips; }
  // Exact, disjoint interiors. Merge vertically adjacent identical
  // horizontal runs; no merge across antimeridian or missing cells.
  std::span<DemCoverageRectangle const> Rectangles() const { return m_rectangles; }
  // Intersect the immutable inventory geometry with a geographic area.
  // Wrapped areas return separate ordinary rectangles on either side;
  // no edge-only contacts and no positive-area overlap between results.
  std::vector<DemCoverageRectangle> Clip(DemArea const & area,
      std::stop_token stop = {}) const;
  // Fractionally clipped, latitude-weighted footprint statistics.
  DemCoverageSummary Summarize(DemArea const & area,std::stop_token stop = {}) const;
  // Only changes in installed-product state, not record replacement.
  // Caller handles inventory generation and analytical cache invalidation.
  std::vector<DemCoverageChange> ChangesSince(DemCoverageField const & previous,
      std::stop_token stop = {}) const;
private:
  DemCoverageField();
  std::vector<InstalledDem> m_cells;
  std::vector<DemCoverageStrip> m_strips;
  std::vector<DemCoverageRectangle> m_rectangles;
};
}  // namespace terrain
