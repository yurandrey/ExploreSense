// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "exploresense_api/resource_zip.hpp"
#include "exploresense_platform/file_terrain.hpp"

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

// Single encoded DEM resource in an already initialized matching ESD4
// dataset. Canonical convention: provider Copernicus, record key is
// TileKey::RecordName(), metadata key dataset.esd, matching version.
// Verifies archive and local/native formats before publication. No source
// deletion, implicit manifest change, replacement, network or cache UI.
// AlreadyExists here means identical bytes and verified records.
TerrainPublication ImportTerrainArchiveRecord(std::filesystem::path const & root,
    api::ResourceZip const & archive,std::size_t index,std::stop_token stop={});
}  // namespace exploresense::platform
