// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "terrain/terrain_copernicus_catalog.hpp"

#include <filesystem>

namespace exploresense::platform
{
namespace detail { struct LocalFileLock; }

// Cooperative exclusive dataset lease, including all opened readers. Root
// must be a precreated trusted private local directory. All writers must
// honor its sibling lock; no concurrent legacy Java/SAF/external writer.
// No hidden downloads or writes to the selected dataset by this reader.
class FileTerrainDirectory final : public terrain::ICopernicusDirectory
{
public:
  explicit FileTerrainDirectory(std::filesystem::path root);
  std::vector<terrain::CatalogEntry> List(std::size_t limit) const override;
  std::shared_ptr<terrain::IHeightBlockReader const> Open(std::string const & name) const override;
  std::filesystem::path const & Root() const { return m_root; }
private:
  std::filesystem::path m_root;
  std::shared_ptr<detail::LocalFileLock> m_lock;
};

enum class TerrainPublication { Published, AlreadyExists, UnknownOutcome };
// Explicit operations. Failures before publication throw; cancellation
// never interrupts the final atomic publication and sync sequence.
// AlreadyExists is NOT evidence that the supplied grid equals old data.
TerrainPublication InitializeTerrainDataset(std::filesystem::path const & root,
    terrain::CopernicusManifest const & manifest, std::stop_token stop = {});
TerrainPublication PublishTerrainTile(std::filesystem::path const & root,
    terrain::TileKey key, terrain::IRegularNodeGrid const & grid, std::stop_token stop = {});
// Import a locally acquired immutable TIFF. Provider identity/authentication
// and downloading are separate responsibilities of the acquisition adapter.
TerrainPublication ImportTerrainTile(std::filesystem::path const & root,
    terrain::TileKey key, std::filesystem::path const & tiff, std::stop_token stop = {});
}  // namespace exploresense::platform
