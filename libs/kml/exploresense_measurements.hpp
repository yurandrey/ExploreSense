#pragma once

#include "kml/types.hpp"

#include <array>
#include <cmath>
#include <optional>
#include <cstdint>
#include <locale>
#include <sstream>
#include <string_view>

namespace kml
{
inline constexpr char kExploreSenseMeasurementsProperty[] = "exploresense_measurements_v1";
inline constexpr size_t kExploreSenseMeasurementFields = 14;

// Explicit EGM2008 observations have immutable source/derivation semantics.
// Legacy fields retain their original validation; they are never reinterpreted.
inline bool ValidExploreSenseHeightProvenance(int field, double value, double uncertainty,
                                             double offset, int source, bool derived)
{
  if (field == 13)
    return source == 2 && derived && offset == 0 && uncertainty == -1 &&
           value >= -32767 && value <= 32767;
  if (field == 14)
    return source == 1 && derived && std::abs(offset) <= 5000 &&
           value >= -500 && value <= 11000;
  return true;
}

// The native recorder stores millisecond UTC and exact retained segment/point
// indices. Legacy KML/GPX geometry serializes timestamps to whole seconds.
// Accept that loss of precision, but never silently remap indices or fields.
template <typename Visitor>
bool VisitExploreSenseMeasurements(std::string_view encoded, MultiGeometry const & geometry, Visitor && visit)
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

    if (utc <= 0 || utc >= 253402300800000LL || field < 1 || field > static_cast<int>(kExploreSenseMeasurementFields) ||
        !std::isfinite(value) ||
        !(uncertainty == -1 || (std::isfinite(uncertainty) && uncertainty >= 0)) ||
        !(std::abs(offset) <= 60000) || source < 1 || source > 5 ||
        (derived != 0 && derived != 1) ||
        !ValidExploreSenseHeightProvenance(field, value, uncertainty, offset, source, derived != 0) ||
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
    visit(segment, point, utc, field, value, uncertainty, offset, source, derived != 0);
    previousSegment = segment;
    previousPoint = point;
    first = false;
    if (end == std::string_view::npos)
      return true;
    start = end + 1;
  }
  return false; // Trailing delimiter or missing record.
}
inline bool ValidateExploreSenseMeasurements(std::string_view encoded, MultiGeometry const & geometry)
{
  return VisitExploreSenseMeasurements(encoded, geometry, [](auto...) {});
}

struct ExploreSenseFieldSummary
{
  size_t m_count = 0;
  double m_min = 0;
  double m_max = 0;
  double m_mean = 0;
  size_t m_derived = 0;
  size_t m_withUncertainty = 0;
  unsigned m_sources = 0;
};

// Sample-weighted statistics, not time-weighted. Headings are circular
// quantities: callers must not present their linear min/max/mean as meaningful.
inline std::optional<std::array<ExploreSenseFieldSummary, kExploreSenseMeasurementFields>> SummarizeExploreSenseMeasurements(
    std::string_view encoded, MultiGeometry const & geometry)
{
  std::array<ExploreSenseFieldSummary, kExploreSenseMeasurementFields> result{};
  if (!VisitExploreSenseMeasurements(encoded, geometry,
      [&](size_t, size_t, int64_t, int field, double value, double uncertainty, double, int source, bool derived)
      {
        auto & s = result[field - 1];
        ++s.m_count;
        if (s.m_count == 1)
          s.m_min = s.m_max = s.m_mean = value;
        else
        {
          if (value < s.m_min) s.m_min = value;
          if (value > s.m_max) s.m_max = value;
          double const weight = 1.0 / static_cast<double>(s.m_count);
          s.m_mean = s.m_mean * (1.0 - weight) + value * weight;
        }
        s.m_derived += derived ? 1 : 0;
        s.m_withUncertainty += uncertainty >= 0 ? 1 : 0;
        s.m_sources |= 1u << (source - 1);
      }))
    return std::nullopt;
  return result;
}
}  // namespace kml
