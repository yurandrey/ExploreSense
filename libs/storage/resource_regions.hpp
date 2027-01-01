// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "storage/storage_defines.hpp"
#include "terrain/terrain_coverage.hpp"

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
}  // namespace storage
