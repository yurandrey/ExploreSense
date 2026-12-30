// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <span>
#include <stop_token>
#include <vector>

namespace terrain
{
inline constexpr std::uint16_t kMissingHeightCode = 65535;
inline constexpr double kMinEncodedHeight = -1000.0;
inline constexpr double kMaxEncodedHeight = 12106.8;
inline constexpr std::size_t kHeightBlockSide = 128;

// Existing EGM2008 canonical format, 0.2 m quantization, no per-tile offsets.
// NaN maps to missing; infinities and out-of-range values are rejected.
std::uint16_t QuantizeHeight(double height);
double DecodeHeight(std::uint16_t code);

enum class HeightPayload { Raw, RowDelta };

// Exactly two big-endian bytes per sample. RowDelta is modular UInt16
// subtraction with the predictor reset on each row. This is the payload
// inside EGB1 block encoding 0 (raw) or 1 (zlib-compressed row delta).
// Compression framing and integrity verification are separate concerns.
std::vector<std::uint8_t> PackHeightPayload(std::span<std::uint16_t const> codes,
    std::size_t rows, std::size_t columns, HeightPayload payload, std::stop_token stop = {});
std::vector<std::uint16_t> UnpackHeightPayload(std::span<std::uint8_t const> bytes,
    std::size_t rows, std::size_t columns, HeightPayload payload, std::stop_token stop = {});
}  // namespace terrain
