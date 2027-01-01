// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "storage/storage_defines.hpp"
#include "terrain/terrain_coverage.hpp"
#include "exploresense_platform/file_resource_package.hpp"

namespace storage
{
class Storage;
class CountryInfoReader;

struct ResourceRegionSelection
{
  // Map catalog version is informational, not a hash of packed polygons.
  // Export manifest must also bind the actual boundary resource.
  std::int64_t mapVersion;
  CountriesVec leafIds;
  std::vector<terrain::DemArchiveRegion> demRegions;
};
// Called on the storage owner thread with a matching immutable polygon
// reader. Explicitly selected groups are expanded, shared leaves deduped.
// A missing polygon is an error, not a rectangular/global fallback.
ResourceRegionSelection ResolveResourceRegions(Storage const & storage,
    CountryInfoReader const & boundaries,std::span<CountryId const> selected,
    std::stop_token stop = {});
// Read-only current catalog snapshot on Storage's owner thread.
// The caller must prevent downloads/deletions/updates for selected files
// until export ends. This does not acquire such a reservation.
struct MapArchiveSelection
{
  std::uint64_t mapVersion;
  std::vector<exploresense::api::PackageRegion> regions;
  std::vector<exploresense::platform::MapArchiveFile> installed;
};
MapArchiveSelection ResolveMapArchiveSelection(Storage const & storage,
    std::span<CountryId const> selectedLeaves,std::stop_token stop={});
// Construct independently trusted destination descriptor for a selected
// current leaf. Destination path must come from the storage owner, not
// archive metadata. No reservation or registration performed here.
exploresense::platform::MapArchiveFile DescribeMapArchiveDestination(Storage const & storage,
    CountryId const & leaf,std::filesystem::path const & path);
}  // namespace storage
