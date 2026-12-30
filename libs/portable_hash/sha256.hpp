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
Sha256Digest Sha256(std::span<std::uint8_t const> bytes);
}  // namespace portable_hash
