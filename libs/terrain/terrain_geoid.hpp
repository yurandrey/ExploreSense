// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_block_file.hpp"
#include "terrain/terrain_geometry.hpp"

namespace terrain
{
// Offline geoid separation N, not elevation above the geoid. GeographicLib
// EGM2008 five-minute PGM grid, big-endian UInt16, periodic longitude.
// The ESG1 resource envelope verifies the local PGM checksum; authentic
// provider acquisition and atomic file publication remain caller duties.
class Egm2008Grid
{
public:
  static constexpr int kWidth = 4320, kHeight = 2161;
  static constexpr std::size_t kSampleBytes = 2ULL * kWidth * kHeight;
  static constexpr std::size_t kMaxHeader = 4096;
  static Egm2008Grid ReadPgm(IHeightBlockReader const & reader, std::stop_token stop = {});
  static Egm2008Grid ReadResource(IHeightBlockReader const & reader, std::stop_token stop = {});
  double Separation(Point const & point) const;
  double OrthometricHeight(Point const & point, double ellipsoidalMeters) const;
  double EllipsoidalHeight(Point const & point,double orthometricMeters) const;
  // Convert EGM2008 H to WGS84 h before Cartesian placement.
  EarthPosition EarthPositionAt(Point const & point,double orthometricMeters) const;
private:
  Egm2008Grid(std::vector<std::uint8_t> bytes, std::size_t dataOffset, double offset, double scale);
  static Egm2008Grid Parse(std::vector<std::uint8_t> bytes, std::stop_token stop);
  int Raw(int x, int y) const;
  // Retain original PGM bytes: no duplicate global decoded grid.
  std::vector<std::uint8_t> m_bytes;
  std::size_t m_dataOffset;
  double m_offset, m_scale;
};
}  // namespace terrain
