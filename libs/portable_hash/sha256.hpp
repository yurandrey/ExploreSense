// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <array>
#include <cstdint>
#include <span>

namespace portable_hash
{
using Sha256Digest = std::array<std::uint8_t, 32>;

// SHA-256 per FIPS 180-4, used for content integrity.
// A checksum is not authentication of an untrusted dataset.
// Incremental SHA-256; Digest is a non-destructive snapshot. No allocation
// proportional to input size and no platform dependency.
class Sha256Stream
{
public:
  void Update(std::span<std::uint8_t const> bytes);
  Sha256Digest Digest() const;
private:
  std::array<std::uint32_t,8> m_state{0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,
      0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19};
  std::array<std::uint8_t,64> m_tail{};
  std::uint64_t m_size=0;
};
Sha256Digest Sha256(std::span<std::uint8_t const> bytes);
}  // namespace portable_hash
