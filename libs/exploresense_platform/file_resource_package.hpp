// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "exploresense_api/resource_zip.hpp"
#include "exploresense_platform/file_terrain.hpp"
#include "terrain/terrain_coverage.hpp"

namespace exploresense::platform
{
// Trusted selected filesystem paths, serialized worker use. Caller holds
// immutable resource/archive leases and excludes external mutation. These
// are native filesystem adapters, not Android SAF or a generic extractor.
// Export stages, flushes, rereads/verifies all bytes, then publishes
// without replacing a preexisting file. Linux tries atomic no-replace
// rename, otherwise POSIX hard-link publication; unsupported filesystems
// fail closed. Android document-provider URIs require a separate adapter.
// AlreadyExists on export means name occupied, not identical content.
TerrainPublication ExportResourceArchiveFile(std::filesystem::path const & target,
    api::ResourcePackage const & package,api::PackageResourceRead const & read,
    std::stop_token stop={});
api::ResourceZip OpenResourceArchiveFile(std::filesystem::path const & path,
    std::stop_token stop={});

#ifndef _WIN32
// Seekable regular document descriptors (e.g. Android SAF). Duplicate
// descriptor with CLOEXEC; caller retains original ownership. Read uses
// pread, so neither the original nor copied descriptor's offset changes.
// Caller must ensure immutable contents for archive lifetime. No path,
// extraction, or full archive copy. Reject pipe/unknown-size providers.
// Optional checkpoint runs on the reading thread; any captured state
// must outlive the returned ResourceZip and all reads.
api::ResourceZip OpenResourceArchiveDescriptor(int fd,std::stop_token stop={},
    std::function<void()> checkpoint={});
// Reopen a reviewed archive and reject changed canonical manifest before
// any resource-specific staging. The pin is integrity, not authenticity.
api::ResourceZip OpenReviewedResourceArchiveDescriptor(int fd,
    portable_hash::Sha256Digest const & manifestPin,std::stop_token stop={},
    std::function<void()> checkpoint={});
// Write only to an exclusively owned NEW EMPTY read/write document,
// with positional I/O, fsync and complete readback. No truncation or
// overwrite of existing documents. On failure it may contain partial
// bytes: the provider owner must discard/delete its own new document.
// This is verification, not atomic document-provider publication.
// Optional checkpoint may throw before or during write/readback; a
// failed output is never a successful publication, even if all bytes exist.
std::uint64_t WriteResourceArchiveDescriptor(int fd,api::ResourcePackage const & package,
    api::PackageResourceRead const & read,std::stop_token stop={},
    std::function<void()> checkpoint={});
#endif

// Non-destructive map storage copy. Trusted application roots, held
// quiescent by the owner for the entire call. Root and numeric version
// directory .mwm files plus the optional root countries.txt catalog;
// derived indexes and unrelated data stay put. Counts include catalog.
// All new files are staged and verified before any publication. Identical
// existing files are accepted and synced; conflicting or destination-only
// maps/catalog are rejected, never merged or replaced. Failure
// during publication may leave verified copies, but never deletes sources.
// Caller must not switch roots on failure. On retry, only abandoned
// regular single-link destination copy stages are discarded under both
// locks after final-file preflight; unrelated temporary files and aliases
// are preserved. Source retirement is a separate durable transaction;
// this function never removes source files.
struct MapStorageCopyResult
{
  std::size_t copied=0,identical=0;
  std::uint64_t copiedBytes=0;
};
MapStorageCopyResult CopyMapStorage(std::filesystem::path const & source,
    std::filesystem::path const & destination,std::stop_token stop={});

// Trusted catalog descriptor, obtained independently of the archive.
// Validator checks the actual file against the trusted provider catalog
// (not merely against the archive's own SHA-256). Paths are supplied by
// the application, never derived from untrusted manifest keys.
struct MapArchiveFile
{
  std::string regionId;
  std::filesystem::path path;
  std::uint64_t version,bytes;
  std::function<bool(std::filesystem::path const &)> verify;
  // Independent immutable catalog checksum identity, required for split import.
  std::string catalogPin={};
};
struct MapArchiveExportResult
{
  TerrainPublication publication;
  std::vector<std::string> missing;
  std::uint64_t payloadBytes;
};
// Export current catalog maps for explicit leaf regions only. No
// bundled world, diff files, old versions or automatic download.
// Caller must hold a quiescent map-storage lease through the operation.
MapArchiveExportResult ExportSelectedMapArchive(std::filesystem::path const & target,
    std::span<api::PackageRegion const> regions,std::span<MapArchiveFile const> installed,
    terrain::Sha256Digest const & boundaryDigest,std::uint64_t mapVersion,std::stop_token stop={});
// Verify/stage a single map against independent trusted metadata and
// publish to an application-selected canonical location. Caller owns
// storage reservation, registration and any map lifecycle callbacks.
// Never overwrite an existing conflicting map.
TerrainPublication ImportMapArchiveFile(MapArchiveFile const & destination,
    api::ResourceZip const & archive,std::size_t index,std::stop_token stop={});

// Move-only verified staging capability. Its destructor removes an
// unpublished stage. Worker never modifies the final map or Storage.
// Trusted private directory must remain immutable to external writers;
// operation coordinator must keep the stage alive and discard on cancel.
class PreparedMapArchive
{
public:
  ~PreparedMapArchive();
  PreparedMapArchive(PreparedMapArchive &&) noexcept;
  PreparedMapArchive & operator=(PreparedMapArchive &&) noexcept;
  PreparedMapArchive(PreparedMapArchive const &)=delete;
  PreparedMapArchive & operator=(PreparedMapArchive const &)=delete;
private:
  struct Impl;
  explicit PreparedMapArchive(std::unique_ptr<Impl> impl);
  std::unique_ptr<Impl> m_impl;
  friend PreparedMapArchive StageMapArchiveFile(MapArchiveFile const &,api::ResourceZip const &,
      std::size_t,std::stop_token,std::function<void()>);
  friend TerrainPublication PublishPreparedMapArchive(PreparedMapArchive,
      MapArchiveFile const &,std::stop_token);
};
// Only new files; installed map verification/recovery uses the existing
// synchronous API until an equivalent identity lease is available.
PreparedMapArchive StageMapArchiveFile(MapArchiveFile const & destination,
    api::ResourceZip const & archive,std::size_t index,std::stop_token stop={},
    std::function<void()> checkpoint={});
#ifndef _WIN32
// Worker-side document adapter. No retained descriptor or callback in
// the prepared capability. No registration/publication here. The owner
// thread must revalidate its trusted destination before committing.
PreparedMapArchive StageMapArchiveDescriptor(MapArchiveFile const & destination,
    int fd,portable_hash::Sha256Digest const & manifestPin,std::size_t index,
    std::stop_token stop={},std::function<void()> checkpoint={});
#endif
// Fresh trusted descriptor must match the one used by the worker.
// No second payload read. A newly occupied destination is a conflict,
// not a verified skip. Consumes the capability on success or failure.
TerrainPublication PublishPreparedMapArchive(PreparedMapArchive prepared,
    MapArchiveFile const & current,std::stop_token stop={});

// A caller-resolved leaf region with its display name. Boundary digest
// and map version refer to the same immutable geometry catalog.
// License/attribution are trusted provider metadata, not user guesses.
struct NamedDemArchiveRegion
{
  terrain::DemArchiveRegion selection;
  std::string name;
};
// Worker-side metadata-only review under a cooperative dataset lease.
// No payload decompression, output file or network. Return the exact
// catalog identity to be supplied in DemArchiveSource; export reacquires
// the lease and rejects stale review before publication. Missing records
// and interrupted imports remain explicit. Product mismatch is an error.
terrain::DemArchivePlan ReviewRegionalDemArchive(std::filesystem::path const & root,
    terrain::CopernicusProduct expectedProduct,std::span<NamedDemArchiveRegion const> regions,
    terrain::CoveragePurpose purpose,std::stop_token stop={},
    std::function<void()> checkpoint={});

struct DemArchiveExportResult
{
  TerrainPublication publication;
  terrain::DemArchivePlan plan;
};
// Recompute selection under the same lease used for hashing and writing.
// The reviewed source identity must match. One product per operation;
// records shared by selected regions are emitted exactly once.
DemArchiveExportResult ExportSelectedDemArchive(std::filesystem::path const & root,
    std::filesystem::path const & target,std::span<NamedDemArchiveRegion const> regions,
    terrain::CoveragePurpose purpose,terrain::Sha256Digest const & reviewedIdentity,
    terrain::Sha256Digest const & boundaryDigest,std::uint64_t mapVersion,
    std::string const & license,std::string const & attribution,std::stop_token stop={});

// Each explicitly selected product has an independent immutable source
// identity. Both can contribute the same geographic tile to one archive.
struct DemArchiveSource
{
  std::filesystem::path root;
  terrain::Sha256Digest reviewedIdentity;
  std::string license,attribution;
};
struct CombinedDemArchiveExportResult
{
  TerrainPublication publication;
  std::vector<terrain::DemArchivePlan> plans;
};
CombinedDemArchiveExportResult ExportCombinedDemArchive(
    std::optional<DemArchiveSource> const & fine,std::optional<DemArchiveSource> const & coarse,
    std::filesystem::path const & target,std::span<NamedDemArchiveRegion const> regions,
    terrain::CoveragePurpose purpose,terrain::Sha256Digest const & boundaryDigest,
    std::uint64_t mapVersion,std::stop_token stop={});

// A present map span means maps were explicitly selected (even if no
// current map is installed). An absent span means maps were not selected.
// Both DEM sources are optional. Missing selected resources are reported,
// not downloaded. If nothing is installed the operation fails without
// creating an archive. Map storage must remain quiescent throughout.
struct RegionalArchiveExportResult
{
  TerrainPublication publication;
  std::vector<terrain::DemArchivePlan> demPlans;
  std::vector<std::string> missingMaps;
  std::uint64_t mapBytes;
  // Identity of the trusted prepared manifest, never derived from a
  // second read of a mutable destination. Only Published proves readback.
  terrain::Sha256Digest manifestSha256{};
  std::uint64_t payloadBytes=0;
};
RegionalArchiveExportResult ExportRegionalArchive(
    std::optional<std::span<MapArchiveFile const>> maps,
    std::optional<DemArchiveSource> const & fine,std::optional<DemArchiveSource> const & coarse,
    std::filesystem::path const & target,std::span<NamedDemArchiveRegion const> regions,
    terrain::CoveragePurpose purpose,terrain::Sha256Digest const & boundaryDigest,
    std::uint64_t mapVersion,std::stop_token stop={});

#ifndef _WIN32
// Same regional planner and immutable leases as the path-based export.
// Caller owns a new empty read/write document and cleanup on failure.
// Published denotes verified document bytes, not atomic SAF publication.
// Validate output before expensive source preparation. The optional
// synchronous checkpoint runs during inventory, source I/O and output
// readback; blocking provider I/O and the independent map validator
// cannot be interrupted mid-call. No retained callback on return.
RegionalArchiveExportResult ExportRegionalArchiveDescriptor(
    std::optional<std::span<MapArchiveFile const>> maps,
    std::optional<DemArchiveSource> const & fine,std::optional<DemArchiveSource> const & coarse,
    int fd,std::span<NamedDemArchiveRegion const> regions,
    terrain::CoveragePurpose purpose,terrain::Sha256Digest const & boundaryDigest,
    std::uint64_t mapVersion,std::stop_token stop={},std::function<void()> checkpoint={});
#endif

// Single encoded DEM resource in an initialized compatible ESD4 dataset.
// Model metadata must match except local quota. Source archive hash is
// checked unchanged; only the 32-byte envelope binding can be rebound
// to the destination manifest, no elevation recompression. Canonical
// provider Copernicus, record key TileKey::RecordName(), metadata key
// dataset.esd, matching version. No source deletion, implicit manifest
// change, replacement, network or cache UI. AlreadyExists means verified
// identical source bytes modulo this explicit quota binding.
TerrainPublication ImportTerrainArchiveRecord(std::filesystem::path const & root,
    api::ResourceZip const & archive,std::size_t index,std::stop_token stop={},
    std::function<void()> checkpoint={});
// Explicit selected indices of one product, strictly increasing.
// Preflight checks all selected archive hashes, native metadata,
// installed conflicts and aggregate quota under one destination lease.
// New native records are validated at their individual publication.
// Not an archive-wide transaction: completed indices remain installed
// if later I/O, native validation or cancellation stops the batch.
enum class DemBatchState { Complete, Cancelled, Failed, UnknownOutcome };
struct DemBatchImportResult
{
  DemBatchState state=DemBatchState::Complete;
  std::vector<std::size_t> published,verifiedExisting;
  std::optional<std::size_t> stoppedAt;
  std::string error;
};
DemBatchImportResult ImportSelectedDemArchive(std::filesystem::path const & root,
    api::ResourceZip const & archive,std::span<std::size_t const> indices,
    std::stop_token stop={},std::function<void()> checkpoint={});
}  // namespace exploresense::platform
