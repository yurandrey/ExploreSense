// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "terrain/terrain_geometry.hpp"
#include "terrain/terrain_grid.hpp"

#include <cmath>
#include <limits>
#include <stdexcept>
#include <stop_token>
#include <string>

namespace terrain
{
struct SurfaceInfo
{
  std::string dataset;
  std::string release;
  Datum datum;
  std::string attribution;
  double latitudeSpacingDegrees;
  double longitudeSpacingDegrees;

  SurfaceInfo(std::string dataset, std::string release, Datum datum, std::string attribution,
              double latitudeSpacingDegrees, double longitudeSpacingDegrees);

  friend bool operator==(SurfaceInfo const &, SurfaceInfo const &) = default;
};

enum class ReadingStatus
{
  Available,
  NoData,
  NoTile
};

struct Reading
{
  ReadingStatus status;
  double heightMeters;

  Reading();
  Reading(ReadingStatus status, double heightMeters);
  bool IsAvailable() const { return status == ReadingStatus::Available; }
};

struct Spacing
{
  double latitudeDegrees;
  double longitudeDegrees;

  Spacing(double latitudeDegrees, double longitudeDegrees);
};

// A fixed-provenance elevation source. Implementations must not acquire data
// implicitly; the selected dataset must remain stable for each calculation.
class IElevationSurface
{
public:
  virtual ~IElevationSurface() = default;
  virtual SurfaceInfo GetInfo() const = 0;
  virtual Spacing GetSpacingAt(Point const & point) const;
  virtual Reading GetElevation(Point const & point) const = 0;
};

class OperationCancelled final : public std::runtime_error
{
public:
  OperationCancelled() : std::runtime_error("Terrain calculation cancelled") {}
};

inline void CheckCancelled(std::stop_token stop)
{
  if (stop.stop_requested())
    throw OperationCancelled();
}
}  // namespace terrain
