// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_copernicus_import.hpp"
#include "terrain/terrain_surface.hpp"

#include <algorithm>
#include <array>
#include <bit>
#include <charconv>
#include <cmath>
#include <limits>
#include <map>
#include <stdexcept>
#include <string>
#include <utility>
#include <zlib.h>

namespace terrain
{
namespace
{
using Bytes = std::vector<std::uint8_t>;
using Range = std::pair<std::uint64_t, std::uint64_t>;
[[noreturn]] void Bad(char const * message) { throw std::runtime_error(message); }

struct Tag
{
  std::uint32_t type, count;
  std::array<std::uint8_t, 4> field;
};

class Tiff
{
public:
  Tiff(IHeightBlockReader const & reader, bool cropped, std::stop_token stop)
    : m_reader(reader), m_size(reader.Size()), m_stop(stop)
  {
    if (m_size < 8 || m_size > CopernicusImportGrid::kMaxFileBytes) Bad("Invalid TIFF size");
    auto const h = Read(0, 8);
    if (h[0] == 'I' && h[1] == 'I') m_little = true;
    else if (h[0] != 'M' || h[1] != 'M') Bad("Invalid TIFF byte order");
    if (Word(std::span(h).subspan(2, 2)) != 42) Bad("Only classic TIFF supported");
    auto const ifd = Word(std::span(h).subspan(4, 4));
    if (ifd < 8) Bad("Invalid TIFF IFD offset");
    auto const n = Word(Read(ifd, 2));
    if (n < 1 || n > 512) Bad("Invalid TIFF IFD count");
    auto const dir = Read(ifd + 2, static_cast<std::size_t>(12 * n + 4));
    m_metadata.emplace_back(0, 8);
    m_metadata.emplace_back(ifd, ifd + 2 + dir.size());
    for (std::size_t i = 0; i < n; ++i)
    {
      auto const b = std::span(dir).subspan(i * 12, 12);
      Tag t{static_cast<std::uint32_t>(Word(b.subspan(2, 2))),
            static_cast<std::uint32_t>(Word(b.subspan(4, 4))), {}};
      std::copy_n(b.begin() + 8, 4, t.field.begin());
      if (!m_tags.emplace(static_cast<unsigned>(Word(b.first(2))), t).second)
        Bad("Duplicate TIFF tag");
    }
    auto const next = Word(std::span(dir).last(4));
    if (next != 0 && (!cropped || next < 8 || next > m_size - 2 || next == ifd))
      Bad("Unsupported TIFF directory chain");
  }

  std::uint64_t Word(std::span<std::uint8_t const> bytes) const
  {
    std::uint64_t n = 0;
    for (std::size_t i = 0; i < bytes.size(); ++i)
      n = (n << 8) | bytes[m_little ? bytes.size() - 1 - i : i];
    return n;
  }

  void ReadInto(std::uint64_t offset, std::span<std::uint8_t> bytes) const
  {
    CheckCancelled(m_stop);
    if (offset > m_size || bytes.size() > m_size - offset || m_reader.Size() != m_size)
      Bad("TIFF range outside immutable resource");
    m_reader.Read(offset, bytes);
    CheckCancelled(m_stop);
    if (m_reader.Size() != m_size) Bad("TIFF source changed");
  }

  Bytes Read(std::uint64_t offset, std::size_t size) const
  {
    if (offset > m_size || size > m_size - offset) Bad("TIFF range outside resource");
    Bytes out(size);
    ReadInto(offset, out);
    return out;
  }

  bool Has(unsigned id) const { return m_tags.contains(id); }
  Tag const & Required(unsigned id) const
  {
    auto const i = m_tags.find(id);
    if (i == m_tags.end()) Bad("Missing TIFF tag");
    return i->second;
  }

  Bytes Data(Tag const & tag, std::size_t unit, std::size_t limit)
  {
    if (tag.count < 1 || tag.count > limit) Bad("Invalid TIFF tag count");
    auto const size = tag.count * unit;
    if (size <= 4) return {tag.field.begin(), tag.field.begin() + static_cast<std::ptrdiff_t>(size)};
    auto const offset = Word(tag.field);
    auto out = Read(offset, size);
    m_metadata.emplace_back(offset, offset + size);
    return out;
  }

  std::vector<std::uint64_t> Integers(unsigned id, std::size_t limit)
  {
    auto const & t = Required(id);
    if (t.type != 3 && t.type != 4) Bad("Invalid TIFF integer type");
    std::size_t const unit = t.type == 3 ? 2 : 4;
    auto const bytes = Data(t, unit, limit);
    std::vector<std::uint64_t> out;
    out.reserve(t.count);
    for (std::size_t i = 0; i < t.count; ++i)
      out.push_back(Word(std::span(bytes).subspan(i * unit, unit)));
    return out;
  }

