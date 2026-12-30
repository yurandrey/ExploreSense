// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_height_codec.hpp"

namespace terrain
{
// EGB1 block framing, byte 0 = raw, 1 = zlib of row-reset delta words.
// The encoder uses raw fallback unless compression strictly saves space.
// The decoder accepts exactly one complete zlib stream, with exact expanded
// length and no trailing input. No file or platform-specific dependencies.
std::vector<std::uint8_t> CompressHeightBlock(std::span<std::uint16_t const> codes,
    std::size_t rows, std::size_t columns, std::stop_token stop = {});
std::vector<std::uint16_t> DecompressHeightBlock(std::span<std::uint8_t const> block,
    std::size_t rows, std::size_t columns, std::stop_token stop = {});
}  // namespace terrain
