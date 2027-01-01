// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "terrain/terrain_copernicus_catalog.hpp"
#include "terrain/terrain_geoid.hpp"
#include "exploresense_api/reference_network.hpp"

#include <filesystem>
#include <functional>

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
  // Optional synchronous checkpoint is retained by opened readers;
  // its captures must outlive the directory and all readers.
  explicit FileTerrainDirectory(std::filesystem::path root,std::function<void()> checkpoint={});
  std::vector<terrain::CatalogEntry> List(std::size_t limit) const override;
  std::shared_ptr<terrain::IHeightBlockReader const> Open(std::string const & name) const override;
  std::filesystem::path const & Root() const { return m_root; }
private:
  std::filesystem::path m_root;
  std::shared_ptr<detail::LocalFileLock> m_lock;
  std::function<void()> m_checkpoint;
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
// Optional synchronous checkpoint may throw to cancel at file I/O and
// before publication. It runs on the calling worker, never another thread.
TerrainPublication ImportTerrainTile(std::filesystem::path const & root,
    terrain::TileKey key, std::filesystem::path const & tiff, std::stop_token stop = {},
    std::function<void()> checkpoint = {});
// Copy a committed encoded EST4 record between quiescent trusted local
// datasets (e.g. a removable drive and the device workspace). Both
// cooperative leases are held. Exact ESD4 binding, including quota,
// required; no implicit manifest changes, re-encoding or network.
// AlreadyExists means both records were verified with equal index/size;
// differing content is rejected. Source is never removed.
TerrainPublication CopyTerrainRecord(std::filesystem::path const & source,
    std::filesystem::path const & destination,terrain::TileKey key,
    std::stop_token stop = {});
// Exact logical identity of a Copernicus 2021 AWS COG tile. A provider
// adapter must resolve only this identity, not user-supplied URLs.
api::ReferenceResource CopernicusAwsResource(terrain::CopernicusProduct product,terrain::TileKey key);
struct TerrainDownloadResult
{
  api::FetchStatus fetch;
  std::optional<TerrainPublication> publication;
  std::optional<terrain::Sha256Digest> sourceDigest;
};
// Explicit worker operation for a precreated 2021 AWS COG dataset. Gate
// must come from trusted provider configuration with immutable exact sizes.
// Optional expected digest is trusted metadata, not inferred from the file.
// A computed digest without a pin is NOT proof of provider authenticity.
// Local I/O, invalid TIFF/manifest/quota and cancellation throw.
TerrainDownloadResult DownloadCopernicusTile(std::filesystem::path const & root,
    terrain::TileKey key,api::ReferenceGate & gate,
    std::optional<terrain::Sha256Digest> expectedDigest = {},std::stop_token stop = {});
// Reads the existing Java-installed ESG1 resource. No implicit download,
// ZIP extraction or replacement. The caller supplies its trusted path.
terrain::Egm2008Grid OpenInstalledGeoid(std::filesystem::path const & file,
                                      std::stop_token stop = {});
// Open a bounded ESG1 resource inside an immutable package file. Pin
// the PGM digest in addition to verifying the embedded ESG1 checksum.
// No extraction to persistent storage or platform/network dependency.
terrain::Egm2008Grid OpenGeoidRange(std::filesystem::path const & package,
    std::uint64_t offset,std::uint64_t length,terrain::Sha256Digest const & pgmDigest,
    std::stop_token stop = {});
}  // namespace exploresense::platform
