// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_block_file.hpp"

#include <string>

namespace terrain
{
enum class CopernicusProduct { Glo30, Glo90 };
enum class CopernicusLayout { ClosedDged, CroppedCog };

class TileKey
{
public:
  TileKey(int south, int west);
  int South() const { return m_south; }
  int West() const { return m_west; }
  std::string RecordName() const;
  friend bool operator==(TileKey const &, TileKey const &) = default;
private:
  int m_south, m_west;
};

std::size_t CopernicusRows(CopernicusProduct product);
std::size_t CopernicusColumns(CopernicusProduct product, TileKey key);

// Immutable ESD4 metadata, with Java modified UTF-8 encoded UTF-16 units.
// The digest binds exact bytes. Legacy ESD2/3 are not interpreted as ESD4.
class CopernicusManifest
{
public:
  static constexpr std::size_t kMaxBytes = 4096;
  static constexpr std::uint64_t kMaxBudget = 2ULL * 1024 * 1024 * 1024 * 1024;
  static CopernicusManifest Create(CopernicusProduct product, CopernicusLayout layout,
      std::u16string release, std::u16string attribution, std::uint64_t budget);
  static CopernicusManifest Parse(std::span<std::uint8_t const> bytes);
  static CopernicusManifest Read(IHeightBlockReader const & reader, std::stop_token stop = {});
  CopernicusProduct Product() const { return m_product; }
  CopernicusLayout Layout() const { return m_layout; }
  std::u16string const & Release() const { return m_release; }
  std::u16string const & Attribution() const { return m_attribution; }
  std::uint64_t Budget() const { return m_budget; }
  Sha256Digest const & Binding() const { return m_binding; }
  std::vector<std::uint8_t> const & Bytes() const { return m_bytes; }
  std::uint64_t MaximumRecordBytes(TileKey key) const;
private:
  CopernicusManifest(CopernicusProduct product, CopernicusLayout layout, std::u16string release,
      std::u16string attribution, std::uint64_t budget, std::vector<std::uint8_t> bytes,
      Sha256Digest binding);
  CopernicusProduct m_product;
  CopernicusLayout m_layout;
  std::u16string m_release, m_attribution;
  std::uint64_t m_budget;
  std::vector<std::uint8_t> m_bytes;
  Sha256Digest m_binding;
};

// A quota is a local policy, not a change to the elevation model.
// Keep ESD4/EST4 exact binding for installed data. A verified transfer
// may rebind the envelope only between manifests differing in budget.
bool SameCopernicusModel(CopernicusManifest const & a,CopernicusManifest const & b);
// Verify the original EST4 identity and binding, then replace only
// the binding bytes in the header. Caller must independently verify
// the full original bytes and all native blocks before publication.
// This is not a general record validator or a format conversion.
void RebindCopernicusRecordHeader(std::span<std::uint8_t> header,
    CopernicusManifest const & source,CopernicusManifest const & destination,TileKey key);

// Read EST4 envelope and EGB1 payload from one immutable opened resource.
// The returned file checks cropped edges before a block can enter the cache.
std::shared_ptr<HeightBlockFile const> OpenCopernicusRecord(
    std::shared_ptr<IHeightBlockReader const> reader, CopernicusManifest const & manifest,
    TileKey key, std::stop_token stop = {});

// Exclusive empty stage, immutable geographically registered grid.
// Caller owns cleanup on failure, readback and publication.
void WriteCopernicusRecord(IHeightBlockStage & stage, CopernicusManifest const & manifest,
    TileKey key, IRegularNodeGrid const & grid, std::stop_token stop = {});
}  // namespace terrain
