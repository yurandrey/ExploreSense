// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "portable_hash/sha256.hpp"
#include <cstdint>
#include <optional>
#include <span>
#include <stop_token>
#include <string>
#include <vector>

namespace exploresense::api
{
// ESPM1 is a canonical, bounded manifest for a ZIP64 .espack container.
// No local paths, sync credentials or private user records in the schema.
// SHA-256 is integrity only, not a provider signature or license grant.
enum class PackageKind : std::uint8_t
{
  Map=1, Dem30=2, Dem90=3, Imagery=4, Overview=5, Dem30Metadata=6, Dem90Metadata=7
};
struct PackageRegion
{
  std::string id,name;
  friend bool operator==(PackageRegion const &,PackageRegion const &)=default;
};
struct PackageResource
{
  PackageKind kind;
  std::string provider,key,version,license,attribution;
  std::uint64_t bytes;
  portable_hash::Sha256Digest digest;
  // Sorted unique indices into the canonical region table; overview
  // explicitly global and has no region membership.
  std::vector<std::uint32_t> regions;
  friend bool operator==(PackageResource const &,PackageResource const &)=default;
};
struct ResourcePackage
{
  portable_hash::Sha256Digest boundaryDigest;
  std::uint64_t mapVersion;
  std::vector<PackageRegion> regions;
  std::vector<PackageResource> resources;
  friend bool operator==(ResourcePackage const &,ResourcePackage const &)=default;
};
inline constexpr std::size_t kMaxPackageRegions=65536;
inline constexpr std::size_t kMaxPackageResources=262144;
inline constexpr std::size_t kMaxPackageManifest=64*1024*1024;
inline constexpr std::uint64_t kMaxPackagePayload=16ULL*1024*1024*1024*1024;
// Canonical input: region ids and resource (kind,provider,key) sorted
// strictly ascending; reject duplicates even with different versions.
// Callers construct using a trusted snapshot, not archive-supplied paths.
std::uint64_t ValidateResourcePackage(ResourcePackage const & package);
std::vector<std::uint8_t> EncodeResourcePackage(ResourcePackage const & package);
ResourcePackage DecodeResourcePackage(std::span<std::uint8_t const> bytes);
inline constexpr char kPackageManifestEntry[]="manifest.espm";
std::string PackagePayloadEntry(std::size_t index);

// Container adapter supplies validated central directory entry metadata.
// Only the exact manifest and numeric payload entries are permitted.
// This does not parse ZIP, prove offsets disjoint or authenticate bytes;
// those checks and streaming digest verification remain reader duties.
struct PackageEntry
{
  std::string name;
  std::uint64_t bytes;
  bool storedRegular;
};
void ValidatePackageEntries(ResourcePackage const & package,std::uint64_t manifestBytes,
    std::span<PackageEntry const> entries);

// Explicit metadata-only regional import selection for supported map and
// DEM resources. Indices refer to the reviewed canonical archive manifest,
// not the current device's region catalog. A shared record is selected once.
// No imagery/overview, download, path resolution or payload verification.
struct RegionalPackageSelection
{
  std::vector<std::size_t> maps,dem30,dem90;
  std::optional<std::size_t> dem30Metadata,dem90Metadata;
  // Includes required DEM metadata; not destination quota or ZIP overhead.
  std::uint64_t payloadBytes=0;
  struct Missing
  {
    std::uint32_t region;
    PackageKind kind;
    friend bool operator==(Missing const &,Missing const &)=default;
  };
  // No matching record for this region/product in the archive. Presence
  // is NOT proof of complete geographic coverage or local compatibility.
  std::vector<Missing> missing;
};
// Region indices must be nonempty, strictly increasing and in range.
// At least one product must be explicitly selected. Unknown providers
// for selected records or missing/inconsistent required metadata fail
// closed. An empty result with missing entries is valid.
RegionalPackageSelection SelectRegionalPackageResources(ResourcePackage const & package,
    std::span<std::uint32_t const> regions,bool maps,bool dem30,bool dem90,
    std::stop_token stop={});

enum class PackageImportAction { Install, VerifyExisting, Conflict };
struct InstalledPackageResource
{
  PackageKind kind;
  std::string provider,key,version;
  std::uint64_t bytes;
  portable_hash::Sha256Digest digest;
};
struct PackageImportReview
{
  std::vector<PackageImportAction> actions;
  std::uint64_t newBytes=0;
  bool hasConflict=false;
};
// Metadata-only preflight. Equal identity/size/hash still requires
// actual local and archive payload verification before skipping.
PackageImportReview ReviewPackageImport(ResourcePackage const & package,
    std::span<InstalledPackageResource const> installed,std::stop_token stop={});
}  // namespace exploresense::api
