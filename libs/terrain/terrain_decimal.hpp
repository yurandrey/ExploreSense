// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cmath>
#include <locale>
#include <sstream>
#include <string>
#include <string_view>
#include <type_traits>

namespace terrain
{
// Strict ASCII decimal metadata, independent of the process locale and
// floating-point from_chars availability in the Android NDK. No leading
// plus, whitespace, hexadecimal, NaN or infinity. The caller may explicitly
// accept a leading plus before calling, if its file format permits it.
// Preserve the destination on failure. Reject nonzero underflow to zero.
template <typename T> bool ParseFiniteDecimal(std::string_view text, T & result)
{
  static_assert(std::is_floating_point_v<T>);
  if (text.empty()) return false;
  std::size_t pos = text.front() == '-' ? 1 : 0;
  bool any = false, nonzero = false;
  auto digits = [&] {
    while (pos < text.size() && text[pos] >= '0' && text[pos] <= '9')
    {
      any = true;
      nonzero = nonzero || text[pos] != '0';
      ++pos;
    }
  };
  digits();
  if (pos < text.size() && text[pos] == '.')
  {
    ++pos;
    digits();
  }
  if (!any) return false;
  if (pos < text.size() && (text[pos] == 'e' || text[pos] == 'E'))
  {
    ++pos;
    if (pos < text.size() && (text[pos] == '+' || text[pos] == '-')) ++pos;
    auto const first = pos;
    while (pos < text.size() && text[pos] >= '0' && text[pos] <= '9') ++pos;
    if (pos == first) return false;
  }
  if (pos != text.size()) return false;
  std::istringstream stream{std::string(text)};
  stream.imbue(std::locale::classic());
  T candidate{};
  stream >> std::noskipws >> candidate;
  if (stream.fail() || !stream.eof() || !std::isfinite(candidate) ||
      (candidate == T{} && nonzero))
    return false;
  result = candidate;
  return true;
}
}  // namespace terrain