  std::uint64_t Scalar(unsigned id, std::uint64_t fallback)
  { return Has(id) ? Integers(id, 1).front() : fallback; }

  void Expect(unsigned id, std::uint64_t value, std::uint64_t fallback = 0)
  { if (Scalar(id, fallback) != value) Bad("Unsupported TIFF scalar"); }

  std::vector<double> Doubles(unsigned id, std::size_t count)
  {
    auto const & t = Required(id);
    if (t.type != 12 || t.count != count) Bad("Invalid TIFF double tag");
    auto const bytes = Data(t, 8, count);
    std::vector<double> out;
    for (std::size_t i = 0; i < count; ++i)
      out.push_back(std::bit_cast<double>(Word(std::span(bytes).subspan(i * 8, 8))));
    return out;
  }

  void ValidateRanges(std::vector<std::uint64_t> const & offsets,
                      std::vector<std::uint64_t> const & sizes) const
  {
    std::vector<Range> ranges;
    ranges.reserve(offsets.size() + m_metadata.size());
    ranges.insert(ranges.end(), m_metadata.begin(), m_metadata.end());
    for (std::size_t i = 0; i < offsets.size(); ++i)
    {
      CheckCancelled(m_stop);
      auto const p = offsets[i], n = sizes[i];
      if (p < 8 || n == 0 || p > m_size || n > m_size - p) Bad("Invalid TIFF block range");
      ranges.emplace_back(p, p + n);
    }
    std::sort(ranges.begin(), ranges.end());
    for (std::size_t i = 1; i < ranges.size(); ++i)
      if (ranges[i].first < ranges[i - 1].second) Bad("Overlapping TIFF ranges");
  }

private:
  IHeightBlockReader const & m_reader;
  std::uint64_t m_size;
  std::stop_token m_stop;
  bool m_little = false;
  std::map<unsigned, Tag> m_tags;
  std::vector<Range> m_metadata;
};

void ValidateGeo(Tiff & t, TileKey key, std::size_t rows, std::size_t cols, bool cropped)
{
  auto close = [](double a, double b) { return std::abs(a - b) <= 1e-10; };
  if (t.Has(34264)) Bad("Rotated TIFF unsupported");
  auto const scale = t.Doubles(33550, 3), tie = t.Doubles(33922, 6);
  if (!close(scale[0], 1.0 / static_cast<double>(cols - 1)) ||
      !close(scale[1], 1.0 / static_cast<double>(rows - 1)) ||
      !close(tie[0], 0) || !close(tie[1], 0) || !close(tie[2], 0) || !close(tie[5], 0))
    Bad("TIFF grid scale mismatch");
  auto const keys = t.Integers(34735, 1024);
  if (keys.size() < 4 || keys[0] != 1 || keys[1] != 1 || keys[2] > 1 ||
      keys.size() != 4 + 4 * keys[3]) Bad("Invalid GeoKey directory");
  std::map<std::uint64_t, std::uint64_t> values;
  for (std::size_t i = 4; i < keys.size(); i += 4)
  {
    auto const id = keys[i];
    if (id == 1024 || id == 1025 || id == 2048 || id == 2050 || id == 2054 || id == 4096 || id == 4099)
      if (keys[i + 1] != 0 || keys[i + 2] != 1 || !values.emplace(id, keys[i + 3]).second)
        Bad("Invalid coordinate GeoKey");
  }
  bool const area = cropped && values[1025] == 1;
  if ((!area && values[1025] != 2) ||
      !close(tie[3], key.West() - (area ? scale[0] / 2 : 0)) ||
      !close(tie[4], key.South() + 1 + (area ? scale[1] / 2 : 0)))
    Bad("TIFF grid registration mismatch");
  if (values[1024] != 2 || values[2048] != 4326) Bad("Unsupported geographic CRS");
  for (auto const & [id, expected] : std::array<std::pair<std::uint64_t, std::uint64_t>,4>{
      {{2050,6326},{2054,9102},{4096,3855},{4099,9001}}})
    if (values.contains(id) && values.at(id) != expected) Bad("Unsupported TIFF CRS");
  if (t.Has(42113))
  {
    auto const & tag = t.Required(42113);
    if (tag.type != 2) Bad("Invalid TIFF no-data type");
    auto const bytes = t.Data(tag, 1, 64);
    std::string value;
    for (auto c : bytes)
    {
      if (c == 0) continue;
      if (c > 127) Bad("Non-ASCII TIFF no-data");
      value.push_back(static_cast<char>(c));
    }
    auto const first = value.find_first_not_of(" \t\r\n");
    if (first == std::string::npos) Bad("Empty TIFF no-data");
    value = value.substr(first, value.find_last_not_of(" \t\r\n") - first + 1);
    for (auto & c : value) if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    if (value != "nan")
    {
      float number = 0;
      auto const parsed = std::from_chars(value.data(), value.data() + value.size(), number);
      if (parsed.ec != std::errc{} || parsed.ptr != value.data() + value.size() || number != -32767.0f)
        Bad("Unsupported TIFF no-data value");
    }
  }
}

// Bounded streaming inflater. Exact compressed and expanded byte counts
// are mandatory. The only decompression buffers are one row and 32 KiB.
class Block
{
public:
  Block(Tiff const & tiff, std::uint64_t offset, std::uint64_t size, bool compressed)
    : m_tiff(tiff), m_offset(offset), m_remaining(size), m_compressed(compressed)
  {
    if (compressed && inflateInit(&m_zip) != Z_OK) Bad("Cannot initialize TIFF inflater");
  }
  ~Block() { if (m_compressed) inflateEnd(&m_zip); }
  Block(Block const &) = delete;
  Block & operator=(Block const &) = delete;

