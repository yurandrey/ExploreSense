// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_copernicus_catalog.hpp"
#include "terrain/terrain_geometry.hpp"

#include <span>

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
}  // namespace terrain
