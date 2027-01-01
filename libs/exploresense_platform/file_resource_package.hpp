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
// without replacing a preexisting file. On POSIX a hard-link-capable
// filesystem is required; unsupported filesystems fail closed.
// AlreadyExists on export means name occupied, not identical content.
TerrainPublication ExportResourceArchiveFile(std::filesystem::path const & target,
    api::ResourcePackage const & package,api::PackageResourceRead const & read,
    std::stop_token stop={});
api::ResourceZip OpenResourceArchiveFile(std::filesystem::path const & path,
    std::stop_token stop={});

// A caller-resolved leaf region with its display name. Boundary digest
// and map version refer to the same immutable geometry catalog.
// License/attribution are trusted provider metadata, not user guesses.
struct NamedDemArchiveRegion
{
  terrain::DemArchiveRegion selection;
  std::string name;
};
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

// Single encoded DEM resource in an initialized compatible ESD4 dataset.
// Model metadata must match except local quota. Source archive hash is
// checked unchanged; only the 32-byte envelope binding can be rebound
// to the destination manifest, no elevation recompression. Canonical
// provider Copernicus, record key TileKey::RecordName(), metadata key
// dataset.esd, matching version. No source deletion, implicit manifest
// change, replacement, network or cache UI. AlreadyExists means verified
// identical source bytes modulo this explicit quota binding.
TerrainPublication ImportTerrainArchiveRecord(std::filesystem::path const & root,
    api::ResourceZip const & archive,std::size_t index,std::stop_token stop={});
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
    std::stop_token stop={});
}  // namespace exploresense::platform
