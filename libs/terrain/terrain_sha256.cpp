// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_sha256.hpp"
#include "portable_hash/sha256.hpp"

namespace terrain
{
Sha256Digest Sha256(std::span<std::uint8_t const> bytes)
{
  return portable_hash::Sha256(bytes);
}
}  // namespace terrain
