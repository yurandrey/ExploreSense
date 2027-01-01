// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_copernicus_record.hpp"

#include "terrain/terrain_surface.hpp"

#include <algorithm>
#include <cmath>
#include <stdexcept>
#include <string_view>
#include <utility>

namespace terrain
{
namespace
{
constexpr std::size_t kHeader = 76;
constexpr std::uint32_t kManifestMagic = 0x45534434, kRecordMagic = 0x45535434;

void Append(std::vector<std::uint8_t> & out, std::uint64_t value, int bytes)
{
  for (int i = bytes - 1; i >= 0; --i)
    out.push_back(static_cast<std::uint8_t>(value >> (i * 8)));
}

void AppendUtf(std::vector<std::uint8_t> & out, std::u16string_view value)
{
  std::vector<std::uint8_t> encoded;
  for (auto c : value)
  {
    auto const n = static_cast<std::uint32_t>(c);
    if (n > 0 && n < 128)
      encoded.push_back(static_cast<std::uint8_t>(n));
    else if (n < 2048)
    {
      encoded.push_back(static_cast<std::uint8_t>(0xc0 | (n >> 6)));
      encoded.push_back(static_cast<std::uint8_t>(0x80 | (n & 63)));
    }
    else
    {
      encoded.push_back(static_cast<std::uint8_t>(0xe0 | (n >> 12)));
      encoded.push_back(static_cast<std::uint8_t>(0x80 | ((n >> 6) & 63)));
      encoded.push_back(static_cast<std::uint8_t>(0x80 | (n & 63)));
    }
  }
  if (encoded.size() > 65535)
    throw std::invalid_argument("Oversized modified UTF field");
  Append(out, encoded.size(), 2);
  out.insert(out.end(), encoded.begin(), encoded.end());
}

class Cursor
{
public:
  explicit Cursor(std::span<std::uint8_t const> bytes) : m_bytes(bytes) {}
  std::span<std::uint8_t const> Take(std::size_t count)
  {
    if (count > m_bytes.size()) throw std::runtime_error("Truncated Copernicus metadata");
    auto const result = m_bytes.first(count);
    m_bytes = m_bytes.subspan(count);
    return result;
  }
  std::uint64_t Word(std::size_t count)
  {
    std::uint64_t result = 0;
    for (auto b : Take(count)) result = (result << 8) | b;
    return result;
  }
  std::u16string Utf()
  {
    auto bytes = Take(static_cast<std::size_t>(Word(2)));
    std::u16string result;
    std::size_t i = 0;
    auto next = [&]() -> std::uint32_t {
      if (i >= bytes.size() || (bytes[i] & 0xc0) != 0x80)
        throw std::runtime_error("Invalid modified UTF continuation");
      return bytes[i++] & 63u;
    };
    while (i < bytes.size())
    {
      std::uint32_t const a = bytes[i++];
      std::uint32_t c = a;
      if (a > 0 && a < 128) {}
      else if ((a & 0xe0) == 0xc0)
      {
        c = ((a & 31u) << 6) | next();
        if (c != 0 && c < 128) throw std::runtime_error("Noncanonical modified UTF");
      }
      else if ((a & 0xf0) == 0xe0)
      {
        auto const b = next(), d = next();
        c = ((a & 15u) << 12) | (b << 6) | d;
        if (c < 2048) throw std::runtime_error("Noncanonical modified UTF");
      }
      else throw std::runtime_error("Invalid modified UTF lead");
      result.push_back(static_cast<char16_t>(c));
    }
    return result;
  }
  bool Empty() const { return m_bytes.empty(); }
private:
  std::span<std::uint8_t const> m_bytes;
};

bool Nonblank(std::u16string_view value)
{
  return std::any_of(value.begin(), value.end(), [](char16_t c) { return c > 32; });
}

std::u16string_view ProductName(CopernicusProduct p)
{
  switch (p)
  {
  case CopernicusProduct::Glo30: return u"GLO30";
  case CopernicusProduct::Glo90: return u"GLO90";
  }
  throw std::invalid_argument("Unknown Copernicus product");
}

std::u16string_view LayoutName(CopernicusLayout l)
{
  switch (l)
  {
  case CopernicusLayout::ClosedDged: return u"CLOSED_DGED";
  case CopernicusLayout::CroppedCog: return u"CROPPED_COG";
  }
  throw std::invalid_argument("Unknown Copernicus layout");
}

std::vector<std::uint8_t> Envelope(CopernicusManifest const & manifest, TileKey key,
                                  Sha256Digest const & index)
{
  std::vector<std::uint8_t> bytes;
  Append(bytes, kRecordMagic, 4);
  Append(bytes, static_cast<std::uint32_t>(key.South()), 4);
  Append(bytes, static_cast<std::uint32_t>(key.West()), 4);
  auto const & binding = manifest.Binding();
  bytes.insert(bytes.end(), binding.begin(), binding.end());
  bytes.insert(bytes.end(), index.begin(), index.end());
  return bytes;
}
}  // namespace

TileKey::TileKey(int south, int west) : m_south(south), m_west(west)
{
  if (south < -90 || south > 89 || west < -180 || west > 179)
    throw std::invalid_argument("Invalid Copernicus tile key");
}

std::string TileKey::RecordName() const
{
  std::string name = "N00E000.estb";
  int const s = std::abs(m_south), w = std::abs(m_west);
  name[0] = m_south < 0 ? 'S' : 'N';
  name[1] = static_cast<char>('0' + s / 10);
  name[2] = static_cast<char>('0' + s % 10);
  name[3] = m_west < 0 ? 'W' : 'E';
  name[4] = static_cast<char>('0' + w / 100);
  name[5] = static_cast<char>('0' + (w / 10) % 10);
  name[6] = static_cast<char>('0' + w % 10);
  return name;
}

std::size_t CopernicusRows(CopernicusProduct product)
{
  switch (product)
  {
  case CopernicusProduct::Glo30: return 3601;
  case CopernicusProduct::Glo90: return 1201;
  }
  throw std::invalid_argument("Unknown Copernicus product");
}

std::size_t CopernicusColumns(CopernicusProduct product, TileKey key)
{
  auto const n = CopernicusRows(product) - 1;
  double const lat = std::abs(key.South() + 0.5);
  return 1 + (lat < 50 ? n : lat < 60 ? n * 2 / 3 : lat < 70 ? n / 2 :
              lat < 80 ? n / 3 : lat < 85 ? n / 5 : n / 10);
}

CopernicusManifest::CopernicusManifest(CopernicusProduct product, CopernicusLayout layout,
    std::u16string release, std::u16string attribution, std::uint64_t budget,
    std::vector<std::uint8_t> bytes, Sha256Digest binding)
  : m_product(product), m_layout(layout), m_release(std::move(release)),
    m_attribution(std::move(attribution)), m_budget(budget), m_bytes(std::move(bytes)), m_binding(binding)
{}

CopernicusManifest CopernicusManifest::Create(CopernicusProduct product, CopernicusLayout layout,
    std::u16string release, std::u16string attribution, std::uint64_t budget)
{
  if (release.size() > 128 || attribution.size() > 512 || !Nonblank(release) || !Nonblank(attribution) ||
      budget > kMaxBudget || budget < kHeader + HeightBlockFile::MaximumBytes(
          CopernicusRows(product), CopernicusColumns(product, TileKey(89, 0))))
    throw std::invalid_argument("Invalid Copernicus manifest description");
  std::vector<std::uint8_t> bytes;
  Append(bytes, kManifestMagic, 4);
  AppendUtf(bytes, LayoutName(layout));
  AppendUtf(bytes, ProductName(product));
  AppendUtf(bytes, release);
  AppendUtf(bytes, u"EGM2008");
  AppendUtf(bytes, attribution);
  Append(bytes, budget, 8);
  auto const digest = Sha256(bytes);
  bytes.insert(bytes.end(), digest.begin(), digest.end());
  if (bytes.size() > kMaxBytes) throw std::invalid_argument("Oversized manifest");
  return {product, layout, std::move(release), std::move(attribution), budget, std::move(bytes), digest};
}

CopernicusManifest CopernicusManifest::Parse(std::span<std::uint8_t const> bytes)
{
  if (bytes.size() <= 32 || bytes.size() > kMaxBytes)
    throw std::runtime_error("Invalid manifest size");
  auto const payload = bytes.first(bytes.size() - 32);
  auto const hash = Sha256(payload);
  if (!std::equal(hash.begin(), hash.end(), bytes.last(32).begin()))
    throw std::runtime_error("Manifest checksum mismatch");
  Cursor in(payload);
  if (in.Word(4) != kManifestMagic) throw std::runtime_error("Unsupported manifest format");
  auto const layout = in.Utf(), product = in.Utf();
  if (layout != u"CLOSED_DGED" && layout != u"CROPPED_COG")
    throw std::runtime_error("Unsupported Copernicus layout");
  if (product != u"GLO30" && product != u"GLO90")
    throw std::runtime_error("Unsupported Copernicus product");
  auto release = in.Utf();
  if (in.Utf() != u"EGM2008") throw std::runtime_error("Wrong Copernicus datum");
  auto attribution = in.Utf();
  auto const budget = in.Word(8);
  if (!in.Empty()) throw std::runtime_error("Trailing manifest bytes");
  auto result = Create(product == u"GLO30" ? CopernicusProduct::Glo30 : CopernicusProduct::Glo90,
      layout == u"CLOSED_DGED" ? CopernicusLayout::ClosedDged : CopernicusLayout::CroppedCog,
      std::move(release), std::move(attribution), budget);
  if (!std::equal(result.Bytes().begin(), result.Bytes().end(), bytes.begin(), bytes.end()))
    throw std::runtime_error("Noncanonical manifest");
  return result;
}

CopernicusManifest CopernicusManifest::Read(IHeightBlockReader const & reader, std::stop_token stop)
{
  CheckCancelled(stop);
  auto const size = reader.Size();
  if (size <= 32 || size > kMaxBytes) throw std::runtime_error("Invalid manifest size");
  std::vector<std::uint8_t> bytes(static_cast<std::size_t>(size));
  reader.Read(0, bytes);
  CheckCancelled(stop);
  if (reader.Size() != size) throw std::runtime_error("Manifest size changed");
  return Parse(bytes);
}

std::uint64_t CopernicusManifest::MaximumRecordBytes(TileKey key) const
{
  return kHeader + HeightBlockFile::MaximumBytes(CopernicusRows(m_product), CopernicusColumns(m_product, key));
}

bool SameCopernicusModel(CopernicusManifest const & a,CopernicusManifest const & b)
{
  return a.Product()==b.Product() && a.Layout()==b.Layout() &&
      a.Release()==b.Release() && a.Attribution()==b.Attribution();
}

void RebindCopernicusRecordHeader(std::span<std::uint8_t> header,
    CopernicusManifest const & source,CopernicusManifest const & destination,TileKey key)
{
  if(header.size()<kHeader || !SameCopernicusModel(source,destination))
    throw std::invalid_argument("Incompatible DEM envelope rebinding");
  Cursor in(header.first(kHeader));
  if(in.Word(4)!=kRecordMagic || in.Word(4)!=static_cast<std::uint32_t>(key.South()) ||
     in.Word(4)!=static_cast<std::uint32_t>(key.West()))
    throw std::runtime_error("DEM envelope identity mismatch");
  auto const binding=in.Take(32);
  if(!std::equal(binding.begin(),binding.end(),source.Binding().begin()))
    throw std::runtime_error("Wrong source DEM envelope binding");
  std::copy(destination.Binding().begin(),destination.Binding().end(),header.begin()+12);
}

std::shared_ptr<HeightBlockFile const> OpenCopernicusRecord(
    std::shared_ptr<IHeightBlockReader const> reader, CopernicusManifest const & manifest,
    TileKey key, std::stop_token stop)
{
  CheckCancelled(stop);
  if (!reader) throw std::invalid_argument("Missing Copernicus record reader");
  auto const size = reader->Size();
  if (size <= kHeader || size > manifest.MaximumRecordBytes(key) || size > manifest.Budget())
    throw std::runtime_error("Invalid Copernicus record length");
  std::array<std::uint8_t, kHeader> bytes{};
  reader->Read(0, bytes);
  CheckCancelled(stop);
  Cursor in(bytes);
  if (in.Word(4) != kRecordMagic || in.Word(4) != static_cast<std::uint32_t>(key.South()) ||
      in.Word(4) != static_cast<std::uint32_t>(key.West()))
    throw std::runtime_error("Copernicus record identity mismatch");
  auto const binding = in.Take(32);
  if (!std::equal(binding.begin(), binding.end(), manifest.Binding().begin()))
    throw std::runtime_error("Wrong Copernicus dataset");
  auto const index = in.Take(32);
  auto file = std::make_shared<HeightBlockFile>(reader, kHeader, stop,
      manifest.Layout() == CopernicusLayout::CroppedCog ? BlockBoundary::CroppedSouthEast : BlockBoundary::Closed);
  if (reader->Size() != size || file->Rows() != CopernicusRows(manifest.Product()) ||
      file->Columns() != CopernicusColumns(manifest.Product(), key) ||
      !std::equal(index.begin(), index.end(), file->IndexHash().begin()))
    throw std::runtime_error("Copernicus payload binding mismatch");
  CheckCancelled(stop);
  return file;
}

void WriteCopernicusRecord(IHeightBlockStage & stage, CopernicusManifest const & manifest,
    TileKey key, IRegularNodeGrid const & grid, std::stop_token stop)
{
  CheckCancelled(stop);
  auto const rows = CopernicusRows(manifest.Product()), columns = CopernicusColumns(manifest.Product(), key);
  if (stage.Size() != 0 || grid.GetDatum() != Datum::Egm2008 || grid.Rows() != rows || grid.Columns() != columns)
    throw std::invalid_argument("Invalid Copernicus stage or grid");
  for (std::size_t r = 0; r < rows; ++r)
  {
    CheckCancelled(stop);
    double const expected = key.South() + 1 - static_cast<double>(r) / static_cast<double>(rows - 1);
    if (!(std::abs(grid.LatitudeAt(r) - expected) <= 1e-10))
      throw std::invalid_argument("Wrong Copernicus latitude registration");
  }
  for (std::size_t c = 0; c < columns; ++c)
  {
    CheckCancelled(stop);
    double const expected = key.West() + static_cast<double>(c) / static_cast<double>(columns - 1);
    if (!(std::abs(grid.LongitudeAt(c) - expected) <= 1e-10))
      throw std::invalid_argument("Wrong Copernicus longitude registration");
  }
  if (manifest.Layout() == CopernicusLayout::CroppedCog)
  {
    for (std::size_t r = 0; r < rows; ++r)
    {
      CheckCancelled(stop);
      if (!std::isnan(grid.HeightAt(r, columns - 1)))
        throw std::invalid_argument("Invalid cropped east boundary");
    }
    for (std::size_t c = 0; c < columns; ++c)
    {
      CheckCancelled(stop);
      if (!std::isnan(grid.HeightAt(rows - 1, c)))
        throw std::invalid_argument("Invalid cropped south boundary");
    }
  }
  std::array<std::uint8_t, kHeader> placeholder{};
  stage.Write(0, placeholder);
  auto const hash = WriteHeightBlockFile(stage, grid, kHeader, stop);
  if (stage.Size() > manifest.Budget()) throw std::runtime_error("Copernicus record exceeds budget");
  CheckCancelled(stop);
  auto const envelope = Envelope(manifest, key, hash);
  stage.Write(0, envelope);
  stage.Flush();
  CheckCancelled(stop);
}
}  // namespace terrain
