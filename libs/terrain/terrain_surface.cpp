// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_surface.hpp"

#include <algorithm>
#include <utility>

namespace terrain
{
namespace
{
bool IsValidDatum(Datum datum)
{
  switch (datum)
  {
  case Datum::Unknown:
  case Datum::Egm96:
  case Datum::Egm2008:
  case Datum::Wgs84Ellipsoid:
    return true;
  }
  return false;
}

bool IsValidReadingStatus(ReadingStatus status)
{
  return status == ReadingStatus::Available || status == ReadingStatus::NoData ||
         status == ReadingStatus::NoTile;
}

bool ValidSpacing(double value)
{
  return std::isfinite(value) && value > 0.0 && value <= 180.0;
}
bool HasText(std::string const & value)
{
  // Match Java String.trim(): a metadata identifier must contain a byte > U+0020.
  return std::any_of(value.begin(), value.end(), [](unsigned char c) { return c > 0x20; });
}
}  // namespace

SurfaceInfo::SurfaceInfo(std::string datasetValue, std::string releaseValue, Datum datumValue,
                         std::string attributionValue, double latitudeSpacing,
                         double longitudeSpacing)
  : dataset(std::move(datasetValue))
  , release(std::move(releaseValue))
  , datum(datumValue)
  , attribution(std::move(attributionValue))
  , latitudeSpacingDegrees(latitudeSpacing)
  , longitudeSpacingDegrees(longitudeSpacing)
{
  if (!HasText(dataset) || !HasText(release) || !IsValidDatum(datum) ||
      !ValidSpacing(latitudeSpacingDegrees) || !ValidSpacing(longitudeSpacingDegrees))
    throw std::invalid_argument("Invalid terrain provenance");
}

Reading::Reading()
  : status(ReadingStatus::NoData), heightMeters(std::numeric_limits<double>::quiet_NaN())
{}

Reading::Reading(ReadingStatus statusValue, double height)
  : status(statusValue), heightMeters(height)
{
  if (!IsValidReadingStatus(status) ||
      (status == ReadingStatus::Available && !std::isfinite(heightMeters)) ||
      (status != ReadingStatus::Available && !std::isnan(heightMeters)))
    throw std::invalid_argument("Invalid terrain reading");
}

Spacing::Spacing(double latitude, double longitude)
  : latitudeDegrees(latitude), longitudeDegrees(longitude)
{
  if (!ValidSpacing(latitudeDegrees) || !ValidSpacing(longitudeDegrees))
    throw std::invalid_argument("Invalid terrain spacing");
}

Spacing IElevationSurface::GetSpacingAt(Point const & point) const
{
  (void)point;
  auto const info = GetInfo();
  return {info.latitudeSpacingDegrees, info.longitudeSpacingDegrees};
}
}  // namespace terrain