  void Row(std::span<std::uint8_t> row)
  {
    if (!m_compressed) { Raw(row); return; }
    std::size_t pos = 0;
    while (pos < row.size())
    {
      auto const count = Inflate(row.subspan(pos));
      if (count == 0) Bad("Short expanded TIFF block");
      pos += count;
    }
  }
  void Finish()
  {
    if (m_compressed)
    {
      std::array<std::uint8_t,1> extra{};
      if (!m_finished && Inflate(extra) != 0) Bad("Excess expanded TIFF data");
      if (!m_finished || m_zip.avail_in != 0) Bad("Trailing TIFF DEFLATE data");
    }
    if (m_remaining != 0) Bad("Trailing TIFF block bytes");
  }
private:
  void Raw(std::span<std::uint8_t> bytes)
  {
    if (bytes.size() > m_remaining) Bad("Short TIFF block");
    m_tiff.ReadInto(m_offset, bytes);
    m_offset += bytes.size();
    m_remaining -= bytes.size();
  }
  std::size_t Inflate(std::span<std::uint8_t> out)
  {
    if (m_finished) return 0;
    m_zip.next_out = out.data();
    m_zip.avail_out = static_cast<uInt>(out.size());
    while (true)
    {
      if (m_zip.avail_in == 0 && m_remaining != 0)
      {
        auto const n = static_cast<std::size_t>(std::min<std::uint64_t>(m_input.size(), m_remaining));
        Raw(std::span(m_input).first(n));
        m_zip.next_in = m_input.data();
        m_zip.avail_in = static_cast<uInt>(n);
      }
      auto const before = m_zip.avail_in;
      int const status = inflate(&m_zip, Z_NO_FLUSH);
      auto const produced = out.size() - m_zip.avail_out;
      if (status == Z_STREAM_END) { m_finished = true; return produced; }
      if (status != Z_OK || (before == m_zip.avail_in && produced == 0))
        Bad("Invalid, truncated or stalled TIFF DEFLATE stream");
      if (produced != 0) return produced;
    }
  }
  Tiff const & m_tiff;
  std::uint64_t m_offset, m_remaining;
  bool m_compressed, m_finished = false;
  z_stream m_zip{};
  std::array<std::uint8_t,32768> m_input{};
};
}  // namespace

void UndoFloatPredictor(std::span<std::uint8_t> row)
{
  for (std::size_t i = 1; i < row.size(); ++i)
    row[i] = static_cast<std::uint8_t>(static_cast<unsigned>(row[i]) + row[i - 1]);
}

CopernicusImportGrid::CopernicusImportGrid(TileKey key, std::size_t rows, std::size_t columns,
    std::vector<float> values)
  : m_key(key), m_rows(rows), m_columns(columns), m_values(std::move(values))
{}

double CopernicusImportGrid::LatitudeAt(std::size_t row) const
{
  if (row >= m_rows) throw std::out_of_range("TIFF row");
  return m_key.South() + 1 - static_cast<double>(row) / static_cast<double>(m_rows - 1);
}

double CopernicusImportGrid::LongitudeAt(std::size_t col) const
{
  if (col >= m_columns) throw std::out_of_range("TIFF column");
  return m_key.West() + static_cast<double>(col) / static_cast<double>(m_columns - 1);
}

double CopernicusImportGrid::HeightAt(std::size_t row, std::size_t col) const
{
  if (row >= m_rows || col >= m_columns) throw std::out_of_range("TIFF sample");
  return m_values.at(row * m_columns + col);
}

CopernicusImportGrid CopernicusImportGrid::Read(IHeightBlockReader const & reader, TileKey key,
    CopernicusProduct product, CopernicusLayout layout, std::stop_token stop)
{
  CheckCancelled(stop);
  if (layout != CopernicusLayout::CroppedCog && layout != CopernicusLayout::ClosedDged)
    throw std::invalid_argument("Unsupported Copernicus layout");
  bool const cropped = layout == CopernicusLayout::CroppedCog;
  auto const rows = CopernicusRows(product), cols = CopernicusColumns(product, key);
  auto const imageRows = rows - (cropped ? 1u : 0u), imageCols = cols - (cropped ? 1u : 0u);
  Tiff t(reader, cropped, stop);
  t.Expect(254,0); t.Expect(256,imageCols); t.Expect(257,imageRows);
  t.Expect(258,32); t.Expect(262,1); t.Expect(274,1,1);
  t.Expect(277,1,1); t.Expect(284,1,1); t.Expect(339,3); t.Expect(266,1,1);
  auto const compression = t.Scalar(259,1), predictor = t.Scalar(317,1);
  if ((compression != 1 && compression != 8 && compression != 32946) ||
      (predictor != 1 && predictor != 3) || (compression == 1 && predictor != 1))
    Bad("Unsupported TIFF compression or predictor");
  if (t.Has(330) && !cropped) Bad("TIFF subimages unsupported");
  ValidateGeo(t,key,rows,cols,cropped);

  bool const tiled = t.Has(322) || t.Has(323) || t.Has(324) || t.Has(325);
  std::size_t width, height, across, down;
  std::vector<std::uint64_t> offsets, sizes;
  if (tiled)
  {
    if (t.Has(273) || t.Has(278) || t.Has(279)) Bad("Mixed TIFF storage");
    auto const w = t.Scalar(322,0), h = t.Scalar(323,0);
    if (w < 16 || w > 2048 || h < 16 || h > 2048 || w % 16 || h % 16)
      Bad("Unsupported TIFF block dimensions");
    width = static_cast<std::size_t>(w); height = static_cast<std::size_t>(h);
    across = (imageCols + width - 1) / width;
    down = (imageRows + height - 1) / height;
    offsets = t.Integers(324,65536); sizes = t.Integers(325,65536);
  }
  else
  {
    auto const h = t.Scalar(278,imageRows);
    if (h == 0) Bad("Invalid TIFF strip height");
    width = imageCols;
    height = static_cast<std::size_t>(std::min<std::uint64_t>(h,imageRows));
    across = 1; down = (imageRows + height - 1) / height;
    offsets = t.Integers(273,imageRows); sizes = t.Integers(279,imageRows);
  }
  if (offsets.size() != across * down || sizes.size() != offsets.size())
    Bad("Invalid TIFF block inventory");
  t.ValidateRanges(offsets,sizes);
  std::vector<float> values(rows * cols, std::numeric_limits<float>::quiet_NaN());
  Bytes row(4 * width);
  for (std::size_t by = 0; by < down; ++by)
    for (std::size_t bx = 0; bx < across; ++bx)
    {
      auto const i = by * across + bx;
      auto const count = tiled ? height : std::min(height,imageRows - by * height);
      if (compression == 1 && sizes[i] != 4 * width * count) Bad("Wrong raw TIFF block length");
      Block block(t,offsets[i],sizes[i],compression != 1);
      for (std::size_t y = 0; y < count; ++y)
      {
        CheckCancelled(stop);
        block.Row(row);
        if (predictor == 3) UndoFloatPredictor(row);
        auto const destRow = by * height + y;
        if (destRow >= imageRows) continue;
        auto const used = std::min(width,imageCols - bx * width);
        for (std::size_t c = 0; c < used; ++c)
        {
          std::uint32_t bits = 0;
          if (predictor == 3)
            for (std::size_t p = 0; p < 4; ++p) bits = (bits << 8) | row[p * width + c];
          else bits = static_cast<std::uint32_t>(t.Word(std::span(row).subspan(c * 4,4)));
          float z = std::bit_cast<float>(bits);
          if (z == -32767.0f || std::isnan(z)) z = std::numeric_limits<float>::quiet_NaN();
          else if (!std::isfinite(z) || std::abs(z) > 100000.0f) Bad("Invalid TIFF elevation");
          values[destRow * cols + bx * width + c] = z;
        }
      }
      block.Finish();
    }
  CheckCancelled(stop);
  return {key,rows,cols,std::move(values)};
}
}  // namespace terrain
