#pragma once

#include "kml/types.hpp"

#include <cmath>
#include <cstdint>
#include <locale>
#include <sstream>
#include <string_view>

namespace kml
{
inline constexpr char kExploreSenseMeasurementsProperty[] = "exploresense_measurements_v1";

// The native recorder stores millisecond UTC and exact retained segment/point
// indices. Legacy KML/GPX geometry serializes timestamps to whole seconds.
// Accept that loss of precision, but never silently remap indices or fields.
inline bool ValidateExploreSenseMeasurements(std::string_view encoded, MultiGeometry const & geometry)
{
  if (encoded.size() < 3 || encoded.substr(0, 2) != "1;" ||
      geometry.m_lines.size() != geometry.m_timestamps.size())
    return false;

  size_t previousSegment = 0, previousPoint = 0;
  unsigned fields = 0;
  bool first = true;
  for (size_t start = 2; start < encoded.size();)
  {
    auto const end = encoded.find(';', start);
    auto const row = encoded.substr(start, end == std::string_view::npos ? end : end - start);
    if (row.empty() || row.size() > 256)
      return false;
    std::istringstream in{std::string(row)};
    in.imbue(std::locale::classic());
    int64_t utc = 0;
    size_t segment = 0, point = 0;
    int field = 0, source = 0, derived = 0;
    double value = 0, uncertainty = 0, offset = 0;
    auto comma = [&in]()
    {
      char c = 0;
      return bool(in.get(c)) && c == ',';
    };
    if (!(in >> utc) || !comma() || !(in >> segment) || !comma() ||
        !(in >> point) || !comma() || !(in >> field) || !comma() ||
        !(in >> value) || !comma() || !(in >> uncertainty) || !comma() ||
        !(in >> offset) || !comma() || !(in >> source) || !comma() ||
        !(in >> derived) || in.peek() != std::char_traits<char>::eof())
      return false;

    if (utc <= 0 || utc >= 253402300800000LL || field < 1 || field > 12 ||
        !std::isfinite(value) ||
        !(uncertainty == -1 || (std::isfinite(uncertainty) && uncertainty >= 0)) ||
        !(std::abs(offset) <= 60000) || source < 1 || source > 5 ||
        (derived != 0 && derived != 1) ||
        segment >= geometry.m_lines.size() ||
        point >= geometry.m_lines[segment].size() ||
        geometry.m_timestamps[segment].size() != geometry.m_lines[segment].size())
      return false;

    double const time = geometry.m_timestamps[segment][point];
    if (!std::isfinite(time) || time <= 0 || time >= 253402300800.0 ||
        (time == std::floor(time) ? static_cast<int64_t>(time) != utc / 1000
                                  : std::llround(time * 1000) != utc))
      return false;

    if (!first && (segment < previousSegment ||
                   (segment == previousSegment && point < previousPoint)))
      return false;
    if (first || segment != previousSegment || point != previousPoint)
      fields = 0;
    unsigned const bit = 1u << (field - 1);
    if ((fields & bit) != 0)
      return false;
    fields |= bit;
    previousSegment = segment;
    previousPoint = point;
    first = false;
    if (end == std::string_view::npos)
      return true;
    start = end + 1;
  }
  return false; // Trailing delimiter or missing record.
}
}  // namespace kml
