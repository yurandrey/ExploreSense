// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_geometry.hpp"
#include "terrain/terrain_decimal.hpp"
#include "exploresense_tiff_fixture.hpp"
#include "terrain/terrain_grid.hpp"
#include "terrain/terrain_derivatives.hpp"
#include "terrain/terrain_profile.hpp"
#include "terrain/terrain_visibility.hpp"
#include "terrain/terrain_raster.hpp"
#include "terrain/terrain_map_tiles.hpp"
#include "terrain/terrain_contours.hpp"
#include "terrain/terrain_contour_lines.hpp"
#include "terrain/terrain_map_contours.hpp"
#include "terrain/terrain_height_codec.hpp"
#include "terrain/terrain_height_block.hpp"
#include "terrain/terrain_block_file.hpp"
#include "terrain/terrain_block_cache.hpp"
#include "terrain/terrain_io_adapters.hpp"
#include "terrain/terrain_copernicus_record.hpp"
#include "terrain/terrain_copernicus_catalog.hpp"
#include "terrain/terrain_copernicus_surface.hpp"
#include "terrain/terrain_coverage.hpp"
#include "terrain/terrain_copernicus_import.hpp"
#include "terrain/terrain_geoid.hpp"
#include "terrain/terrain_astronomy.hpp"
#include <bit>
#include <zlib.h>

#include <cmath>
#include <cstdlib>
#include <algorithm>
#include <functional>
#include <iostream>
#include <limits>
#include <numbers>
#include <optional>
#include <set>
#include <stdexcept>
#include <vector>
#include <string_view>
#include <string>
#include <stop_token>
#include <utility>

namespace
{
int g_checks = 0;

void Check(bool condition, std::string_view message)
{
  if (!condition)
  {
    std::cerr << "FAIL: " << message << '\n';
    std::exit(1);
  }
  ++g_checks;
}

void Near(double actual, double expected, double tolerance, std::string_view message)
{
  Check(std::isfinite(actual) && std::abs(actual - expected) <= tolerance, message);
}

template <typename F> void Throws(F && fn, std::string_view message)
{
  bool thrown = false;
  try { fn(); }
  catch (std::invalid_argument const &) { thrown = true; }
  Check(thrown, message);
}

template <typename F> void ThrowsOutOfRange(F && fn, std::string_view message)
{
  bool thrown = false;
  try { fn(); }
  catch (std::out_of_range const &) { thrown = true; }
  Check(thrown, message);
}

template <typename F> void ThrowsRuntimeError(F && fn, std::string_view message)
{
  bool thrown = false;
  try { fn(); }
  catch (std::runtime_error const &) { thrown = true; }
  Check(thrown, message);
}

class LambdaSurface final : public terrain::IElevationSurface
{
public:
  using Lookup = std::function<terrain::Reading(terrain::Point const &)>;

  LambdaSurface(terrain::SurfaceInfo info, Lookup lookup)
    : m_info(std::move(info)), m_lookup(std::move(lookup))
  {}

  terrain::SurfaceInfo GetInfo() const override
  {
    if (m_changedInfo && m_reads > 0)
      return *m_changedInfo;
    return m_info;
  }

  terrain::Reading GetElevation(terrain::Point const & point) const override
  {
    ++m_reads;
    return m_lookup(point);
  }

  void ChangeInfoAfterRead(terrain::SurfaceInfo info) { m_changedInfo = std::move(info); }
  std::size_t Reads() const { return m_reads; }

private:
  terrain::SurfaceInfo m_info;
  Lookup m_lookup;
  mutable std::size_t m_reads = 0;
  std::optional<terrain::SurfaceInfo> m_changedInfo;
};

terrain::Reading HeightReading(double value)
{
  return {terrain::ReadingStatus::Available, value};
}

std::vector<std::uint8_t> HexBytes(std::string_view hex)
{
  std::vector<std::uint8_t> bytes;
  auto digit = [](char c) -> unsigned {
    if (c >= '0' && c <= '9') return static_cast<unsigned>(c - '0');
    if (c >= 'a' && c <= 'f') return static_cast<unsigned>(c - 'a') + 10u;
    throw std::invalid_argument("Invalid fixture hex");
  };
  if (hex.size() % 2 != 0) throw std::invalid_argument("Invalid fixture length");
  for (std::size_t i = 0; i < hex.size(); i += 2)
    bytes.push_back(static_cast<std::uint8_t>((digit(hex[i]) << 4) | digit(hex[i+1])));
  return bytes;
}

bool DigestMatches(std::span<std::uint8_t const> bytes, std::string_view expected)
{
  auto const digest = terrain::Sha256(bytes);
  auto const golden = HexBytes(expected);
  return std::equal(digest.begin(), digest.end(), golden.begin(), golden.end());
}

class MemoryHeightReader final : public terrain::IHeightBlockReader
{
public:
  explicit MemoryHeightReader(std::vector<std::uint8_t> bytes) : m_bytes(std::move(bytes)) {}
  std::uint64_t Size() const override { return m_bytes.size(); }
  void Read(std::uint64_t offset, std::span<std::uint8_t> destination) const override
  {
    if (offset > m_bytes.size() || destination.size() > m_bytes.size() - offset)
      throw std::runtime_error("Memory fixture short read");
    ++m_reads;
    std::copy_n(m_bytes.data() + static_cast<std::size_t>(offset), destination.size(), destination.data());
  }
  std::size_t Reads() const { return m_reads; }
  // Simulate file damage after opening, only for the test.
  void Flip(std::size_t offset) { m_bytes.at(offset) ^= 1; }
  void Truncate() { m_bytes.pop_back(); }
private:
  std::vector<std::uint8_t> m_bytes;
  mutable std::size_t m_reads = 0;
};

// These fixtures deliberately have the inherited Reader/FileWriter method
// signatures, so the adapters are instantiated in the isolated native suite.
class MemoryDirectory final : public terrain::ICopernicusDirectory
{
public:
  std::vector<terrain::CatalogEntry> List(std::size_t limit) const override
  {
    if(entries.size()>limit) throw std::runtime_error("fixture inventory overflow");
    return entries;
  }
  std::shared_ptr<terrain::IHeightBlockReader const> Open(std::string const & name) const override
  {
    ++opens;
    auto const it=files.find(name);
    return it==files.end()?nullptr:it->second;
  }
  void Add(std::string name,std::vector<std::uint8_t> bytes)
  {
    entries.push_back({name,bytes.size(),true});
    files.emplace(std::move(name),std::make_shared<MemoryHeightReader>(std::move(bytes)));
  }
  std::vector<terrain::CatalogEntry> entries;
  std::map<std::string,std::shared_ptr<MemoryHeightReader>> files;
  mutable std::size_t opens=0;
};

class NativeMemoryReader
{
public:
  explicit NativeMemoryReader(std::vector<std::uint8_t> bytes) : m_bytes(std::move(bytes)) {}
  std::uint64_t Size() const { return m_bytes.size(); }
  void Read(std::uint64_t offset, void * data, std::size_t count) const
  {
    auto const pos = static_cast<std::size_t>(offset);
    if (offset > Size() || count > m_bytes.size() - pos)
      throw std::runtime_error("Memory native reader bounds");
    std::copy_n(m_bytes.data() + pos, count, static_cast<std::uint8_t *>(data));
  }
private:
  std::vector<std::uint8_t> m_bytes;
};

class NativeMemoryWriter
{
public:
  explicit NativeMemoryWriter(std::vector<std::uint8_t> prefix = {}) : bytes(std::move(prefix)) {}
  std::uint64_t Size() const { return bytes.size(); }
  void Seek(std::uint64_t offset) { position = static_cast<std::size_t>(offset); }
  void Write(void const * p, std::size_t count)
  {
    if (writes++ == failAt) throw std::runtime_error("Injected write failure");
    largestWrite = std::max(largestWrite, count);
    bytes.resize(std::max(bytes.size(), position + count));
    std::copy_n(static_cast<std::uint8_t const *>(p), count, bytes.data() + position);
    position += count;
  }
  void Flush()
  {
    if (failFlush) throw std::runtime_error("Injected flush failure");
    flushed = true;
  }
  std::vector<std::uint8_t> bytes;
  std::size_t position = 0, writes = 0, largestWrite = 0;
  std::size_t failAt = std::numeric_limits<std::size_t>::max();
  bool failFlush = false, flushed = false;
};

class CodeGrid final : public terrain::IRegularNodeGrid
{
public:
  using Sample = std::function<double(std::size_t, std::size_t)>;
  CodeGrid(std::size_t rows, std::size_t columns, terrain::Datum datum, Sample sample)
    : m_rows(rows), m_columns(columns), m_datum(datum), m_sample(std::move(sample)) {}
  terrain::Datum GetDatum() const override { return m_datum; }
  std::size_t Rows() const override { return m_rows; }
  std::size_t Columns() const override { return m_columns; }
  double LatitudeAt(std::size_t row) const override { return 1.0 - static_cast<double>(row) / 3600.0; }
  double LongitudeAt(std::size_t col) const override { return static_cast<double>(col) / 3600.0; }
  double HeightAt(std::size_t row, std::size_t col) const override
  {
    ++reads;
    return m_sample(row, col);
  }
  mutable std::size_t reads = 0;
private:
  std::size_t m_rows, m_columns;
  terrain::Datum m_datum;
  Sample m_sample;
};

using exploresense::test::ImportSample;
using exploresense::test::PutTiffWord;
using exploresense::test::ImportFixture;

void AppendWord(std::vector<std::uint8_t> & bytes, std::uint32_t word)
{
  for (int shift = 24; shift >= 0; shift -= 8)
    bytes.push_back(static_cast<std::uint8_t>(word >> shift));
}

std::vector<std::uint8_t> BuildEgbFixture(std::uint32_t rows, std::uint32_t columns,
    std::vector<std::vector<std::uint8_t>> const & blocks)
{
  std::vector<std::uint8_t> prefix;
  AppendWord(prefix,0x45474231);AppendWord(prefix,rows);AppendWord(prefix,columns);
  std::vector<std::uint8_t> index;
  for (auto const & block : blocks)
  {
    AppendWord(index,static_cast<std::uint32_t>(block.size()));
    auto const digest = terrain::Sha256(block);
    index.insert(index.end(),digest.begin(),digest.end());
  }
  auto hashed = prefix;
  hashed.insert(hashed.end(),index.begin(),index.end());
  auto const digest = terrain::Sha256(hashed);
  auto file = prefix;
  file.insert(file.end(),digest.begin(),digest.end());
  file.insert(file.end(),index.begin(),index.end());
  for (auto const & block : blocks)
    file.insert(file.end(),block.begin(),block.end());
  return file;
}
void PreferredDemTests()
{
  using namespace terrain;
  SurfaceInfo const fineInfo("GLO30","fixture",Datum::Egm2008,"fixture",1.0/3600,1.0/3600);
  SurfaceInfo const coarseInfo("GLO90","fixture",Datum::Egm2008,"fixture",1.0/1200,1.0/1200);
  auto const nan=std::numeric_limits<double>::quiet_NaN();
  Point const point(0,0);
  LambdaSurface fine(fineInfo,[](Point const & p){return HeightReading(100+p.longitude()*20000);});
  LambdaSurface coarse(coarseInfo,[](Point const & p){return HeightReading(500+p.latitude()*10000);});
  auto const height=ReadPreferredHeight(fine,coarse,point);
  Check(!height.coarse && height.source==fineInfo && height.reading.heightMeters==100 &&
        !height.fineMissing && coarse.Reads()==0,"Prefer detailed elevation");
  auto const detailed=CalculatePreferredDerivatives(fine,coarse,point);
  Check(!detailed.coarse && detailed.result.source==fineInfo &&
        detailed.result.IsAvailable() && coarse.Reads()==0,"Prefer complete detailed stencil");
  LambdaSurface edge(fineInfo,[&](Point const & p){
    return p.longitude()>0?Reading(ReadingStatus::NoTile,nan):HeightReading(100);
  });
  auto const atEdge=CalculatePreferredDerivatives(edge,coarse,point);
  auto const expected=CalculateDerivatives(coarse,point);
  Check(atEdge.coarse && atEdge.fineMissing==DerivativeStatus::NoTile &&
        atEdge.result.source==coarseInfo && edge.Reads()==9 && coarse.Reads()==18,
        "Missing fine neighbor retries entire coarse stencil");
  Near(atEdge.result.eastGradient,expected.eastGradient,0,"No cross-source east gradient");
  Near(atEdge.result.northGradient,expected.northGradient,0,"No cross-source north gradient");
  Near(atEdge.result.aspectDegrees,180,1e-8,"Coarse downhill direction");
  Check(atEdge.result.spacing.latitudeDegrees==coarseInfo.latitudeSpacingDegrees,"Actual coarse spacing");
  LambdaSurface voids(fineInfo,[&](Point const &){return Reading(ReadingStatus::NoData,nan);});
  auto const fallback=ReadPreferredHeight(voids,coarse,point);
  Check(fallback.coarse && fallback.fineMissing==ReadingStatus::NoData &&
        fallback.reading.heightMeters==500,"Explicit fine void falls back");
  Check(CalculatePreferredDerivatives(voids,coarse,point).fineMissing==DerivativeStatus::NoData,
        "Derivative fallback reason");
  LambdaSurface missing(coarseInfo,[&](Point const &){return Reading(ReadingStatus::NoTile,nan);});
  auto const unavailable=ReadPreferredHeight(voids,missing,point);
  Check(unavailable.coarse && unavailable.fineMissing==ReadingStatus::NoData &&
        unavailable.reading.status==ReadingStatus::NoTile &&
        std::isnan(unavailable.reading.heightMeters),"Missing both remains unknown");
  // Height batches preserve source and missing reason independently of
  // the future mesh. Negative and zero heights are valid readings.
  std::array<Point,3> const heightPoints{point,Point(0,.001),Point(0,-.001)};
  auto const heightBatch=CalculateHeightField(edge,heightPoints,&coarse);
  Check(heightBatch.primarySource==fineInfo && heightBatch.fallbackSource==coarseInfo &&
        heightBatch.samples.size()==3,"Height field source metadata");
  Check(heightBatch.samples[0].source==TerrainSampleSource::Primary &&
        heightBatch.samples[0].reading.heightMeters==100 &&
        heightBatch.samples[1].source==TerrainSampleSource::Fallback &&
        heightBatch.samples[1].primaryMissing==ReadingStatus::NoTile &&
        heightBatch.samples[1].reading.heightMeters==500 &&
        heightBatch.samples[2].point==heightPoints[2],"Height field preferred point order");
  auto const missingBatch=CalculateHeightField(voids,heightPoints,&missing);
  Check(missingBatch.samples[0].source==TerrainSampleSource::Unavailable &&
        missingBatch.samples[0].primaryMissing==ReadingStatus::NoData &&
        missingBatch.samples[0].reading.status==ReadingStatus::NoTile &&
        std::isnan(missingBatch.samples[0].reading.heightMeters),"Height field missing remains missing");
  LambdaSurface negativeHeight(fineInfo,[](Point const &){return HeightReading(-30);});
  auto const negativeBatch=CalculateHeightField(negativeHeight,heightPoints);
  Check(!negativeBatch.fallbackSource &&
        negativeBatch.samples[0].reading.heightMeters==-30 &&
        negativeBatch.samples[0].source==TerrainSampleSource::Primary,
        "Height field below sea level valid");
  auto const initialHeightReads=negativeHeight.Reads();
  std::vector<Point> tooManyHeights(HeightField::kMaxPoints+1,point);
  Throws([&]{(void)CalculateHeightField(negativeHeight,tooManyHeights);},"Height field point cap");
  std::stop_source heightStop;heightStop.request_stop();
  ThrowsRuntimeError([&]{(void)CalculateHeightField(negativeHeight,heightPoints,nullptr,
        heightStop.get_token());},"Height field cancellation");
  Check(negativeHeight.Reads()==initialHeightReads,"Invalid height batch has no reads");
  auto const missingSlope=CalculatePreferredDerivatives(voids,missing,point);
  Check(!missingSlope.result.IsAvailable() && std::isnan(missingSlope.result.slopeDegrees),
        "No manufactured flat slope");
  auto const reads=coarse.Reads();
  LambdaSurface damaged(fineInfo,[](Point const &)->Reading{throw std::runtime_error("damage");});
  ThrowsRuntimeError([&]{(void)ReadPreferredHeight(damaged,coarse,point);},"Read error not fallback");
  ThrowsRuntimeError([&]{(void)CalculateHeightField(damaged,heightPoints,&coarse);},
        "Height field corruption not fallback");
  Throws([&]{(void)CalculateHeightField(coarse,heightPoints,&fine);},
        "Height field source ordering");
  ThrowsRuntimeError([&]{(void)CalculatePreferredDerivatives(damaged,coarse,point);},"Slope error not fallback");
  auto const polar=CalculatePreferredDerivatives(fine,coarse,Point(90,0));
  Check(!polar.coarse && polar.result.status==DerivativeStatus::UnsupportedGeometry &&
        coarse.Reads()==reads,"Unsupported geometry not fallback");
  Throws([&]{(void)ReadPreferredHeight(coarse,fine,point);},"Resolution order required");
  LambdaSurface ellipsoid(SurfaceInfo("ellipsoid","fixture",Datum::Wgs84Ellipsoid,"fixture",
      1.0/1200,1.0/1200),[](Point const &){return HeightReading(200);});
  Throws([&]{(void)CalculatePreferredDerivatives(fine,ellipsoid,point);},"No mixed datum");
  LambdaSurface changed(fineInfo,[](Point const &){return HeightReading(1);});
  changed.ChangeInfoAfterRead(coarseInfo);
  ThrowsRuntimeError([&]{(void)ReadPreferredHeight(changed,coarse,point);},"Source change rejected");
  // A tile straddling a synthetic missing region. Different constant
  // offsets would create an artificial slope if the stencils were mixed.
  MapRasterRequest const tile{14,8192,8192,8,315,45};
  double const boundary=tile.PointAt(0,4).longitude();
  LambdaSurface patch(fineInfo,[&](Point const & p){
    return p.longitude()>=boundary?Reading(ReadingStatus::NoTile,nan):HeightReading(100);
  });
  LambdaSurface broad(coarseInfo,[](Point const &){return HeightReading(500);});
  auto const mixed=CalculatePreferredMapRasterRows(patch,broad,tile,0,8);
  std::size_t primaryCount=0,fallbackCount=0;
  for(auto const & px:mixed)
  {
    Check(px.pixel.status==DerivativeStatus::Available && px.pixel.slopeDegrees==0,
          "No artificial raster gradient across resolution boundary");
    primaryCount+=px.source==RasterSource::Primary?1u:0u;
    fallbackCount+=px.source==RasterSource::Fallback?1u:0u;
  }
  Check(primaryCount>0 && fallbackCount>0 && primaryCount+fallbackCount==64,
        "Per-pixel provenance in mixed tile");
  Check(broad.Reads()==9*fallbackCount,"Coarse stencil only for missing fine pixels");
  // Geographic field uses the same complete stencils and provenance
  // without any dependency on the XYZ projection or render requests.
  std::vector<Point> locations;
  for(int row=0;row<8;++row)
    for(int col=0;col<8;++col)
      locations.push_back(tile.PointAt(row,col));
  auto const field=TerrainField::Calculate(patch,locations,&broad);
  Check(field.PrimarySource()==fineInfo && field.FallbackSource()==coarseInfo,
        "Terrain field provenance stored once");
  Check(field.Points().size()==64 && field.Samples().size()==64,"Terrain field shape");
  auto const readsA=patch.Reads(),readsB=broad.Reads();
  auto const fixed=IlluminateTerrainField(field,{315,45});
  auto const low=IlluminateTerrainField(field,{0,0});
  auto const sunlit=IlluminateTerrainField(field,{315,45,1774008000000LL});
  auto const atSun=CalculatePreferredMapRasterRows(patch,broad,{14,8192,8192,8,315,45,1774008000000LL},0,8);
  for(std::size_t i=0;i<fixed.size();++i)
  {
    Check(field.Points()[i]==locations[i] && fixed[i].source==mixed[i].source &&
          fixed[i].pixel.status==mixed[i].pixel.status &&
          fixed[i].pixel.slopeDegrees==mixed[i].pixel.slopeDegrees &&
          fixed[i].pixel.hillshade==mixed[i].pixel.hillshade &&
          std::isnan(fixed[i].pixel.aspectDegrees),"Field legacy raster parity");
    Check(low[i].pixel.hillshade==0 && sunlit[i].pixel.hillshade==atSun[i].pixel.hillshade,
          "Field relighting matches legacy solar and fixed kernels");
  }
  // Exactly one additional legacy reference calculation above.
  Check(patch.Reads()==readsA+64*9 && broad.Reads()==readsB+fallbackCount*9,
        "Repeated field lighting does not read DEM");
  locations.clear();
  Check(field.Points().size()==64,"Terrain field owns geographic positions");
  auto const empty=TerrainField::Calculate(patch,{});
  Check(empty.Samples().empty() && IlluminateTerrainField(empty,{}).empty(),"Empty field");
  Throws([&]{(void)IlluminateTerrainField(empty,{0,91});},"Empty field still validates lighting");
  std::vector<Point> tooMany(TerrainField::kMaxPoints+1,point);
  Throws([&]{(void)TerrainField::Calculate(patch,tooMany);},"Field point budget");
  std::vector<Point> fieldPoints{{90,0},{60,179.9999}};
  auto const missingField=TerrainField::Calculate(voids,fieldPoints,&missing);
  Check(missingField.Samples()[0].status==DerivativeStatus::UnsupportedGeometry &&
        missingField.Samples()[0].source==TerrainSampleSource::Unavailable &&
        missingField.Samples()[1].status==DerivativeStatus::NoTile &&
        missingField.Samples()[1].source==TerrainSampleSource::Unavailable,
        "Field polar geometry and missing coverage distinct");
  std::stop_source fieldStop;fieldStop.request_stop();
  ThrowsRuntimeError([&]{(void)TerrainField::Calculate(patch,fieldPoints,&broad,fieldStop.get_token());},
        "Field sample cancellation");
  ThrowsRuntimeError([&]{(void)IlluminateTerrainField(field,{},fieldStop.get_token());},
        "Field lighting cancellation");
  ThrowsRuntimeError([&]{(void)TerrainField::Calculate(damaged,fieldPoints,&broad);},
        "Field corrupt source not hidden by fallback");
  auto const missingPixels=CalculatePreferredMapRasterRows(voids,missing,tile,0,1);
  for(auto const & px:missingPixels)
    Check(px.source==RasterSource::Unavailable && MapRasterArgb(MapRasterLayer::Hillshade,px.pixel)==0,
          "Missing raster provenance and transparency");
  auto solar=tile;solar.solarUtcMs=1774008000000LL;
  auto const lit=CalculatePreferredMapRasterRows(patch,broad,solar,0,1);
  auto const pure=CalculateMapRasterRows(broad,solar,0,1);
  for(std::size_t i=0;i<lit.size();++i)
    Check(lit[i].pixel.hillshade==pure[i].hillshade,"Solar lighting independent of chosen product for equal normals");
  ThrowsRuntimeError([&]{(void)CalculatePreferredMapRasterRows(damaged,broad,tile,0,1);},
      "Raster corruption not hidden by coarse fallback");
  Throws([&]{(void)CalculatePreferredMapRasterRows(broad,patch,tile,0,1);},"Raster source order");
  std::stop_source stop;stop.request_stop();
  ThrowsRuntimeError([&]{(void)CalculatePreferredDerivatives(fine,coarse,point,stop.get_token());},
      "Preferred derivative cancellation");
  ThrowsRuntimeError([&]{(void)CalculatePreferredMapRasterRows(patch,broad,tile,0,1,stop.get_token());},
      "Preferred raster cancellation");
}

void PreferredProfileTests()
{
  using namespace terrain;
  SurfaceInfo const a("fine","fixture",Datum::Egm2008,"fixture",1.0/3600,1.0/3600);
  SurfaceInfo const b("coarse","fixture",Datum::Egm2008,"fixture",1.0/1200,1.0/1200);
  double const nan=std::numeric_limits<double>::quiet_NaN();
  std::vector<Point> const points{{0,0},{0,.001},{0,.002},{0,.003},{0,.004}};
  LambdaSurface fine(a,[&](Point const & p){
    return p.longitude()<.002?HeightReading(100+p.longitude()*10000):Reading(ReadingStatus::NoTile,nan);
  });
  LambdaSurface coarse(b,[](Point const & p){return HeightReading(500-p.longitude()*5000);});
  auto const mixed=CalculatePreferredProfile(fine,coarse,points,120);
  auto const & stats=mixed.statistics;
  Check(mixed.source==a && mixed.fallbackSource==b && mixed.samples.size()==5,
        "Preferred profile source metadata and exact vertices");
  Check(stats.IsComplete() && !stats.IsContinuous() && stats.sourceTransitions==1 &&
        stats.fallbackSamples==3,"Complete heights but discontinuous source");
  Near(stats.knownAscentMeters,10,1e-8,"Only fine segment ascent");
  Near(stats.knownDescentMeters,10,1e-8,"Only coarse segment descent");
  Near(stats.minimumMeters,100,1e-8,"Absolute fine minimum");
  Near(stats.maximumMeters,490,1e-8,"Absolute coarse maximum");
  Near(stats.transitionDistanceMeters,Distance(points[1],points[2]),1e-8,"Excluded transition length");
  Near(stats.sampledKnownDistanceMeters+stats.transitionDistanceMeters,stats.distanceMeters,1e-8,
       "Known and transition interval accounting");
  Check(fine.Reads()==5 && coarse.Reads()==3,"Coarse only on missing fine positions");
  Check(mixed.samples[1].source==ProfileSource::Primary &&
        mixed.samples[2].source==ProfileSource::Fallback,"Individual sample provenance");
  auto const reads=coarse.Reads();
  LambdaSurface flat(a,[](Point const &){return HeightReading(42);});
  auto const complete=CalculatePreferredProfile(flat,coarse,points,120);
  Check(complete.statistics.IsContinuous() && complete.statistics.fallbackSamples==0 &&
        coarse.Reads()==reads,"Complete fine route does not read coarse");
  LambdaSurface voidFine(a,[&](Point const &){return Reading(ReadingStatus::NoData,nan);});
  auto const coarseOnly=CalculatePreferredProfile(voidFine,coarse,points,120);
  auto const direct=CalculateProfile(coarse,points,120);
  Check(coarseOnly.statistics.IsContinuous() && coarseOnly.statistics.fallbackSamples==5,
        "Fully coarse profile is continuous");
  Near(coarseOnly.statistics.knownDescentMeters,direct.statistics.knownDescentMeters,0,
       "Coarse-only statistics equal direct profile");
  LambdaSurface absentCoarse(b,[&](Point const &){return Reading(ReadingStatus::NoTile,nan);});
  auto const unknown=CalculatePreferredProfile(voidFine,absentCoarse,points,120);
  Check(!unknown.statistics.IsComplete() && unknown.statistics.availableSamples==0 &&
        unknown.samples.front().reading.status==ReadingStatus::NoData &&
        unknown.samples.front().source==ProfileSource::Unavailable &&
        std::isnan(unknown.statistics.knownAscentMeters),"Fine void not converted to proven absence");
  auto const pair=CalculatePreferredProfile(fine,coarse,std::vector<Point>{points[1],points[2]},120);
  Check(pair.statistics.sourceTransitions==1 && pair.statistics.sampledKnownDistanceMeters==0 &&
        std::isnan(pair.statistics.knownAscentMeters),"Only cross-source interval has undefined ascent");
  LambdaSurface damaged(a,[](Point const &)->Reading{throw std::runtime_error("damaged");});
  ThrowsRuntimeError([&]{(void)CalculatePreferredProfile(damaged,coarse,points,120);},
      "Profile read failure does not fall back");
  Throws([&]{(void)CalculatePreferredProfile(coarse,fine,points,120);},"Profile resolution order");
  std::stop_source stop;stop.request_stop();
  ThrowsRuntimeError([&]{(void)CalculatePreferredProfile(fine,coarse,points,120,kMaxProfileSamples,stop.get_token());},
      "Preferred profile cancellation");
  Throws([&]{(void)CalculatePreferredProfile(fine,coarse,points,1,2);},"Preferred profile sample budget");
}

void MapRasterTests()
{
  using namespace terrain;
  SurfaceInfo const info("fixture","1",Datum::Egm2008,"fixture",0.001,0.001);
  MapRasterRequest const world{0,0,0,2,315,30};
  Near(world.PointAt(0,0).longitude(),-90,1e-12,"XYZ longitude");
  Near(world.PointAt(0,0).latitude(),66.51326044311186,1e-10,"XYZ north pixel");
  Near(world.PointAt(1,1).latitude(),-66.51326044311186,1e-10,"XYZ south pixel");
  Throws([] { MapRasterRequest{3,8,0,16,315,45}.Validate(); },"XYZ bounds");
  Throws([] { MapRasterRequest{23,0,0,16,315,45}.Validate(); },"XYZ zoom");
  ThrowsOutOfRange([&] { (void)world.PointAt(2,0); },"XYZ pixel bounds");
  MapRasterRequest const tile{14,8192,8192,16,315,30};
  LambdaSurface flat(info,[](Point const &) { return HeightReading(100); });
  auto const first=CalculateMapRasterRows(flat,tile,0,8);
  auto const last=CalculateMapRasterRows(flat,tile,8,8);
  auto const full=CalculateMapRasterRows(flat,tile,0,16);
  Check(first.size()==128 && last.size()==128 && full.size()==256,"Map row windows");
  for(std::size_t i=0;i<full.size();++i)
  {
    auto const & p=full[i];
    auto const & batch=i<first.size()?first[i]:last[i-first.size()];
    Check(p.status==DerivativeStatus::Available && batch.status==p.status &&
          p.slopeDegrees==0 && std::isnan(p.aspectDegrees) && p.hillshade==batch.hillshade,
          "Flat map raster and batching");
    Check(MapRasterArgb(MapRasterLayer::Aspect,p)==0xffa0a0a0u &&
          MapRasterArgb(MapRasterLayer::Hillshade,p)==0xff808080u,"Flat palette");
  }
  LambdaSurface absent(info,[](Point const &) { return Reading(ReadingStatus::NoTile,std::numeric_limits<double>::quiet_NaN()); });
  auto const missing=CalculateMapRasterRows(absent,tile,0,1);
  Check(missing.size()==16 && missing.front().status==DerivativeStatus::NoTile &&
        MapRasterArgb(MapRasterLayer::Slope,missing.front())==0,"Transparent missing tile");
  LambdaSurface ramp(info,[](Point const & p) { return HeightReading(p.latitude()*10000); });
  auto const pixels=CalculateMapRasterRows(ramp,tile,1,1);
  auto const expected=CalculateDerivatives(ramp,tile.PointAt(1,0));
  Near(pixels.front().slopeDegrees,expected.slopeDegrees,1e-5,"Native spacing not pixel spacing");
  Near(pixels.front().aspectDegrees,180,1e-5,"Downhill aspect");
  Check(MapRasterArgb(MapRasterLayer::Aspect,pixels.front())==0xff28dcdcu,"Aspect palette");
  RasterPixel lit{DerivativeStatus::Available,45,180,1};
  Check(MapRasterArgb(MapRasterLayer::ShadedSlope,lit)==MapRasterArgb(MapRasterLayer::Slope,lit),
        "Fully lit thematic slope unchanged");
  Check(MapRasterArgb(MapRasterLayer::ShadedAspect,lit)==MapRasterArgb(MapRasterLayer::Aspect,lit),
        "Fully lit aspect unchanged");
  lit.hillshade=0;
  Check(MapRasterArgb(MapRasterLayer::ShadedSlope,lit)==0xff8c7c23u,"Slope shadow preserves palette");
  Check(MapRasterArgb(MapRasterLayer::ShadedAspect,lit)==0xff167979u,"Aspect shadow preserves palette");
  lit.hillshade=.5f;
  Check(MapRasterArgb(MapRasterLayer::ShadedAspect,lit)==0xff1fababu,"Intermediate shade");
  Check(MapRasterArgb(MapRasterLayer::ShadedAspect,full.front())==0xff7c7c7cu,
        "Flat shaded aspect stays gray");
  for(auto layer:{MapRasterLayer::ShadedSlope,MapRasterLayer::ShadedAspect})
    Check(MapRasterArgb(layer,missing.front())==0,"Shaded missing tile stays transparent");
  lit.hillshade=std::numeric_limits<float>::quiet_NaN();
  Throws([&]{(void)MapRasterArgb(MapRasterLayer::ShadedSlope,lit);},"Invalid composite shade");
  Check(!IsMapRasterLayer(static_cast<MapRasterLayer>(99)),"Invalid layer rejected");
  Throws([&]{(void)MapRasterArgb(static_cast<MapRasterLayer>(99),missing.front());},"Invalid layer even on missing data");
  for(auto layer:{MapRasterLayer::Slope,MapRasterLayer::Aspect,MapRasterLayer::Hillshade,
                  MapRasterLayer::ShadedSlope,MapRasterLayer::ShadedAspect})
  {
    bool const isAspect=layer==MapRasterLayer::Aspect || layer==MapRasterLayer::ShadedAspect;
    bool const isShade=layer==MapRasterLayer::ShadedSlope || layer==MapRasterLayer::ShadedAspect;
    auto const legend=MapRasterLegend(layer);
    Check(legend.size()==(isAspect?9u:layer==MapRasterLayer::Hillshade?5u:7u),"Legend sample count");
    for(auto const & entry:legend)
    {
      RasterPixel pixel{DerivativeStatus::Available,
          isAspect?30.0f:static_cast<float>(entry.value),
          entry.value==-1?std::numeric_limits<float>::quiet_NaN():static_cast<float>(entry.value),
          layer==MapRasterLayer::Hillshade?static_cast<float>(entry.value)/100.0f:1.0f};
      Check(entry.litArgb==MapRasterArgb(layer,pixel),"Legend uses exact renderer palette");
      if(isShade) pixel.hillshade=0;
      Check(entry.shadowArgb==MapRasterArgb(layer,pixel),"Legend uses exact shadow palette");
    }
  }
  Check(MapRasterLegend(MapRasterLayer::Aspect).back().value==-1,"Flat legend is explicit");
  Throws([]{(void)MapRasterLegend(static_cast<MapRasterLayer>(99));},"Invalid legend layer");
  // 2026-03-20 12:00 UTC and 00:00 UTC near Greenwich/equator.
  auto solar=tile;
  solar.solarUtcMs=1774008000000LL;
  auto const daylight=CalculateMapRasterRows(flat,solar,0,1);
  auto const center=solar.PointAt(0,0);
  auto const sun=astronomy::Position(astronomy::Body::Sun,center.latitude(),center.longitude(),solar.solarUtcMs);
  Check(sun.altitudeDeg>80,"Equatorial equinox midday");
  Near(daylight.front().hillshade,std::sin(sun.altitudeDeg*std::numbers::pi_v<double>/180),1e-6,
       "Local flat illumination follows sun altitude");
  solar.solarUtcMs-=12*3600000;
  auto const midnight=CalculateMapRasterRows(flat,solar,0,1);
  Check(midnight.front().status==DerivativeStatus::Available && midnight.front().hillshade==0,
        "No direct sunlight below geometric horizon");
  Check(MapRasterArgb(MapRasterLayer::Hillshade,midnight.front())==0xff000000u,"Night is black not missing");
  Check(MapRasterArgb(MapRasterLayer::Hillshade,CalculateMapRasterRows(absent,solar,0,1).front())==0,
        "Night missing DEM remains transparent");
  auto const nightRamp=CalculateMapRasterRows(ramp,solar,0,1);
  Check(nightRamp.front().hillshade==0,"No slope receives direct light at night");
  solar.solarUtcMs+=12*3600000;
  auto const dayRamp=CalculateMapRasterRows(ramp,solar,0,1);
  auto const local=CalculateDerivatives(ramp,solar.PointAt(0,0));
  Near(dayRamp.front().hillshade,local.Hillshade(sun.azimuthDeg,sun.altitudeDeg),1e-6,
       "Sun position drives actual slope incidence");
  auto other=solar;other.x+=8191;
  auto const distant=CalculateMapRasterRows(flat,other,0,1);
  Check(distant.front().hillshade==0,"Same UTC instant different longitude");
  auto badSolar=solar;badSolar.solarUtcMs=std::numeric_limits<std::int64_t>::max();
  Throws([&]{badSolar.Validate();},"Solar date range");
  MapTileStyle solarStyle{16,MapRasterLayer::Hillshade,315,45,solar.solarUtcMs};
  MapTileDriver solarDriver;
  MapViewportSelection solarSelection{{{14,8192,8192}},false};
  solarDriver.Update(2,solarStyle,.45f,solarSelection);
  auto solarJob=solarDriver.Next();
  Check(solarJob && solarJob->Request().solarUtcMs==solar.solarUtcMs,"Exact time in immutable job");
  solarStyle.solarUtcMs+=300000;
  solarDriver.Update(2,solarStyle,.45f,solarSelection);
  Check(!solarDriver.Wants(solarJob->ticket) && !solarDriver.Next(),"Time change invalidates old physical job");
  solarDriver.Complete(solarJob->ticket,{});
  Check(solarDriver.Next()->style.solarUtcMs==solarStyle.solarUtcMs,"Next job uses new time");
  auto const beforeReads=ramp.Reads();
  auto const colored=CalculateMapTile(ramp,{1,1,{14,8192,8192},{16,MapRasterLayer::Slope,315,30}});
  auto const singleReads=ramp.Reads()-beforeReads;
  auto const composite=CalculateMapTile(ramp,{2,1,{14,8192,8192},{16,MapRasterLayer::ShadedSlope,315,30}});
  Check(ramp.Reads()-beforeReads==2*singleReads && colored.argb.size()==composite.argb.size(),
        "Composite has one derivative pass, same sample count");
  std::stop_source stop;stop.request_stop();
  ThrowsRuntimeError([&] { (void)CalculateMapRasterRows(flat,tile,0,1,stop.get_token()); },"Cancelled map raster");
  Throws([&] { (void)CalculateMapRasterRows(flat,tile,15,2); },"Row window bounds");
  LambdaSurface changed(info,[](Point const &) { return HeightReading(100); });
  changed.ChangeInfoAfterRead(SurfaceInfo("different","1",Datum::Egm2008,"fixture",.001,.001));
  ThrowsRuntimeError([&] { (void)CalculateMapRasterRows(changed,tile,0,1); },"Changed map source");
}
void MapTileCacheTests()
{
  using namespace terrain;
  Check(FromCenteredMapTile(2,-1,0)==MapTileKey{1,0,0},"Drape NW to XYZ");
  Check(FromCenteredMapTile(2,0,-1)==MapTileKey{1,1,1},"Drape SE to XYZ");
  Check(FromCenteredMapTile(15,0,0)==MapTileKey{14,8192,8191},"Drape north y");
  Throws([] { (void)FromCenteredMapTile(1,0,0); },"World offset not silently mapped");
  Throws([] { (void)FromCenteredMapTile(2,1,0); },"Centered tile outside world");
  auto const nw=SelectMapViewport({-180,0,0,180},1);
  Check(nw.keys==std::vector<MapTileKey>{{1,0,0}} && !nw.truncated,"Exact NW viewport");
  auto const all=SelectMapViewport({-180,-180,180,180},1);
  Check(all.keys.size()==4 && !all.truncated,"Full world viewport");
  auto const clipped=SelectMapViewport({170,-10,200,10},2);
  Check(clipped.keys.size()==2 && clipped.keys.front().x==3 &&
        clipped.keys.back().x==3,"World edge clips without wrapping");
  Check(SelectMapViewport({181,0,200,10},3).keys.empty(),"Outside world empty");
  auto const huge=SelectMapViewport({-180,-180,180,180},22,8);
  Check(huge.keys.size()==8 && huge.truncated,"Bounded large viewport");
  for(auto const key:huge.keys)
    Check(std::abs(key.x-(1<<21))<=2 && std::abs(key.y-(1<<21))<=2,"Center priority");
  Throws([] { (void)SelectMapViewport({0,0,1,1},2,33); },"Viewport limit");
  Throws([] { (void)SelectMapViewport({1,0,0,1},2); },"Invalid viewport");
  MapViewportTracker tracker;
  Check(!tracker.Update({}) && tracker.Get().revision==0,"Initial empty viewport");
  Check(tracker.Update(nw) && tracker.Get().revision==1,"First viewport");
  Check(!tracker.Update(nw) && tracker.Get().revision==1,"Unchanged viewport");
  Check(tracker.Update(all) && tracker.Get().revision==2,"Changed viewport");
  Check(tracker.Update({}) && tracker.Get().revision==3 && tracker.Get().selection.keys.empty(),
      "Low zoom clears viewport");
  MapTileDriver driver;
  MapTileStyle driverStyle{4,MapRasterLayer::Hillshade,315,30};
  driver.Update(10,driverStyle,0.5f,all);
  auto emptyFrame=driver.TakeFrame();
  Check(emptyFrame && emptyFrame->entries.empty() && !driver.TakeFrame(),"Coalesced initial frame");
  auto activeJob=driver.Next();
  Check(activeJob && driver.Wants(activeJob->ticket) && !driver.Next(),"One physical terrain job");
  driver.Update(12,driverStyle,0.5f,all);
  Check(!driver.Wants(activeJob->ticket) && !driver.Next(),"Content change waits for physical worker");
  Check(!driver.Complete(activeJob->ticket+1,{}),"Wrong acknowledgement ignored");
  Check(!driver.Next(),"Wrong ack does not free slot");
  Check(!driver.Complete(activeJob->ticket,MapTileImage{std::vector<std::uint32_t>(16,0xffffffffu)}),
      "Old source result discarded");
  auto newJob=driver.Next();
  Check(newJob && newJob->ticket!=activeJob->ticket,"New generation job");
  Check(driver.Complete(newJob->ticket,MapTileImage{std::vector<std::uint32_t>(16,0xffffffffu)}),
      "Accept current source");
  auto rendered=driver.TakeFrame();
  Check(rendered && rendered->revision>emptyFrame->revision && rendered->entries.size()==1,
      "Current terrain frame");
  driver.Update(12,driverStyle,0.25f,all);
  auto opacityFrame=driver.TakeFrame();
  Check(opacityFrame && opacityFrame->generation==rendered->generation &&
        opacityFrame->entries.front().image==rendered->entries.front().image &&
        opacityFrame->opacity==0.25f,"Opacity without recompute");
  auto pending=driver.Next();
  Check(pending.has_value(),"Next worker job");
  driver.Update(0,driverStyle,0,{});
  Check(!driver.Wants(pending->ticket) && !driver.Next(),"Disabled cancels physical request");
  auto disabled=driver.TakeFrame();
  Check(disabled && disabled->entries.empty() && disabled->opacity==0,"Disabled clears renderer");
  driver.Complete(pending->ticket,{});
  Check(!driver.Next(),"Disabled idle");

  // A second renderer channel uses its own driver and ticket namespace.
  MapTileDriver thematicChannel,viewshedChannel;
  thematicChannel.Update(20,driverStyle,0.5f,all);
  viewshedChannel.Update(20,driverStyle,0.4f,all);
  auto thematicJob=thematicChannel.Next();
  auto visibilityJob=viewshedChannel.Next();
  Check(thematicJob && visibilityJob && thematicJob->ticket==visibilityJob->ticket,
      "separate overlay ticket namespaces");
  Check(thematicChannel.Complete(thematicJob->ticket,
      MapTileImage{std::vector<std::uint32_t>(16,0xffffffffu)}),"thematic tile accepted");
  Check(viewshedChannel.Complete(visibilityJob->ticket,
      MapTileImage{std::vector<std::uint32_t>(16,0xff259d80u)}),"viewshed tile accepted");
  auto thematicFrame=thematicChannel.TakeFrame();
  auto visibilityFrame=viewshedChannel.TakeFrame();
  Check(thematicFrame && visibilityFrame && thematicFrame->entries.size()==1 &&
      visibilityFrame->entries.size()==1 && thematicFrame->entries[0].image!=visibilityFrame->entries[0].image,
      "overlay images independent for same tile");
  auto oldVisibilityJob=viewshedChannel.Next();
  Check(oldVisibilityJob.has_value(),"viewshed next physical request");
  viewshedChannel.Update(21,driverStyle,0.4f,all);
  Check(!viewshedChannel.Wants(oldVisibilityJob->ticket) && !viewshedChannel.Next(),
      "viewshed generation change invalidates pending tile");
  Check(!viewshedChannel.Complete(oldVisibilityJob->ticket,
      MapTileImage{std::vector<std::uint32_t>(16,0xffcc6942u)}),"stale viewshed image rejected");
  auto clearedVisibility=viewshedChannel.TakeFrame();
  Check(clearedVisibility && clearedVisibility->entries.empty() && !thematicChannel.TakeFrame(),
      "viewshed replacement does not clear thematic frame");
  viewshedChannel.Update(0,driverStyle,0,{});
  Check(!viewshedChannel.Next() && thematicChannel.Next().has_value(),"viewshed disable preserves thematic jobs");
  MapTileCache cache(2);
  MapTileStyle style{4,MapRasterLayer::Hillshade,315,30};
  cache.Invalidate(style);
  MapTileKey a{14,8192,8192},b{14,8193,8192},c{14,8194,8192};
  std::array keys{a,b};
  cache.SetViewport(keys);
  auto first=cache.Next();
  Check(first && first->key==a && !cache.Next(),"Single priority ticket");
  SurfaceInfo const info("fixture","1",Datum::Egm2008,"fixture",0.001,0.001);
  LambdaSurface flat(info,[](Point const &) { return HeightReading(100); });
  auto image=CalculateMapTile(flat,*first);
  Check(image.argb.size()==16 && image.argb[0]==0xff808080u,"Complete tile image");
  Throws([&] { (void)cache.Publish(*first,MapTileImage{}); },"Reject partial texture");
  Check(cache.Publish(*first,std::move(image)),"Publish requested texture");
  Check(cache.Find(a) && cache.CachedBytes()==64,"Texture cache bytes");
  auto const bounds=ProjectedTileBounds(MapTileKey{1,1,0});
  Check(bounds.west==0 && bounds.south==0 && bounds.east==180 && bounds.north==180,
      "North-east XYZ texture bounds");
  auto const rgba=MapTileRgba(MapTileImage{{0x80402010u}},1);
  Check(rgba==std::vector<std::uint8_t>{64,32,16,128},"Explicit RGBA byte channels");
  auto const clearRgba=MapTileRgba(MapTileImage{{0}},1);
  Check(clearRgba==std::vector<std::uint8_t>{0,0,0,0},"Transparent texel");
  Throws([] { (void)MapTileRgba(MapTileImage{{0}},2); },"Reject bad texture size");
  auto const frame=cache.Snapshot(1,0.5f);
  Check(frame.entries.size()==1 && frame.entries.front().key==a &&
        frame.entries.front().image==cache.Find(a) && frame.opacity==0.5f,"Visible immutable frame");
  Throws([&] { (void)cache.Snapshot(0,0.5f); },"Frame revision required");
  Throws([&] { (void)cache.Snapshot(2,1.1f); },"Frame opacity bounds");
  auto invalid=frame;
  invalid.entries.push_back(invalid.entries.front());
  Throws([&] { invalid.Validate(); },"Reject duplicate frame tile");
  invalid=frame;
  invalid.entries.front().image.reset();
  Throws([&] { invalid.Validate(); },"Reject missing CPU texture");
  invalid=frame;
  invalid.entries.push_back({MapTileKey{15,16384,16384},frame.entries.front().image});
  Throws([&] { invalid.Validate(); },"Reject mixed zoom frame");
  auto second=cache.Next();
  Check(second && second->key==b,"Next visible texture");
  cache.SetViewport(std::array{a,c});
  auto third=cache.Next();
  Check(third && third->key==c && third->ticket!=second->ticket,"Obsolete job invalidated");
  Check(!cache.Publish(*second,CalculateMapTile(flat,*second)),"Reject late result");
  Check(cache.Publish(*third,CalculateMapTile(flat,*third)) && cache.CachedCount()==2,"Second visible texture");
  cache.SetViewport(std::array{b,c});
  auto fourth=cache.Next();
  Check(fourth && fourth->key==b,"Offscreen texture misses");
  Check(cache.Publish(*fourth,CalculateMapTile(flat,*fourth)) && !cache.Find(a) && cache.Find(c),
      "Evict only offscreen texture");
  auto retained=cache.Find(b);
  auto const generation=cache.Generation();
  cache.Invalidate(style);
  Check(cache.Generation()>generation && !cache.Find(b) && retained && retained->argb.size()==16,
      "Same style content invalidation; consumer owns snapshot");
  auto fifth=cache.Next();
  Check(fifth && cache.Fail(*fifth),"Failure recorded");
  cache.SetViewport(std::array{b,c});
  auto sixth=cache.Next();
  Check(sixth && sixth->key==c,"No failure spin");
  Check(cache.Fail(*sixth) && !cache.Next(),"All failed not rescheduled");
  cache.RetryFailures();
  auto retry=cache.Next();
  Check(retry && retry->key==b,"Explicit retry");
  cache.Invalidate(MapTileStyle{4,MapRasterLayer::Slope,315,30});
  Check(!cache.Publish(*retry,CalculateMapTile(flat,*retry)),"Reject old layer");
  Check(cache.Snapshot(3,0).entries.empty(),"Invalidation clears display frame");
  Throws([&] { cache.SetViewport(std::array{a,a}); },"Duplicate viewport");
  Throws([&] { cache.SetViewport(std::array{a,b,c}); },"Bounded viewport");
  auto slope=cache.Next();
  Check(slope && slope->style.layer==MapRasterLayer::Slope,"New layer selected");
  Check(cache.Publish(*slope,CalculateMapTile(flat,*slope)),"Slope texture");
  std::stop_source stop;stop.request_stop();
  ThrowsRuntimeError([&] { (void)CalculateMapTile(flat,*slope,stop.get_token()); },"Cancelled texture");
}
void ContourScreenLabelTests()
{
  using namespace terrain;
  ContourScreenRect const screen{0,0,100,100};
  std::array<ContourScreenRect,7> const labels{{
      {5,5,20,15},{18,8,35,20},{40,10,60,20},{90,90,110,100},
      {65,65,80,80},{80,80,90,90},{0,0,0,1}}};
  std::array<ContourScreenRect,1> const obstacles{{{39,9,61,21}}};
  Check(PlaceContourScreenLabels(screen,labels,obstacles)==std::vector<std::size_t>{0,4},
        "Existing map label priority, contour collisions, full viewport");
  Check(PlaceContourScreenLabels(screen,labels,{})==std::vector<std::size_t>{0,2,4},
        "Deterministic candidate order");
  std::array<ContourScreenRect,1> const invalid{{{0,0,std::numeric_limits<double>::quiet_NaN(),10}}};
  Check(PlaceContourScreenLabels(screen,labels,invalid).empty(),"Invalid blocker suppresses labels");
  std::vector<ContourScreenRect> crowded(kMaxContourLabelObstacles+1,{1,1,2,2});
  Check(PlaceContourScreenLabels(screen,labels,crowded).empty(),"Bounded blocker inventory");
  std::vector<ContourScreenRect> excessive(kMaxDisplayedContourLabels+1,{1,1,2,2});
  Check(PlaceContourScreenLabels(screen,excessive,{}).empty(),"Bounded candidates");
}

void MapContourTileTests()
{
  using namespace terrain;
  SurfaceInfo const fine("fine","1",Datum::Egm2008,"fixture",1.0/3600,1.0/3600);
  SurfaceInfo const coarse("coarse","1",Datum::Egm2008,"fixture",1.0/1200,1.0/1200);
  Check(MapContourInterval(10,fine)==200 && MapContourInterval(13,fine)==50 &&
        MapContourInterval(16,fine)==10 && MapContourInterval(16,coarse)==20,
        "Global contour interval by scale and source");
  MapContourRequest const left{{15,16384,16384},32,true};
  MapContourRequest const right{{15,16385,16384},32,true};
  MapContourRequest const below{{15,16384,16385},32,true};
  for(int i=0;i<=left.cells;++i)
  {
    Check(left.NodeAt(i,left.cells)==right.NodeAt(i,0),"Exact shared vertical contour lattice");
    Check(left.NodeAt(left.cells,i)==below.NodeAt(0,i),"Exact shared horizontal contour lattice");
  }
  auto const border=left.NodeAt(0,left.cells).longitude;
  LambdaSurface ramp(fine,[](Point const & p){return HeightReading(100.123+50000*p.latitude());});
  auto const a=CalculateMapContours(ramp,left);
  auto const b=CalculateMapContours(ramp,right);
  Check(a.validCells==1024 && a.missingCells==0 && a.intervalMeters==20 &&
        a.majorIntervalMeters==100 && !a.paths.empty(),"Map contour geometry");
  Check(ramp.Reads()==2*33*33,"Sample each lattice node once");
  auto edge=[&](MapContourTile const & tile)
  {
    std::set<std::pair<int,double>> crossings;
    for(auto const & path:tile.paths)
      for(auto const & step:path.steps)
        for(auto p:{step.From(),step.To()})
          if(p.longitude==border) crossings.emplace(path.elevationMeters,p.latitude);
    return crossings;
  };
  Check(!edge(a).empty() && edge(a)==edge(b),"Exact contour crossings on adjacent tiles");
  Check(!a.marks.hachures.empty(),"Detailed downhill marks");
  auto const boundary=left.NodeAt(0,16).longitude;
  auto const nan=std::numeric_limits<double>::quiet_NaN();
  LambdaSurface patch(fine,[&](Point const & p){
    return p.longitude()>boundary?Reading(ReadingStatus::NoTile,nan):HeightReading(100);
  });
  LambdaSurface broad(coarse,[](Point const &){return HeightReading(500);});
  auto const mixed=CalculatePreferredMapContours(patch,broad,left);
  Check(mixed.paths.empty() && mixed.validCells==1024 && mixed.missingCells==0 &&
        mixed.fallbackCells==512 && mixed.fallbackSource==coarse,
        "No artificial contours across offset of two flat DEM products");
  Check(patch.Reads()==33*33 && broad.Reads()==33*17,"Only required coarse nodes read");
  // Same geographic kernel can be called without any map tile key.
  std::vector<double> latitudes,longitudes;
  for(int i=0;i<=left.cells;++i)
  {
    latitudes.push_back(left.NodeAt(i,0).latitude);
    longitudes.push_back(left.NodeAt(0,i).longitude);
  }
  auto const geographic=CalculateGeographicContours(ramp,latitudes,longitudes,20);
  Check(geographic.primarySource==fine && !geographic.fallbackSource &&
        geographic.primaryCells==1024 && geographic.primaryPaths==a.paths &&
        geographic.missingCells==0,"Geographic/legacy contour path parity");
  auto const mixedGeo=CalculateGeographicContours(patch,latitudes,longitudes,20,&broad);
  Check(mixedGeo.primaryCells==512 && mixedGeo.fallbackCells==512 &&
        mixedGeo.fallbackSource==coarse && mixedGeo.missingCells==0 &&
        mixedGeo.primaryPaths.empty() && mixedGeo.fallbackPaths.empty(),
        "Geographic mixed-source flat cells do not create artificial contours");
  // Rectangular high-latitude lattice beyond Web Mercator's limit.
  std::array<double,3> const polarLat{89.1,89.0,88.8};
  std::array<double,4> const polarLon{179.7,179.8,179.9,180.0};
  LambdaSurface polarRamp(fine,[](Point const & p){return HeightReading((p.latitude()-88.8)*1000);});
  auto const polarGeo=CalculateGeographicContours(polarRamp,polarLat,polarLon,20);
  Check(polarGeo.primaryCells==6 && polarGeo.missingCells==0 &&
        !polarGeo.primaryPaths.empty() && polarRamp.Reads()==12,
        "Rectangular high-latitude contour lattice outside Mercator");
  auto const before=polarRamp.Reads();
  Throws([&]{(void)CalculateGeographicContours(polarRamp,std::array{89.0,89.1},polarLon,20);},
        "Reversed latitude rejected");
  Throws([&]{(void)CalculateGeographicContours(polarRamp,polarLat,std::array{179.0,-179.0},20);},
        "Unsplit antimeridian rejected");
  Throws([&]{(void)CalculateGeographicContours(polarRamp,polarLat,polarLon,0);},
        "Invalid interval rejected");
  Throws([&]{(void)CalculateGeographicContours(polarRamp,polarLat,polarLon,20,&polarRamp);},
        "Unordered sources rejected");
  std::stop_source contourStop;contourStop.request_stop();
  ThrowsRuntimeError([&]{(void)CalculateGeographicContours(polarRamp,polarLat,polarLon,20,
       nullptr,contourStop.get_token());},"Geographic contour cancellation");
  Check(polarRamp.Reads()==before,"Rejected requests perform no DEM reads");
  auto const reads=broad.Reads();
  auto const complete=CalculatePreferredMapContours(ramp,broad,left);
  Check(complete.fallbackCells==0 && complete.paths==a.paths && broad.Reads()==reads,
        "Complete detailed tile avoids coarse sampling");
  LambdaSurface absent(fine,[&](Point const &){return Reading(ReadingStatus::NoTile,nan);});
  LambdaSurface coarseRamp(coarse,[](Point const & p){return HeightReading(100.123+50000*p.latitude());});
  auto const fallback=CalculatePreferredMapContours(absent,coarseRamp,left);
  auto const expected=CalculateMapContours(coarseRamp,left);
  Check(fallback.paths==expected.paths && fallback.fallbackCells==1024 &&
        fallback.missingCells==0,"Whole coarse cell contours match direct coarse result");
  LambdaSurface voidCoarse(coarse,[&](Point const &){return Reading(ReadingStatus::NoData,nan);});
  auto const unknown=CalculatePreferredMapContours(absent,voidCoarse,left);
  Check(unknown.validCells==0 && unknown.missingCells==1024 && unknown.paths.empty(),
        "Missing both contour sources stays empty");
  auto const paired=CalculatePreferredMapContourViewport(absent,coarseRamp,std::array{left.key,right.key},32,20,true);
  Check(paired==CalculateMapContourViewport(coarseRamp,std::array{left.key,right.key},32,20,true),
        "Full coarse viewport parity");
  LambdaSurface broken(fine,[](Point const &)->Reading{throw std::runtime_error("damaged");});
  ThrowsRuntimeError([&]{(void)CalculatePreferredMapContours(broken,broad,left);},"No fallback on contour read error");
  Throws([&]{(void)CalculatePreferredMapContours(broad,patch,left);},"Contour source order");
  auto const bounds=ProjectedTileBounds(left.key);
  double const spacing=(bounds.east-bounds.west)/4;
  auto const frame=BuildMapContourFrame(std::array{a,b},spacing);
  Check(!frame.strokes.empty() && frame.intervalMeters==20 &&
        frame.majorIntervalMeters==100,"Projected contour frame");
  Check(frame==BuildMapContourFrame(std::array{b,a},spacing),"Arrival independent contour frame");
  auto const packet=EncodeMapContourFrame(frame);
  Check(DecodeMapContourFrame(packet)==frame,"Contour bridge round trip");
  auto invalidPacket=packet;invalidPacket.pop_back();
  Throws([&]{(void)DecodeMapContourFrame(invalidPacket);},"Truncated contour packet");
  invalidPacket=packet;invalidPacket[4]=1.5;
  Throws([&]{(void)DecodeMapContourFrame(invalidPacket);},"Fractional contour count");
  invalidPacket=packet;invalidPacket[11]=9;
  Throws([&]{(void)DecodeMapContourFrame(invalidPacket);},"Invalid contour kind");
  std::array viewport{left.key,right.key};
  int checkpoints=0;
  auto viewportFrame=CalculateMapContourViewport(ramp,viewport,32,20,true,[&]{++checkpoints;});
  Check(checkpoints==4 && !viewportFrame.strokes.empty(),"Single surface viewport frame");
  Check(viewportFrame==BuildMapContourFrame(std::array{a,b},(bounds.east-bounds.west)*0.4),
        "Viewport frame parity");
  int cancelled=0;
  ThrowsRuntimeError([&]{(void)CalculateMapContourViewport(ramp,viewport,32,20,true,[&]{
    if(++cancelled==2) throw std::runtime_error("cancelled");
  });},"Viewport cancellation between tiles");
  Throws([&]{(void)CalculateMapContourViewport(ramp,std::array{left.key,left.key},32,20,true);},
        "Duplicate viewport tile");
  auto const batches=BatchMapContourStrokes(frame);
  std::vector<bool> submitted(frame.strokes.size(),false);
  for(auto const & batch:batches)
  {
    Check(batch.key.zoom==frame.zoom && !batch.indices.empty() &&
        batch.indices.size()<=512,"Bounded local contour batch");
    for(auto const index:batch.indices)
    {
      Check(index<submitted.size() && !submitted[index],"Each contour stroke submitted once");
      submitted[index]=true;
    }
  }
  Check(std::all_of(submitted.begin(),submitted.end(),[](bool v){return v;}),"Complete contour batches");
  auto badFrame=frame;
  badFrame.strokes.front().to.x=180;
  Throws([&]{(void)BatchMapContourStrokes(badFrame);},"Reject world spanning contour");
  badFrame=frame;badFrame.strokes.front().from.x=std::numeric_limits<double>::quiet_NaN();
  Throws([&]{badFrame.Validate();},"Reject nonfinite contour");
  auto manual=left;manual.intervalMeters=5;
  auto const detailed=CalculateMapContours(ramp,manual);
  Check(detailed.intervalMeters==5 && detailed.majorIntervalMeters==25,
        "Manual contour interval");
  Check(BuildMapContourFrame(std::array{detailed},spacing).intervalMeters==5,
        "Manual frame interval preserved");
  Throws([&]{(void)BuildMapContourFrame(std::array{detailed,b},spacing);},"Reject mixed intervals");
  manual.intervalMeters=7;
  Throws([&]{manual.Validate();},"Reject unsupported manual interval");
  for(auto const & line:frame.strokes)
    Check(line.from.x>=bounds.west-1e-10 && line.to.x<=bounds.east+(bounds.east-bounds.west)+1e-10 &&
          line.from.y>=bounds.south-1e-10 && line.to.y<=bounds.north+1e-10,"Projected line bounds");
  for(std::size_t i=0;i<frame.labels.size();++i)
    for(std::size_t j=0;j<i;++j)
      Check(std::hypot(frame.labels[i].position.x-frame.labels[j].position.x,
                       frame.labels[i].position.y-frame.labels[j].position.y)>=spacing,
            "Frame label spacing");
  auto one=a,two=b;
  one.paths.clear();one.marks={};two.paths.clear();two.marks={};
  auto const p=left.NodeAt(1,32),q=left.NodeAt(2,32);
  ContourSegment const shared{100,p,q,false};
  one.paths.push_back({100,{{shared,true}},false});
  two.paths.push_back({100,{{shared,false}},false});
  one.marks.labels.push_back({100,p,0});
  two.marks.labels.push_back({100,p,0});
  auto const dedup=BuildMapContourFrame(std::array{one,two},spacing);
  Check(dedup.strokes.size()==1 && dedup.labels.size()==1 &&
        dedup.strokes.front().kind==MapContourStroke::Kind::Major,"Shared boundary emitted once");
  Check(BuildMapContourFrame(std::array{two},spacing).strokes.size()==1,
        "Boundary retained when other tile absent");
  Throws([&]{(void)BuildMapContourFrame(std::array{one,one},spacing);},"Duplicate tile rejected");
  auto bad=two;bad.source=coarse;
  Throws([&]{(void)BuildMapContourFrame(std::array{one,bad},spacing);},"Mixed source rejected");
  bad=two;bad.marks.labels.push_back({100,{0,150},0});
  Throws([&]{(void)BuildMapContourFrame(std::array{one,bad},spacing);},"Outside label rejected");
  Throws([&]{(void)BuildMapContourFrame(std::array{one},0);},"Invalid label distance rejected");
  std::stop_source frameStop;frameStop.request_stop();
  ThrowsRuntimeError([&]{(void)BuildMapContourFrame(std::array{one,two},spacing,frameStop.get_token());},
      "Cancelled contour frame");
  for(auto const & h:a.marks.hachures)
    Check(h.to.latitude<h.from.latitude && h.to.longitude>=left.NodeAt(0,0).longitude &&
          h.to.longitude<=border,"Downhill hachure stays in tile");
  auto noMarks=left;noMarks.hachures=false;
  Check(CalculateMapContours(ramp,noMarks).marks.hachures.empty(),"Hachures optional");
  LambdaSurface missing(fine,[](Point const &){return Reading(ReadingStatus::NoTile,
      std::numeric_limits<double>::quiet_NaN());});
  auto absentTile=CalculateMapContours(missing,left);
  Check(absentTile.paths.empty() && absentTile.validCells==0 && absentTile.missingCells==1024 &&
        absentTile.marks.labels.empty() && absentTile.marks.hachures.empty(),"No contours in missing DEM");
  LambdaSurface flat(fine,[](Point const &){return HeightReading(100);});
  Check(CalculateMapContours(flat,left).paths.empty(),"No fabricated flat contours");
  LambdaSurface wrong(SurfaceInfo("fixture","1",Datum::Unknown,"fixture",.001,.001),
      [](Point const &){return HeightReading(100);});
  Throws([&]{(void)CalculateMapContours(wrong,left);},"Require known contour datum");
  Throws([]{MapContourRequest{{9,0,0},32,true}.Validate();},"Contour low zoom limit");
  Throws([]{MapContourRequest{{15,0,0},33,true}.Validate();},"Common power of two lattice");
  ThrowsOutOfRange([&]{(void)left.NodeAt(33,0);},"Contour node bounds");
  auto const seam=MapContourRequest{{10,1023,500},32,true};
  Check(seam.NodeAt(0,32).longitude==180.0,"Keep positive antimeridian geometry");
  std::stop_source stop;stop.request_stop();
  ThrowsRuntimeError([&]{(void)CalculateMapContours(ramp,left,stop.get_token());},"Cancelled contour tile");
  LambdaSurface changed(fine,[](Point const &){return HeightReading(100);});
  changed.ChangeInfoAfterRead(coarse);
  ThrowsRuntimeError([&]{(void)CalculateMapContours(changed,left);},"Changed contour source");
}
}  // namespace

int main()
{
  {
    double decimalValue=99;
    Check(terrain::ParseFiniteDecimal("-1.25e+2",decimalValue),"signed decimal exponent");
    Near(decimalValue,-125,0,"decimal exponent value");
    Check(terrain::ParseFiniteDecimal(".5",decimalValue),"leading decimal point");
    Near(decimalValue,.5,0,"decimal fraction value");
    Check(terrain::ParseFiniteDecimal("5.",decimalValue),"trailing decimal point");
    Near(decimalValue,5,0,"decimal integer value");
    Check(terrain::ParseFiniteDecimal("-0.0",decimalValue)&&std::signbit(decimalValue),
        "decimal negative zero");
    Check(terrain::ParseFiniteDecimal("0e-20",decimalValue)&&decimalValue==0,"decimal exact zero");
    for(std::string_view invalidDecimal:{"","-",".","-.","1e","1e+","1e-","1.2.3","1,5",
        " 1","1 ","+1","--1","nan","inf","0x1p0","1e9999","1e-9999","1junk"})
    {
      decimalValue=99;
      Check(!terrain::ParseFiniteDecimal(invalidDecimal,decimalValue)&&decimalValue==99,
          "invalid decimal leaves output unchanged");
    }
    float sentinelValue=0;
    Check(terrain::ParseFiniteDecimal("-3.2767e4",sentinelValue)&&sentinelValue==-32767.0f,
        "TIFF floating sentinel decimal");
    Check(!terrain::ParseFiniteDecimal("1e39",sentinelValue),"float overflow rejected");
    Check(!terrain::ParseFiniteDecimal("1e-60",sentinelValue),"float underflow rejected");
    // Install a custom decimal punctuation temporarily to verify that the
    // file parser does not depend on the host's current locale.
    struct CommaDecimal : std::numpunct<char>
    {
      char do_decimal_point() const override { return ','; }
    };
    auto const oldLocale=std::locale::global(std::locale(std::locale::classic(),new CommaDecimal));
    bool const localeIndependent=terrain::ParseFiniteDecimal("1.25",decimalValue)&&decimalValue==1.25;
    std::locale::global(oldLocale);
    Check(localeIndependent,"decimal parsing independent of global locale");
  }

  PreferredDemTests();
  PreferredProfileTests();
  MapRasterTests();
  MapTileCacheTests();
  ContourScreenLabelTests();
  MapContourTileTests();
  using terrain::Arc;
  using terrain::Destination;
  using terrain::Distance;
  using terrain::Point;

  Point const zero(0.0, 0.0);
  Near(Distance(zero, Point(0.0, 1.0)), std::numbers::pi_v<double> * terrain::kEarthRadiusMeters / 180.0,
       1e-8, "one degree at equator");

  Arc const dateLine(Point(0.0, 179.0), Point(0.0, -179.0));
  Near(dateLine.DistanceMeters(), 222390.16, 0.1, "short date-line arc");
  Check(std::abs(dateLine.At(0.5).longitude()) == 180.0, "date-line midpoint longitude");
  Near(dateLine.At(0.5).latitude(), 0.0, 1e-10, "date-line midpoint latitude");
  Check(dateLine.At(0.0) == Point(0.0, 179.0), "exact arc start");
  Check(dateLine.At(1.0) == Point(0.0, -179.0), "exact arc end");

  Check(Point(90.0, 123.0) == Point(90.0, 0.0), "north-pole longitude canonicalization");
  Check(Point(-90.0, -180.0) == Point(-90.0, 0.0), "south-pole longitude canonicalization");
  Near(Distance(Point(90.0, -180.0), Point(90.0, 100.0)), 0.0, 0.0, "same pole distance");
  Arc const polar(Point(80.0, 0.0), Point(80.0, 180.0));
  Near(polar.At(0.5).latitude(), 90.0, 1e-10, "polar arc midpoint");
  Throws([] { Arc(Point(0.0, 0.0), Point(0.0, 180.0)); }, "antipodal arc rejected");
  Throws([&] { dateLine.At(std::numeric_limits<double>::quiet_NaN()); }, "NaN fraction rejected");
  Check(Distance(Point(0.0, 0.0), Point(0.0, 1e-10)) > 0.0, "small nonzero arc retained");

  Point const north = Destination(zero, 0.0, 1000.0);
  Near(north.latitude(), 1000.0 / terrain::kEarthRadiusMeters * 180.0 / std::numbers::pi_v<double>,
       1e-12, "northward destination");
  Near(north.longitude(), 0.0, 1e-12, "northward destination longitude");
  Point const east = Destination(zero, 90.0, 1000.0);
  Near(east.latitude(), 0.0, 1e-12, "eastward destination latitude");
  Near(east.longitude(), 1000.0 / terrain::kEarthRadiusMeters * 180.0 / std::numbers::pi_v<double>,
       1e-12, "eastward destination longitude");
  Check(Destination(zero, 360.0, 1000.0) == north, "360 degree bearing canonicalized");
  Check(Destination(zero, 45.0, 0.0) == zero, "zero-distance destination");

  Throws([] { Point(-90.0001, 0.0); }, "latitude below range rejected");
  Throws([] { Point(0.0, 180.0001); }, "longitude above range rejected");
  Throws([] { Point(std::numeric_limits<double>::quiet_NaN(), 0.0); }, "NaN latitude rejected");
  Throws([] { Point(0.0, std::numeric_limits<double>::infinity()); }, "infinite longitude rejected");
  Throws([&] { Destination(Point(90.0, 0.0), 0.0, 0.0); }, "pole destination rejected");
  Throws([&] { Destination(zero, -1.0, 1.0); }, "negative bearing rejected");
  Throws([&] { Destination(zero, 0.0, std::numeric_limits<double>::quiet_NaN()); }, "NaN distance rejected");

  // Immutable DEM grid and bilinear interpolation.
  terrain::Grid const oriented(60.0, 30.0, 61.0, 31.0, 2, 2, terrain::Datum::Egm96,
                               {100, 200, 300, 400});
  Near(oriented.Height(61.0, 30.0), 100.0, 0.0, "grid north-west node");
  Near(oriented.Height(61.0, 31.0), 200.0, 0.0, "grid north-east node");
  Near(oriented.Height(60.0, 30.0), 300.0, 0.0, "grid south-west node");
  Near(oriented.Height(60.0, 31.0), 400.0, 0.0, "grid south-east node");
  Near(oriented.Height(60.5, 30.5), 250.0, 1e-10, "grid bilinear center");
  Near(oriented.Height(60.75, 30.25), 175.0, 1e-10, "grid bilinear quarter");
  Check(oriented.GetDatum() == terrain::Datum::Egm96, "grid retains vertical datum");
  Check(oriented.Rows() == 2 && oriented.Columns() == 2, "grid dimensions");
  Near(oriented.LatitudeSpacing(), 1.0, 0.0, "grid latitude spacing");
  Near(oriented.LongitudeSpacing(), 1.0, 0.0, "grid longitude spacing");
  Near(oriented.LatitudeAt(0), 61.0, 0.0, "grid first row north");
  Near(oriented.LatitudeAt(1), 60.0, 0.0, "grid last row south");
  Near(oriented.LongitudeAt(0), 30.0, 0.0, "grid first column west");
  Near(oriented.LongitudeAt(1), 31.0, 0.0, "grid last column east");

  terrain::Grid const voidGrid(60.0, 30.0, 61.0, 31.0, 2, 2, terrain::Datum::Egm96,
                               {-40, 0, 10, terrain::Grid::kNoData});
  Near(voidGrid.Height(61.0, 30.0), -40.0, 0.0, "negative terrain elevation retained");
  Near(voidGrid.Height(61.0, 31.0), 0.0, 0.0, "real zero elevation retained");
  Near(voidGrid.Height(61.0, 30.5), -20.0, 0.0, "zero-weight void does not poison edge");
  Near(voidGrid.Height(60.5, 30.0), -15.0, 0.0, "zero-weight void does not poison edge node");
  Check(std::isnan(voidGrid.Height(60.0, 31.0)), "void node returns NaN");
  Check(std::isnan(voidGrid.Height(60.5, 30.5)), "positive-weight void returns NaN");
  Check(!voidGrid.Contains(59.999, 30.5), "grid rejects south extrapolation");
  Check(std::isnan(voidGrid.Height(61.001, 30.5)), "grid rejects north extrapolation");
  Check(std::isnan(voidGrid.Height(60.5, 29.999)), "grid rejects west extrapolation");
  Check(std::isnan(voidGrid.Height(60.5, 31.001)), "grid rejects east extrapolation");
  Check(std::isnan(voidGrid.Height(std::numeric_limits<double>::quiet_NaN(), 30.0)), "grid rejects NaN latitude");
  Check(std::isnan(voidGrid.Height(60.0, std::numeric_limits<double>::infinity())), "grid rejects infinite longitude");

  terrain::Grid const nonSquare(-2.0, -3.0, 0.0, 1.0, 3, 4, terrain::Datum::Unknown,
      {0, 10, 20, 30, 40, 50, 60, 70, 80, 90, 100, 110});
  Near(nonSquare.LatitudeSpacing(), 1.0, 0.0, "non-square latitude spacing");
  Near(nonSquare.LongitudeSpacing(), 4.0 / 3.0, 1e-12, "non-square longitude spacing");
  Near(nonSquare.Height(-1.0, -3.0 + 8.0 / 3.0), 60.0, 1e-10, "non-square exact interior node");
  Near(nonSquare.Height(-1.0, -1.0), 55.0, 1e-10, "non-square interpolation");
  Near(nonSquare.Height(-2.0, 1.0), 110.0, 0.0, "non-square south-east boundary");
  Throws([] { terrain::Grid(0, 0, 1, 1, 2, 2, terrain::Datum::Unknown, {1}); }, "grid rejects wrong sample count");
  Throws([] { terrain::Grid(0, 179, 1, -179, 2, 2, terrain::Datum::Unknown, {1, 2, 3, 4}); }, "grid rejects dateline-spanning bounds");
  Throws([] { terrain::Grid(0, 0, 91, 1, 2, 2, terrain::Datum::Unknown, {1, 2, 3, 4}); }, "grid rejects latitude beyond pole");
  Throws([] { terrain::Grid(0, 0, 1, 1, 3602, 2, terrain::Datum::Unknown, {}); }, "grid rejects oversized dimensions");
  Throws([] { terrain::Grid(0, 0, 1, 1, 2, 2, static_cast<terrain::Datum>(99), {1, 2, 3, 4}); }, "grid rejects invalid datum enum");
  ThrowsOutOfRange([&] { (void)oriented.SampleAt(2, 0); }, "grid rejects out-of-range sample row");
  Near(oriented.HeightAt(0, 1), 200.0, 0.0, "grid exact sample access");
  Check(std::isnan(voidGrid.HeightAt(1, 1)), "grid exact void access returns NaN");
  std::vector<std::int16_t> ownedSamples{7, 8, 9, 10};
  terrain::Grid const ownedGrid(0, 0, 1, 1, 2, 2, terrain::Datum::Unknown, ownedSamples);
  ownedSamples[0] = 99;
  Near(ownedGrid.HeightAt(0, 0), 7.0, 0.0, "grid owns its sample storage");

  // Shared surface contract and WGS84 terrain derivatives.
  terrain::SurfaceInfo const info("synthetic", "1", terrain::Datum::Egm2008, "fixture",
                                  1.0 / 3600.0, 1.0 / 3600.0);
  LambdaSurface flat(info, [](terrain::Point const &) { return HeightReading(-80.0); });
  auto const flatResult = terrain::CalculateDerivatives(flat, terrain::Point(0.0, 0.0));
  Check(flatResult.IsAvailable(), "flat terrain derivative available");
  Check(flatResult.source == info, "derivative retains source provenance");
  Near(flatResult.slopeDegrees, 0.0, 0.0, "flat terrain slope");
  Near(flatResult.SlopePercent(), 0.0, 0.0, "flat terrain slope percent");
  Check(std::isnan(flatResult.aspectDegrees), "flat terrain has no aspect");
  Check(std::isnan(flatResult.UphillAzimuthDegrees()), "flat terrain has no uphill bearing");
  Near(flatResult.Hillshade(315.0, 30.0), 0.5, 1e-12, "flat terrain diffuse hillshade");
  Near(flatResult.Hillshade(0.0, 90.0), 1.0, 1e-12, "flat terrain overhead illumination");
  Near(flatResult.Hillshade(90.0, 0.0), 0.0, 1e-12, "flat terrain horizon illumination");
  Check(flat.Reads() == 9, "derivative reads the complete nine-point stencil");

  LambdaSurface risingEast(info, [](terrain::Point const & point) {
    return HeightReading(point.longitude() * 111319.490793);
  });
  auto const eastResult = terrain::CalculateDerivatives(risingEast, terrain::Point(0.0, 0.0));
  Near(eastResult.eastGradient, 1.0, 1e-9, "east gradient");
  Near(eastResult.northGradient, 0.0, 1e-12, "east slope north gradient");
  Near(eastResult.slopeDegrees, 45.0, 1e-8, "east slope angle");
  Near(eastResult.SlopePercent(), 100.0, 1e-7, "east slope percent");
  Near(eastResult.aspectDegrees, 270.0, 1e-8, "east-rising slope faces west");
  Near(eastResult.UphillAzimuthDegrees(),90,1e-8,"east uphill bearing");
  auto const alongEast=terrain::CalculateDirectionalSlope(100,90,90);
  Near(alongEast.degrees,45,1e-12,"Directional ascent");
  Near(alongEast.percent,100,1e-12,"Directional percent");
  auto const alongWest=terrain::CalculateDirectionalSlope(100,90,270);
  Near(alongWest.degrees,-45,1e-12,"Directional descent");
  Near(alongWest.percent,-100,1e-12,"Signed descent percent");
  auto const across=terrain::CalculateDirectionalSlope(100,90,0);
  Check(across.degrees==0 && across.percent==0,"Exact cross slope");
  auto const oblique=terrain::CalculateDirectionalSlope(100,90,45);
  Near(oblique.percent,100/std::sqrt(2.0),1e-12,"Oblique slope projection");
  Near(oblique.degrees,std::atan(1/std::sqrt(2.0))*180/std::numbers::pi_v<double>,
       1e-12,"Oblique slope angle");
  Near(terrain::CalculateDirectionalSlope(100,0,360).percent,100,0,"Azimuth wrap");
  double const nan=std::numeric_limits<double>::quiet_NaN();
  Check(terrain::CalculateDirectionalSlope(0,nan,31).percent==0,"Flat direction");
  Check(std::isnan(terrain::CalculateDirectionalSlope(nan,nan,31).degrees),"Unknown direction");
  Throws([]{(void)terrain::CalculateDirectionalSlope(10,0,-1);},"Invalid travel direction");
  Throws([]{(void)terrain::CalculateDirectionalSlope(-10,0,90);},"Invalid maximum slope");
  Throws([]{(void)terrain::CalculateDirectionalSlope(10,360,90);},"Invalid uphill bearing");
  Near(eastResult.Hillshade(270.0, 45.0), 1.0, 1e-10, "sun illuminates west-facing slope");
  Near(eastResult.Hillshade(90.0, 0.0), 0.0, 1e-12, "opposite low sun does not illuminate slope");

  LambdaSurface risingNorth(info, [](terrain::Point const & point) {
    return HeightReading(point.latitude() * 110574.275822 * 0.5);
  });
  auto const northResult = terrain::CalculateDerivatives(risingNorth, terrain::Point(0.0, 0.0));
  Near(northResult.northGradient, 0.5, 1e-9, "north gradient");
  Near(northResult.eastGradient, 0.0, 1e-12, "north slope east gradient");
  Near(northResult.slopeDegrees, std::atan(0.5) * 180.0 / std::numbers::pi_v<double>, 1e-8,
       "north slope angle");
  Near(northResult.aspectDegrees, 180.0, 1e-8, "north-rising slope faces south");
  Near(northResult.UphillAzimuthDegrees(),0,1e-8,"north uphill wraps to zero");

  LambdaSurface diagonal(info, [](terrain::Point const & point) {
    return HeightReading(-point.longitude() * 111319.490793 - point.latitude() * 110574.275822);
  });
  auto const diagonalResult = terrain::CalculateDerivatives(diagonal, terrain::Point(0.0, 0.0));
  Near(diagonalResult.aspectDegrees, 45.0, 1e-8, "diagonal downhill aspect");
  Near(diagonalResult.UphillAzimuthDegrees(),225,1e-8,"diagonal uphill bearing");
  Near(diagonalResult.slopeDegrees, std::atan(std::sqrt(2.0)) * 180.0 / std::numbers::pi_v<double>,
       1e-8, "diagonal slope angle");
  Near(diagonalResult.SlopePercent(), 100.0 * std::sqrt(2.0), 1e-7, "diagonal slope percent");

  LambdaSurface eastHighLatitude(info, [](terrain::Point const & point) {
    return HeightReading(point.longitude() * 10000.0);
  });
  auto const equator = terrain::CalculateDerivatives(eastHighLatitude, terrain::Point(0.0, 0.0));
  auto const highLatitude = terrain::CalculateDerivatives(eastHighLatitude, terrain::Point(60.0, 0.0));
  Near(highLatitude.eastGradient, 10000.0 / 55800.001572, 1e-9, "WGS84 high-latitude east scale");
  Check(highLatitude.eastGradient > 1.99 * equator.eastGradient, "longitude spacing contracts with latitude");
  Near(highLatitude.aspectDegrees, 270.0, 1e-8, "high-latitude west-facing aspect");

  std::vector<terrain::Point> stencilPoints;
  LambdaSurface dateLineSurface(info, [&](terrain::Point const & point) {
    stencilPoints.push_back(point);
    double delta = point.longitude() + 180.0;
    if (delta > 180.0) delta -= 360.0;
    return HeightReading(delta * 111319.490793);
  });
  auto const dateLineResult = terrain::CalculateDerivatives(dateLineSurface, terrain::Point(0.0, 180.0));
  Check(stencilPoints.size() == 9, "date-line stencil has nine points");
  Check(std::any_of(stencilPoints.begin(), stencilPoints.end(), [](auto const & p) { return p.longitude() > 179.0; }),
        "date-line stencil retains eastern longitudes");
  Check(std::any_of(stencilPoints.begin(), stencilPoints.end(), [](auto const & p) { return p.longitude() < -179.0; }),
        "date-line stencil wraps western longitudes");
  Near(dateLineResult.eastGradient, 1.0, 1e-8, "date-line gradient has no artificial jump");

  LambdaSurface noData(info, [](terrain::Point const & point) {
    return point.longitude() > 0.0 ? terrain::Reading(terrain::ReadingStatus::NoData,
        std::numeric_limits<double>::quiet_NaN()) : HeightReading(0.0);
  });
  auto const voidResult = terrain::CalculateDerivatives(noData, terrain::Point(0.0, 0.0));
  Check(voidResult.status == terrain::DerivativeStatus::NoData, "void stencil remains no-data");
  Check(std::isnan(voidResult.slopeDegrees), "void stencil does not become flat");
  Check(std::isnan(voidResult.UphillAzimuthDegrees()),"void has no uphill bearing");
  Check(std::isnan(voidResult.Hillshade(315.0, 45.0)), "void stencil has no hillshade");
  LambdaSurface missingTile(info, [](terrain::Point const & point) {
    return point.longitude() < 0.0 ? terrain::Reading(terrain::ReadingStatus::NoTile,
        std::numeric_limits<double>::quiet_NaN()) : terrain::Reading(terrain::ReadingStatus::NoData,
        std::numeric_limits<double>::quiet_NaN());
  });
  Check(terrain::CalculateDerivatives(missingTile, terrain::Point(0.0, 0.0)).status ==
        terrain::DerivativeStatus::NoTile, "missing tile remains distinct from void");

  LambdaSurface unsupported(info, [](terrain::Point const &) { return HeightReading(0.0); });
  Check(terrain::CalculateDerivatives(unsupported, terrain::Point(90.0, 0.0)).status ==
        terrain::DerivativeStatus::UnsupportedGeometry, "pole stencil rejected");
  Check(unsupported.Reads() == 0, "unsupported pole performs no source reads");
  LambdaSurface coarse(terrain::SurfaceInfo("coarse", "1", terrain::Datum::Egm96, "", 2.0, 2.0),
                       [](terrain::Point const &) { return HeightReading(0.0); });
  Check(terrain::CalculateDerivatives(coarse, terrain::Point(0.0, 0.0)).status ==
        terrain::DerivativeStatus::UnsupportedGeometry, "coarse stencil rejected");
  Check(coarse.Reads() == 0, "unsupported coarse grid performs no reads");

  LambdaSurface failing(info, [](terrain::Point const &) -> terrain::Reading {
    throw std::runtime_error("damaged terrain record");
  });
  ThrowsRuntimeError([&] { (void)terrain::CalculateDerivatives(failing, terrain::Point(0.0, 0.0)); },
                     "terrain IO failure propagates");
  Throws([&] { (void)flatResult.Hillshade(0.0, -1.0); }, "negative sun elevation rejected");
  Throws([&] { (void)flatResult.Hillshade(std::numeric_limits<double>::quiet_NaN(), 45.0); },
         "NaN sun azimuth rejected");
  Throws([&] { (void)flatResult.Hillshade(361.0, 45.0); }, "out-of-range sun azimuth rejected");
  std::stop_source stopSource;
  stopSource.request_stop();
  ThrowsRuntimeError([&] { (void)terrain::CalculateDerivatives(flat, terrain::Point(0.0, 0.0), stopSource.get_token()); },
                     "cancelled derivative is rejected");
  LambdaSurface changing(info, [](terrain::Point const &) { return HeightReading(0.0); });
  changing.ChangeInfoAfterRead(terrain::SurfaceInfo("synthetic", "2", terrain::Datum::Egm2008,
      "fixture", 1.0 / 3600.0, 1.0 / 3600.0));
  ThrowsRuntimeError([&] { (void)terrain::CalculateDerivatives(changing, terrain::Point(0.0, 0.0)); },
                     "changed terrain provenance is rejected");
  Throws([] { terrain::SurfaceInfo(" ", "1", terrain::Datum::Egm96, "", 1.0, 1.0); },
         "empty terrain dataset is rejected");
  Throws([] { terrain::SurfaceInfo("x", "1", terrain::Datum::Egm96, "", 0.0, 1.0); },
         "invalid terrain spacing is rejected");
  Throws([] { terrain::Reading(terrain::ReadingStatus::Available,
      std::numeric_limits<double>::quiet_NaN()); }, "available NaN reading rejected");
  Throws([] { terrain::Reading(terrain::ReadingStatus::NoTile, 0.0); }, "missing zero reading rejected");

  // Horizontal route profiles share the surface contract and never bridge missing data.
  std::vector<terrain::Point> const profileRoute{terrain::Point(0.0, 0.0), terrain::Point(0.0, 1.0)};
  auto const profilePlan = terrain::SampleProfileGeometry(profileRoute, 30000.0);
  Check(profilePlan.size() == 5, "profile plan subdivides to the requested maximum step");
  Check(profilePlan.front().point == profileRoute.front(), "profile plan includes exact first vertex");
  Check(profilePlan.back().point == profileRoute.back(), "profile plan includes exact last vertex");
  Check(profilePlan.front().distanceMeters == 0.0, "profile starts at zero distance");
  Check(profilePlan.back().distanceMeters > 111000.0 && profilePlan.back().distanceMeters < 112000.0,
        "profile uses horizontal great-circle distance");
  for (std::size_t i = 1; i < profilePlan.size(); ++i)
    Check(profilePlan[i].distanceMeters - profilePlan[i - 1].distanceMeters <= 30000.000001,
          "profile intervals respect maximum step");
  auto const duplicatePlan = terrain::SampleProfileGeometry(
      {terrain::Point(0.0, 0.0), terrain::Point(0.0, 0.0), terrain::Point(0.0, 1.0)}, 30000.0);
  Check(duplicatePlan.size() == profilePlan.size(), "duplicate vertices do not add samples");
  auto const pointPlan = terrain::SampleProfileGeometry({terrain::Point(12.0, 34.0)}, 10.0);
  Check(pointPlan.size() == 1 && pointPlan.front().distanceMeters == 0.0,
        "single point profile is supported");
  auto const dateLinePlan = terrain::SampleProfileGeometry(
      {terrain::Point(0.0, 179.0), terrain::Point(0.0, -179.0)}, 100000.0);
  Check(dateLinePlan.size() == 4, "date-line profile uses short arc");
  Check(std::abs(dateLinePlan.back().distanceMeters - 222390.16) < 0.1,
        "date-line profile distance is not wrapped around the world");
  Throws([] { (void)terrain::SampleProfileGeometry({}, 10.0); }, "empty profile rejected");
  Throws([&] { (void)terrain::SampleProfileGeometry(profileRoute, 0.0); }, "zero profile step rejected");
  Throws([&] { (void)terrain::SampleProfileGeometry(profileRoute,
      std::numeric_limits<double>::infinity()); }, "infinite profile step rejected");
  Throws([&] { (void)terrain::SampleProfileGeometry(profileRoute, 1.0, 2); },
         "sample limit rejects excessive profile before reading");
  Throws([&] { (void)terrain::SampleProfileGeometry(profileRoute, 1.0, 0); },
         "zero profile sample limit rejected");

  LambdaSurface profileSurface(info, [](terrain::Point const & point) {
    return HeightReading(point.longitude() * 100.0);
  });
  auto const profile = terrain::CalculateProfile(profileSurface, profileRoute, 30000.0);
  Check(profile.samples.size() == 5, "profile samples use the exact geometry plan");
  Check(profile.statistics.IsComplete(), "complete profile coverage reported");
  Check(profile.statistics.availableSamples == 5 && profile.statistics.totalSamples == 5,
        "profile sample counts");
  Near(profile.statistics.minimumMeters, 0.0, 0.0, "profile minimum height");
  Near(profile.statistics.maximumMeters, 100.0, 1e-10, "profile maximum height");
  Near(profile.statistics.knownAscentMeters, 100.0, 1e-8, "profile known ascent");
  Near(profile.statistics.knownDescentMeters, 0.0, 0.0, "profile known descent");
  Near(profile.statistics.sampledKnownDistanceMeters, profile.statistics.distanceMeters, 1e-8,
       "complete profile known distance");
  Check(profile.source == info, "profile preserves source provenance");

  LambdaSurface gappedProfile(info, [](terrain::Point const & point) {
    if (point.longitude() > 0.4 && point.longitude() < 0.6)
      return terrain::Reading(terrain::ReadingStatus::NoData, std::numeric_limits<double>::quiet_NaN());
    return HeightReading(point.longitude() * 100.0);
  });
  auto const gapped = terrain::CalculateProfile(gappedProfile, profileRoute, 30000.0);
  Check(!gapped.statistics.IsComplete(), "profile gap is reflected in completeness");
  Check(gapped.statistics.availableSamples == 4, "profile counts only known readings");
  Near(gapped.statistics.sampledKnownDistanceMeters, gapped.statistics.distanceMeters * 0.5, 1e-7,
       "profile known distance excludes the gap");
  Near(gapped.statistics.knownAscentMeters, 50.0, 1e-8, "profile ascent does not bridge gap");
  Near(gapped.statistics.knownDescentMeters, 0.0, 0.0, "profile descent does not bridge gap");

  LambdaSurface emptyProfile(info, [](terrain::Point const &) {
    return terrain::Reading(terrain::ReadingStatus::NoTile, std::numeric_limits<double>::quiet_NaN());
  });
  auto const empty = terrain::CalculateProfile(emptyProfile, profileRoute, 30000.0);
  Check(empty.statistics.availableSamples == 0, "all-missing profile has no known samples");
  Check(std::isnan(empty.statistics.minimumMeters) && std::isnan(empty.statistics.maximumMeters),
        "all-missing profile has unknown extrema");
  Check(std::isnan(empty.statistics.knownAscentMeters) && std::isnan(empty.statistics.knownDescentMeters),
        "all-missing profile has unknown ascent and descent");

  LambdaSurface singleProfile(info, [](terrain::Point const &) { return HeightReading(12.0); });
  auto const single = terrain::CalculateProfile(singleProfile, {terrain::Point(1.0, 2.0)}, 5.0);
  Check(single.samples.size() == 1, "single point elevation is read once");
  Near(single.statistics.knownAscentMeters, 0.0, 0.0, "single point ascent is zero");
  Near(single.statistics.knownDescentMeters, 0.0, 0.0, "single point descent is zero");

  LambdaSurface failingProfile(info, [](terrain::Point const &) -> terrain::Reading {
    throw std::runtime_error("terrain profile read failed");
  });
  ThrowsRuntimeError([&] { (void)terrain::CalculateProfile(failingProfile, profileRoute, 30000.0); },
                     "profile read error propagates");
  std::stop_source profileStop;
  LambdaSurface cancellingProfile(info, [&](terrain::Point const &) {
    profileStop.request_stop();
    return HeightReading(1.0);
  });
  ThrowsRuntimeError([&] { (void)terrain::CalculateProfile(cancellingProfile, profileRoute, 30000.0,
      terrain::kMaxProfileSamples, profileStop.get_token()); }, "profile cancellation aborts partial result");
  LambdaSurface changingProfile(info, [](terrain::Point const &) { return HeightReading(1.0); });
  changingProfile.ChangeInfoAfterRead(terrain::SurfaceInfo("synthetic", "changed", terrain::Datum::Egm2008,
      "fixture", 1.0 / 3600.0, 1.0 / 3600.0));
  ThrowsRuntimeError([&] { (void)terrain::CalculateProfile(changingProfile, profileRoute, 30000.0); },
                     "profile rejects source changes");

  // Line-of-sight, viewshed and horizon calculations use only the shared surface contract.
  Near(terrain::RayHeight(1000.0, 0.0, 12.0, 20.0, terrain::kEarthRadiusMeters), 12.0, 0.0,
       "sight line exact observer endpoint");
  Near(terrain::RayHeight(1000.0, 1.0, 12.0, 20.0, terrain::kEarthRadiusMeters), 20.0, 0.0,
       "sight line exact target endpoint");
  Near(terrain::RayHeight(100000.0, 0.37, 100.0, 30.0, terrain::kEarthRadiusMeters),
       terrain::RayHeight(100000.0, 0.63, 30.0, 100.0, terrain::kEarthRadiusMeters), 1e-8,
       "sight line is reversible");
  Near(terrain::ApparentSlope(1000.0, 10.0, 0.0, terrain::kEarthRadiusMeters),
       terrain::ApparentSlope(1000.0, 10.0, 0.0, terrain::kEarthRadiusMeters), 0.0,
       "apparent slope is deterministic");
  Throws([] { (void)terrain::RayHeight(0.0, 0.5, 0.0, 0.0, terrain::kEarthRadiusMeters); },
         "zero-length ray rejected");
  Throws([] { (void)terrain::ApparentSlope(0.0, 0.0, 0.0, terrain::kEarthRadiusMeters); },
         "zero-distance apparent slope rejected");

  terrain::VisibilitySettings const lineSettings(100.0, 100, 1.0);
  LambdaSurface clearLine(info, [](terrain::Point const &) { return HeightReading(0.0); });
  auto const clear = terrain::CalculateVisibility(clearLine, terrain::Point(0.0, 0.0),
      terrain::Point(0.0, 0.01), 10.0, 10.0, lineSettings);
  Check(clear.status == terrain::VisibilityStatus::Visible, "flat short sight line visible with clearance");
  Check(clear.samples.size() == 13, "sight line includes both endpoints and fixed intervals");
  Check(clear.samples.front().point == terrain::Point(0.0, 0.0) &&
        clear.samples.back().point == terrain::Point(0.0, 0.01), "sight line endpoints retained");
  Check(clear.MinimumInteriorClearanceMeters() > 0.0, "visible line has positive known clearance");
  Check(!clear.KnownObstruction(), "clear line has no known obstruction");
  Near(clear.samples.front().clearanceMeters, 10.0, 0.0, "observer endpoint offset");
  Near(clear.samples.back().clearanceMeters, 10.0, 0.0, "target endpoint offset");

  LambdaSurface ridgeLine(info, [](terrain::Point const & point) {
    return std::abs(point.longitude() - 0.005) < 0.0002 ? HeightReading(100.0) : HeightReading(0.0);
  });
  auto const blockedLine = terrain::CalculateVisibility(ridgeLine, terrain::Point(0.0, 0.0),
      terrain::Point(0.0, 0.01), 10.0, 10.0, lineSettings);
  Check(blockedLine.status == terrain::VisibilityStatus::Blocked, "known ridge blocks sight line");
  Check(blockedLine.KnownObstruction(), "blocked line retains known obstruction");
  Check(blockedLine.MinimumInteriorClearanceMeters() <= 0.0, "ridge has non-positive clearance");
  using terrain::SightlineConclusion;
  auto const clearExplanation=terrain::ExplainSightline(clear);
  Check(clearExplanation.conclusion==SightlineConclusion::Visible &&
        clearExplanation.obstructions.empty() && clearExplanation.unknownRuns.empty(),
        "Visible sightline explanation");
  auto const ridgeExplanation=terrain::ExplainSightline(blockedLine);
  Check(ridgeExplanation.conclusion==SightlineConclusion::Blocked &&
        ridgeExplanation.obstructions.size()==1 &&
        ridgeExplanation.firstObstructionIndex==6 &&
        ridgeExplanation.criticalObstructionIndex==6,
        "Single blocking sample explained as marker");
  auto const & singleObstruction=ridgeExplanation.obstructions.front();
  Check(singleObstruction.run.firstIndex==6 && singleObstruction.run.lastIndex==6 &&
        singleObstruction.run.firstPoint==blockedLine.samples[6].point &&
        singleObstruction.minimumClearanceMeters==blockedLine.MinimumInteriorClearanceMeters(),
        "Sightline marker geographic provenance");
  auto const ridgeReads=ridgeLine.Reads();
  (void)terrain::ExplainSightline(blockedLine);
  Check(ridgeLine.Reads()==ridgeReads,"Sightline explanation never reads DEM");

  LambdaSurface gappedLine(info, [](terrain::Point const & point) {
    if (std::abs(point.longitude() - 0.0016667) < 0.0002) return HeightReading(100.0);
    if (point.longitude() > 0.006 && point.longitude() < 0.008)
      return terrain::Reading(terrain::ReadingStatus::NoData, std::numeric_limits<double>::quiet_NaN());
    return HeightReading(0.0);
  });
  auto const unknownLine = terrain::CalculateVisibility(gappedLine, terrain::Point(0.0, 0.0),
      terrain::Point(0.0, 0.01), 10.0, 10.0, lineSettings);
  Check(unknownLine.status == terrain::VisibilityStatus::Unknown, "missing sight-line data makes result unknown");
  Check(unknownLine.voidSamples > 0, "sight line counts void samples");
  Check(unknownLine.KnownObstruction(), "known ridge survives later missing data");
  auto const gapExplanation=terrain::ExplainSightline(unknownLine);
  Check(gapExplanation.conclusion==SightlineConclusion::BlockedWithGaps &&
        gapExplanation.obstructions.size()==1 && gapExplanation.unknownRuns.size()==1 &&
        gapExplanation.obstructions[0].run.lastIndex<gapExplanation.unknownRuns[0].firstIndex,
        "Known blocker distinct from missing samples");
  LambdaSurface separateRidges(info,[](terrain::Point const & p){
    if(p.longitude()>.001 && p.longitude()<.003) return HeightReading(80);
    if(p.longitude()>.006 && p.longitude()<.008) return HeightReading(150);
    return HeightReading(0);
  });
  auto const multiLine=terrain::CalculateVisibility(separateRidges,terrain::Point(0,0),
      terrain::Point(0,.01),10,10,lineSettings);
  auto const multiExplanation=terrain::ExplainSightline(multiLine);
  Check(multiExplanation.obstructions.size()==2 &&
        multiExplanation.obstructions[0].run.firstIndex==2 &&
        multiExplanation.obstructions[0].run.lastIndex==3 &&
        multiExplanation.obstructions[1].run.firstIndex==8 &&
        multiExplanation.obstructions[1].run.lastIndex==9 &&
        multiExplanation.firstObstructionIndex==2 &&
        multiExplanation.criticalObstructionIndex==8,
        "Separate obstruction runs and strongest obstruction");
  Check(multiExplanation.obstructions[1].run.firstDistanceMeters==
        multiLine.samples[8].distanceMeters,"Sightline distance retained");
  auto touchLine=clear;
  touchLine.samples[4].clearanceMeters=0;
  touchLine.samples[4].ground=HeightReading(touchLine.samples[4].rayHeightMeters);
  auto const touchExplanation=terrain::ExplainSightline(touchLine);
  Check(touchExplanation.conclusion==SightlineConclusion::Blocked &&
        touchExplanation.firstObstructionIndex==4,"Zero interior clearance counts as blocker");
  auto const endpointContact=terrain::CalculateVisibility(clearLine,terrain::Point(0,0),
      terrain::Point(0,.01),0,100,lineSettings);
  Check(terrain::ExplainSightline(endpointContact).obstructions.empty(),
        "Observer contact is not an interior obstruction");
  auto corruptLine=clear;
  corruptLine.samples[2].distanceMeters=corruptLine.samples[1].distanceMeters;
  Throws([&]{(void)terrain::ExplainSightline(corruptLine);},"Unordered sightline rejected");
  std::stop_source explainStop;explainStop.request_stop();
  ThrowsRuntimeError([&]{(void)terrain::ExplainSightline(clear,explainStop.get_token());},
        "Sightline explanation cancellation");

  LambdaSurface missingEndpoint(info, [](terrain::Point const & point) {
    if (point.longitude() == 0.0)
      return terrain::Reading(terrain::ReadingStatus::NoTile, std::numeric_limits<double>::quiet_NaN());
    return HeightReading(0.0);
  });
  auto const noRay = terrain::CalculateVisibility(missingEndpoint, terrain::Point(0.0, 0.0),
      terrain::Point(0.0, 0.01), 10.0, 10.0, lineSettings);
  Check(noRay.status == terrain::VisibilityStatus::Unknown, "missing endpoint prevents ray construction");
  Check(std::isnan(noRay.samples[1].rayHeightMeters), "unknown endpoint makes ray heights unavailable");
  auto const noRayExplanation=terrain::ExplainSightline(noRay);
  Check(noRayExplanation.conclusion==SightlineConclusion::Unknown &&
        noRayExplanation.obstructions.empty() && noRayExplanation.unknownRuns.size()==1 &&
        noRayExplanation.unknownRuns.front().firstIndex==0 &&
        noRayExplanation.unknownRuns.front().lastIndex==noRay.samples.size()-1,
        "Undefined ray cannot invent obstructions");

  LambdaSurface noReads(info, [](terrain::Point const &) { return HeightReading(0.0); });
  Throws([&] { (void)terrain::CalculateVisibility(noReads, terrain::Point(0.0, 0.0),
      terrain::Point(0.0, 0.01), 0.0, 0.0, terrain::VisibilitySettings(1.0, 3, 1.0)); },
      "visibility sample limit rejected");
  Check(noReads.Reads() == 0, "visibility sample limit checked before elevation reads");
  Throws([&] { (void)terrain::CalculateVisibility(noReads, terrain::Point(0.0, 0.0),
      terrain::Point(0.0, 0.000000001), 0.0, 0.0, lineSettings); }, "too-short visibility distance rejected");
  Throws([&] { (void)terrain::CalculateVisibility(noReads, terrain::Point(0.0, 0.0),
      terrain::Point(0.0, 5.0), 0.0, 0.0, lineSettings); }, "too-long visibility distance rejected");
  Throws([] { terrain::VisibilitySettings(0.0, 10, 1.0); }, "invalid visibility step rejected");
  Throws([] { terrain::VisibilitySettings(10.0, 2, 1.0); }, "visibility minimum sample count enforced");
  Throws([] { terrain::VisibilitySettings(10.0, 10, 2.1); }, "visibility radius factor bounded");
  auto mutatedLineSettings = lineSettings;
  mutatedLineSettings.maxStepMeters = 0.0;
  Throws([&] { (void)terrain::CalculateVisibility(noReads, terrain::Point(0.0, 0.0),
      terrain::Point(0.0, 0.01), 0.0, 0.0, mutatedLineSettings); },
      "mutated visibility settings revalidated at call boundary");
  Throws([] { (void)terrain::RayHeight(1000.0, 1.1, 0.0, 0.0, terrain::kEarthRadiusMeters); },
      "out-of-range ray fraction rejected");
  Throws([] { (void)terrain::ApparentSlope(1000.0, 0.0,
      std::numeric_limits<double>::infinity(), terrain::kEarthRadiusMeters); },
      "non-finite apparent terrain height rejected");
  Throws([] { terrain::RequireObserverOffset(-0.1); }, "negative observer offset rejected");
  Throws([] { terrain::RequireObserverOffset(100001.0); }, "excessive observer offset rejected");

  terrain::ViewshedSettings const polarSettings(1000.0, 8, 4, 1.0);
  LambdaSurface flatViewshed(info, [](terrain::Point const &) { return HeightReading(0.0); });
  auto const viewshed = terrain::CalculateViewshed(flatViewshed, terrain::Point(0.0, 0.0),
      20.0, 0.0, polarSettings);
  Check(viewshed.elevationReads == 1 + 2 * 8 * 4, "viewshed obeys exact bounded read budget");
  Check(viewshed.Count(terrain::VisibilityStatus::Visible) == 32, "flat near-field viewshed visible");
  Check(viewshed.Count(terrain::VisibilityStatus::Blocked) == 0, "flat near-field viewshed unblocked");
  Check(viewshed.Count(terrain::VisibilityStatus::Unknown) == 0, "complete viewshed has no unknown cells");
  Near(viewshed.BearingDegrees(2), 90.0, 0.0, "viewshed bearings clockwise from true north");
  Near(viewshed.DistanceMeters(3), 1000.0, 0.0, "viewshed outer ring radius");
  Near(terrain::Distance(viewshed.PointAt(0, 0), viewshed.observer), 250.0, 0.01,
       "viewshed north cell position");
  Check(!viewshed.KnownObstructionAt(0, 0), "flat viewshed has no obstruction flag");

  LambdaSurface ridgeViewshed(info, [](terrain::Point const & point) {
    return point.longitude() > 0.0010 && point.longitude() < 0.0015 ? HeightReading(200.0) : HeightReading(0.0);
  });
  auto const ridgeView = terrain::CalculateViewshed(ridgeViewshed, terrain::Point(0.0, 0.0),
      20.0, 0.0, polarSettings);
  Check(ridgeView.KnownObstructionAt(2, 0) || ridgeView.KnownObstructionAt(2, 1),
        "viewshed records known east obstruction");
  Check(ridgeView.StatusAt(2, 2) == terrain::VisibilityStatus::Blocked ||
        ridgeView.StatusAt(2, 2) == terrain::VisibilityStatus::Unknown,
        "viewshed obstruction affects farther cells");

  LambdaSurface gappedViewshed(info, [](terrain::Point const & point) {
    if (point.longitude() > 0.0010 && point.longitude() < 0.0015)
      return terrain::Reading(terrain::ReadingStatus::NoTile, std::numeric_limits<double>::quiet_NaN());
    return HeightReading(0.0);
  });
  auto const gappedView = terrain::CalculateViewshed(gappedViewshed, terrain::Point(0.0, 0.0),
      20.0, 0.0, polarSettings);
  Check(gappedView.StatusAt(2, 0) == terrain::VisibilityStatus::Unknown,
        "viewshed missing near tile marks unknown");
  Check(gappedView.StatusAt(2, 3) == terrain::VisibilityStatus::Unknown,
        "viewshed missing near tile propagates outward");

  LambdaSurface missingObserver(info, [](terrain::Point const &) {
    return terrain::Reading(terrain::ReadingStatus::NoData, std::numeric_limits<double>::quiet_NaN());
  });
  auto const unknownView = terrain::CalculateViewshed(missingObserver, terrain::Point(0.0, 0.0),
      20.0, 0.0, polarSettings);
  Check(unknownView.elevationReads == 1, "unknown viewshed observer avoids unnecessary reads");
  Check(unknownView.Count(terrain::VisibilityStatus::Unknown) == 32,
        "unknown observer makes every viewshed cell unknown");
  Throws([] { terrain::ViewshedSettings(1000.0, 3, 4, 1.0); }, "viewshed minimum bearing count enforced");
  Throws([] { terrain::ViewshedSettings(1000.0, 8, 0, 1.0); }, "viewshed minimum ring count enforced");
  Throws([] { terrain::ViewshedSettings(0.001, 8, 1, 1.0); }, "viewshed minimum radial spacing enforced");
  auto mutatedViewshedSettings = polarSettings;
  mutatedViewshedSettings.rings = 0;
  Throws([&] { (void)terrain::CalculateViewshed(flatViewshed, terrain::Point(0.0, 0.0),
      20.0, 0.0, mutatedViewshedSettings); }, "mutated viewshed settings revalidated at call boundary");
  Throws([&] { (void)terrain::CalculateViewshed(flatViewshed, terrain::Point(90.0, 0.0),
      20.0, 0.0, polarSettings); }, "viewshed pole observer rejected");

  LambdaSurface flatHorizon(info, [](terrain::Point const &) { return HeightReading(0.0); });
  auto const horizon = terrain::CalculateHorizon(flatHorizon, terrain::Point(0.0, 0.0),
      20.0, polarSettings);
  Check(horizon.elevationReads == 1 + 8 * 8, "horizon samples two points per ring and bearing");
  Check(horizon.directions.size() == 8, "horizon returns one direction per bearing");
  Check(horizon.directions[0].coverage == terrain::HorizonCoverage::Complete,
        "complete horizon coverage reported");
  Check(std::isfinite(horizon.AngleAt(0.0)), "horizon exact north angle available");
  Near(horizon.AngleAt(360.0), horizon.AngleAt(0.0), 0.0, "horizon north seam wraps");
  Near(horizon.AngleAt(22.5), (horizon.AngleAt(0.0) + horizon.AngleAt(45.0)) / 2.0,
       1e-12, "horizon interpolates adjacent complete bearings");
  LambdaSurface partialHorizon(info, [](terrain::Point const & point) {
    if (point.latitude() > 0.0001)
      return terrain::Reading(terrain::ReadingStatus::NoData, std::numeric_limits<double>::quiet_NaN());
    return HeightReading(0.0);
  });
  auto const partial = terrain::CalculateHorizon(partialHorizon, terrain::Point(0.0, 0.0),
      20.0, polarSettings);
  Check(partial.directions[0].coverage == terrain::HorizonCoverage::Unknown ||
        partial.directions[0].coverage == terrain::HorizonCoverage::Partial,
        "horizon marks missing north samples");
  Check(std::isnan(partial.AngleAt(0.0)), "horizon does not interpolate incomplete bearing");
  Check(std::isnan(partial.AngleAt(22.5)), "horizon does not interpolate across incomplete direction");
  Throws([&] { (void)horizon.AngleAt(-1.0); }, "negative horizon bearing rejected");
  Throws([&] { (void)horizon.AngleAt(361.0); }, "excessive horizon bearing rejected");
  Throws([&] { (void)terrain::CalculateHorizon(flatHorizon, terrain::Point(90.0, 0.0),
      20.0, polarSettings); }, "horizon pole observer rejected");

  // A transient viewshed map reuses one polar snapshot, not the DEM.
  {
    using terrain::ViewshedMapState;
    auto mapFixture=viewshed;
    mapFixture.cells[2*polarSettings.rings+1]=5; // east, 500m, blocked
    mapFixture.cells[2*polarSettings.rings+2]=6; // east, 750m, unknown+obstruction
    auto const mapReadCount=flatViewshed.Reads();
    terrain::ViewshedMapSampler const sampler(mapFixture);
    Check(sampler.Classify(mapFixture.observer)==ViewshedMapState::Unknown,"unsampled observer disk");
    Check(sampler.Classify(terrain::Destination(mapFixture.observer,0,124))==ViewshedMapState::Unknown,
        "inner half-ring unknown");
    Check(sampler.Classify(terrain::Destination(mapFixture.observer,0,126))==ViewshedMapState::Visible,
        "first ring begins after half spacing");
    Check(sampler.Classify(mapFixture.PointAt(2,1))==ViewshedMapState::Blocked,"blocked polar center");
    Check(sampler.Classify(mapFixture.PointAt(2,2))==ViewshedMapState::Unknown,
        "known obstruction does not erase unknown coverage");
    Check(sampler.Classify(mapFixture.PointAt(2,3))==ViewshedMapState::Visible,"outer ring included");
    Check(sampler.Classify(terrain::Destination(mapFixture.observer,0,1001))==ViewshedMapState::Outside,
        "outside requested radius transparent");
    Check(sampler.Classify(terrain::Destination(mapFixture.observer,359,500))==ViewshedMapState::Visible,
        "north bearing seam");
    Check(sampler.Classify(terrain::Destination(mapFixture.observer,91,490))==ViewshedMapState::Blocked,
        "nearest polar sample rather than interpolated categories");
    Check(sampler.Classify(terrain::Destination(mapFixture.observer,65,500))==ViewshedMapState::Visible,
        "adjacent bearing sector");
    terrain::ViewshedMapSampler const absentSampler(unknownView);
    Check(absentSampler.Classify(unknownView.PointAt(0,0))==ViewshedMapState::Unknown,
        "no observer ground remains unknown");
    auto seamFixture=mapFixture;
    seamFixture.observer=Point(60,179.999);
    terrain::ViewshedMapSampler const seamSampler(seamFixture);
    Check(seamFixture.PointAt(2,1).longitude()<0 &&
        seamSampler.Classify(seamFixture.PointAt(2,1))==ViewshedMapState::Blocked,
        "date line inverse classification at high latitude");
    for(std::size_t bearing=0;bearing<polarSettings.bearings;++bearing)
      for(std::size_t ring=0;ring<polarSettings.rings;++ring)
        Check(seamSampler.Classify(seamFixture.PointAt(bearing,ring))==
            sampler.Classify(mapFixture.PointAt(bearing,ring)),"all sample centers round trip");
    // Globe/other projection consumers query the same underlying field
    // without importing XYZ keys, palettes, raster sizes or graphics state.
    terrain::ViewshedField const field(seamFixture);
    std::vector<Point> points{seamFixture.observer,seamFixture.PointAt(2,1),
      seamFixture.PointAt(2,2),seamFixture.PointAt(2,3),
      terrain::Destination(seamFixture.observer,0,1001)};
    auto const states=field.ClassifyBatch(points);
    using State=terrain::ViewshedFieldState;
    Check(states==std::vector<State>{State::Unknown,State::Blocked,State::Unknown,
                                    State::Visible,State::Outside},"geographic field batch order");
    for(std::size_t i=0;i<points.size();++i)
      Check(states[i]==seamSampler.Classify(points[i]),"legacy adapter field parity");
    Check(field.ClassifyBatch({}).empty(),"empty geographic field batch");
    std::vector<Point> excessive(terrain::ViewshedField::kMaxBatchPoints+1,zero);
    Throws([&]{(void)field.ClassifyBatch(excessive);},"geographic batch bound");
    excessive.pop_back();
    Check(field.ClassifyBatch(excessive).size()==terrain::ViewshedField::kMaxBatchPoints,
        "maximum geographic batch accepted");
    std::stop_source fieldStop;fieldStop.request_stop();
    ThrowsRuntimeError([&]{(void)field.ClassifyBatch(points,fieldStop.get_token());},
        "geographic field cancellation");
    Check(flatViewshed.Reads()==mapReadCount,"geographic field does not reread DEM");
    auto const distant=seamSampler.RenderTile({3,0,0},16);
    Check(distant.argb.size()==256 &&
        std::all_of(distant.argb.begin(),distant.argb.end(),[](auto p){return p==0;}),
        "outside tile entirely transparent");
    // Observer at equator / Greenwich lies on four adjacent XYZ tiles.
    std::set<std::uint32_t> colors;
    for(int tileY:{16383,16384})
      for(int tileX:{16383,16384})
      {
        terrain::MapTileKey const key{15,tileX,tileY};
        auto const image=sampler.RenderTile(key,32);
        terrain::MapRasterRequest const req{15,tileX,tileY,32,315,45};
        for(int row=0;row<32;++row)
          for(int col=0;col<32;++col)
          {
            auto const pixel=image.argb[static_cast<std::size_t>(row*32+col)];
            colors.insert(pixel);
            Check(pixel==terrain::ViewshedMapArgb(sampler.Classify(req.PointAt(row,col))),
                "projected viewshed pixel classification");
          }
        Check(terrain::MapTileRgba(image,32).size()==4096,"existing texture byte adapter");
      }
    Check(colors.size()==4 && colors.count(0)==1,"visible blocked unknown and outside colors differ");
    Check(flatViewshed.Reads()==mapReadCount,"viewshed rasterization does not read DEM");
    auto damagedFixture=mapFixture;damagedFixture.cells.pop_back();
    Throws([&]{terrain::ViewshedMapSampler invalid(damagedFixture);},"truncated viewshed snapshot");
    damagedFixture=mapFixture;damagedFixture.cells[0]=3;
    Throws([&]{terrain::ViewshedMapSampler invalid(damagedFixture);},"reserved viewshed status rejected");
    damagedFixture=mapFixture;damagedFixture.cells[0]=0x82;
    Throws([&]{terrain::ViewshedMapSampler invalid(damagedFixture);},"reserved viewshed bits rejected");
    damagedFixture=unknownView;damagedFixture.cells[0]=0;
    Throws([&]{terrain::ViewshedMapSampler invalid(damagedFixture);},"invalid missing observer state");
    Throws([&]{(void)sampler.RenderTile({15,16384,16384},257);},"viewshed raster size bound");
    std::stop_source viewshedRenderStop;viewshedRenderStop.request_stop();
    ThrowsRuntimeError([&]{(void)sampler.RenderTile({15,16384,16384},32,viewshedRenderStop.get_token());},
        "viewshed tile cancellation");
  }

  // Three rolling rows reproduce point derivatives without nine reads per pixel.
  double const rasterStep = 1.0 / 3600.0;
  terrain::SurfaceInfo const rasterInfo("raster", "1", terrain::Datum::Egm2008, "fixture",
                                       rasterStep, rasterStep);
  LambdaSurface rasterSurface(rasterInfo, [](Point const & p) {
    return HeightReading(p.longitude() * 20000.0 + p.latitude() * 3000.0);
  });
  auto const raster = terrain::Raster::Calculate(rasterSurface, Point(60.0, 30.0), 8, 12, 315.0, 30.0);
  Check(rasterSurface.Reads() == 10 * 14, "raster reads a single rolling halo");
  Check(raster.Source() == rasterInfo, "raster retains source");
  Check(raster.Origin() == Point(60.0, 30.0), "raster origin");
  Near(raster.PointAt(7, 11).latitude(), 60.0 - 7 * rasterStep, 1e-12, "raster southward rows");
  Near(raster.PointAt(7, 11).longitude(), 30.0 + 11 * rasterStep, 1e-12, "raster eastward columns");
  for (int row = 0; row < raster.Rows(); ++row)
    for (int col = 0; col < raster.Columns(); ++col)
    {
      auto const d = terrain::CalculateDerivatives(rasterSurface, raster.PointAt(row, col));
      auto const & pixel = raster.PixelAt(row, col);
      Check(pixel.status == d.status, "raster matches point status");
      Near(pixel.slopeDegrees, d.slopeDegrees, 1e-5, "raster matches point slope");
      Near(pixel.aspectDegrees, d.aspectDegrees, 2e-5, "raster matches point aspect");
      Near(pixel.hillshade, d.Hillshade(315.0, 30.0), 1e-6, "raster matches point hillshade");
    }

  LambdaSurface rasterFlat(rasterInfo, [](Point const &) { return HeightReading(0.0); });
  auto const black = terrain::Raster::Calculate(rasterFlat, zero, 1, 1, 0.0, 0.0);
  Check(black.PixelAt(0, 0).status == terrain::DerivativeStatus::Available, "real black hillshade is available");
  Near(black.PixelAt(0, 0).hillshade, 0.0, 0.0, "black hillshade retained");
  Check(std::isnan(black.PixelAt(0, 0).aspectDegrees), "flat aspect is undefined");
  LambdaSurface rasterGaps(rasterInfo, [&](Point const & p) {
    if (p.longitude() < 30.0 - rasterStep / 2.0)
      return terrain::Reading(terrain::ReadingStatus::NoTile, std::numeric_limits<double>::quiet_NaN());
    if (p.longitude() > 30.0 + 2.5 * rasterStep)
      return terrain::Reading(terrain::ReadingStatus::NoData, std::numeric_limits<double>::quiet_NaN());
    return HeightReading(0.0);
  });
  auto const gapRaster = terrain::Raster::Calculate(rasterGaps, Point(60.0, 30.0), 2, 4, 315.0, 45.0);
  Check(gapRaster.PixelAt(0, 0).status == terrain::DerivativeStatus::NoTile, "missing tile raster status");
  Check(gapRaster.PixelAt(0, 1).status == terrain::DerivativeStatus::Available, "valid pixel between gaps");
  Check(gapRaster.PixelAt(0, 2).status == terrain::DerivativeStatus::NoData, "void raster status");
  Check(std::isnan(gapRaster.PixelAt(0, 0).hillshade), "missing raster is not black");
  LambdaSurface seamRaster(rasterInfo, [](Point const & p) {
    return HeightReading((p.longitude() < 0.0 ? p.longitude() + 360.0 : p.longitude()) * 1000.0);
  });
  auto const seam = terrain::Raster::Calculate(seamRaster, Point(0.0, 180.0 - rasterStep), 2, 3, 270.0, 45.0);
  Near(seam.PointAt(0, 1).longitude(), -180.0, 1e-10, "raster crosses date line");
  for (int col = 0; col < 3; ++col)
    Near(seam.PixelAt(0, col).aspectDegrees, 270.0, 1e-4, "raster seam aspect is continuous");
  LambdaSurface polarRaster(rasterInfo, [](Point const & p) {
    if (std::abs(p.latitude()) >= 90.0) throw std::runtime_error("unexpected pole read");
    return HeightReading(0.0);
  });
  auto const pole = terrain::Raster::Calculate(polarRaster, Point(90.0, 0.0), 4, 2, 315.0, 45.0);
  Check(pole.PixelAt(0, 0).status == terrain::DerivativeStatus::UnsupportedGeometry, "pole pixel unsupported");
  Check(pole.PixelAt(1, 0).status == terrain::DerivativeStatus::UnsupportedGeometry, "pole halo unsupported");
  Check(pole.PixelAt(3, 0).status == terrain::DerivativeStatus::Available, "valid near-pole raster");
  ThrowsOutOfRange([&] { (void)raster.PixelAt(-1, 0); }, "raster negative row rejected");
  ThrowsOutOfRange([&] { (void)raster.PointAt(0, 12); }, "raster out-of-range column rejected");

  LambdaSurface rasterBounded(rasterInfo, [](Point const &) { return HeightReading(5.0); });
  Throws([&] { (void)terrain::Raster::Calculate(rasterBounded, zero, 257, 2, 0, 30); }, "raster size bounded");
  Throws([&] { (void)terrain::Raster::Calculate(rasterBounded, Point(-90, 0), 2, 1, 0, 30); }, "raster below pole rejected");
  Throws([&] { (void)terrain::Raster::Calculate(rasterBounded, zero, 1, 1, 0, 91); }, "raster illumination bounded");
  Check(rasterBounded.Reads() == 0, "invalid raster rejected before reads");
  auto const largest = terrain::Raster::Calculate(rasterBounded, zero, 256, 256, 315, 30);
  Check(rasterBounded.Reads() == 258 * 258, "largest raster bounded by halo");
  Near(largest.PixelAt(255, 255).slopeDegrees, 0.0, 0.0, "largest raster last pixel");
  std::stop_source rasterStop;
  LambdaSurface rasterCancelled(rasterInfo, [&](Point const &) {
    rasterStop.request_stop();
    return HeightReading(0.0);
  });
  ThrowsRuntimeError([&] { (void)terrain::Raster::Calculate(rasterCancelled, zero, 8, 8, 315, 30,
      rasterStop.get_token()); }, "raster cancellation aborts");
  Check(rasterCancelled.Reads() == 1, "raster cancellation checked after read");
  LambdaSurface rasterChanged(rasterInfo, [](Point const &) { return HeightReading(0.0); });
  rasterChanged.ChangeInfoAfterRead(terrain::SurfaceInfo("raster", "2", terrain::Datum::Egm2008,
      "fixture", rasterStep, rasterStep));
  ThrowsRuntimeError([&] { (void)terrain::Raster::Calculate(rasterChanged, zero, 2, 2, 315, 30); },
      "raster source change rejected");

  // Contour extraction preserves closed tile coordinates and downhill orientation.
  terrain::Grid const contourEast(60, 30, 61, 31, 2, 2, terrain::Datum::Egm96, {0, 100, 0, 100});
  auto const contour = terrain::ExtractContours(contourEast, 0, 1, 0, 1, 50, 1000);
  Check(contour.datum == terrain::Datum::Egm96, "contour datum retained");
  Check(contour.validCells == 1 && contour.missingCells == 0, "contour cell coverage");
  std::vector<terrain::ContourSegment> middleContours;
  for (auto const & segment : contour.segments)
    if (segment.elevationMeters == 50)
      middleContours.push_back(segment);
  Check(middleContours.size() == 2, "planar triangles generate two middle segments");
  for (auto const & segment : middleContours)
  {
    Near(segment.from.longitude, 30.5, 1e-12, "meridian contour start");
    Near(segment.to.longitude, 30.5, 1e-12, "meridian contour end");
    Check(segment.from.latitude > segment.to.latitude, "lower terrain on right");
    auto const mark = terrain::ContourHachureAt(segment, 0.5, 20.0);
    Check(mark.has_value(), "valid downhill hachure");
    Near(mark->from.latitude, mark->to.latitude, 1e-12, "hachure perpendicular to meridian");
    Check(mark->to.longitude < mark->from.longitude, "hachure points west downhill");
    Near(Distance(Point(mark->from.latitude, mark->from.longitude),
                  Point(mark->to.latitude, mark->to.longitude)), 20.0, 0.15, "hachure metric length");
    Check(!terrain::ContourHachureAt(segment, 0.0, 20.0), "exact vertex hachure omitted");
  }
  Check(middleContours[0].to == middleContours[1].from, "diagonal shared crossing exact");

  terrain::Grid const contourNorth(60, 30, 61, 31, 2, 2, terrain::Datum::Egm96, {100, 100, 0, 0});
  auto const northContours = terrain::ExtractContours(contourNorth, 0, 1, 0, 1, 50);
  for (auto const & segment : northContours.segments)
    if (segment.elevationMeters == 50)
    {
      Near(segment.from.latitude, 60.5, 1e-12, "parallel contour start");
      auto const mark = terrain::ContourHachureAt(segment, 0.5, 30.0);
      Check(mark.has_value() && mark->to.latitude < mark->from.latitude, "southward downhill mark");
      Near(mark->from.longitude, mark->to.longitude, 1e-12, "parallel normal");
    }

  terrain::Grid const negativeContours(60, 30, 61, 31, 2, 2, terrain::Datum::Egm96, {-105, 5, -105, 5});
  std::set<int> levels;
  for (auto const & segment : terrain::ExtractContours(negativeContours, 0, 1, 0, 1, 50).segments)
    levels.insert(segment.elevationMeters);
  Check(levels == std::set<int>{-100, -50, 0}, "negative contour levels");
  terrain::Grid const plateau(60, 30, 61, 31, 2, 2, terrain::Datum::Egm96, {50, 50, 50, 50});
  Check(terrain::ExtractContours(plateau, 0, 1, 0, 1, 10).segments.empty(), "flat plateau no contours");
  terrain::Grid const exactRidge(60, 30, 61, 31, 2, 3, terrain::Datum::Egm96, {0, 50, 0, 0, 50, 0});
  auto const exactRidgeContours = terrain::ExtractContours(exactRidge, 0, 1, 0, 2, 50);
  Check(exactRidgeContours.segments.size() == 1, "shared exact ridge deduplicated");
  Check(!exactRidgeContours.segments.front().hachureEligible, "ambiguous ridge no mark");
  Check(!terrain::ContourHachureAt(exactRidgeContours.segments.front(), 0.5, 10), "ambiguous mark omitted");

  terrain::Grid const missingContours(60, 30, 61, 31, 2, 3, terrain::Datum::Egm96,
      {0, 100, 200, terrain::Grid::kNoData, 100, 200});
  auto const missingContour = terrain::ExtractContours(missingContours, 0, 1, 0, 2, 50);
  Check(missingContour.validCells == 1 && missingContour.missingCells == 1, "void suppresses whole contour cell");
  Check(!missingContour.segments.empty(), "adjacent valid contour cell retained");
  for (auto const & segment : missingContour.segments)
    Check(segment.from.longitude >= 30.5 && segment.to.longitude >= 30.5, "no contour over void");

  terrain::Grid const saddle(60, 30, 61, 31, 2, 3, terrain::Datum::Egm96, {100, 0, 100, 0, 100, 0});
  auto const saddleAll = terrain::ExtractContours(saddle, 0, 1, 0, 2, 50);
  Check(saddleAll.segments == terrain::ExtractContours(saddle, 0, 1, 0, 2, 50).segments,
        "contours deterministic");
  auto const saddleLeft = terrain::ExtractContours(saddle, 0, 1, 0, 1, 50);
  auto const saddleRight = terrain::ExtractContours(saddle, 0, 1, 1, 2, 50);
  terrain::ContourPoint const shared{60.5, 30.5};
  auto onShared = [&](terrain::ContourSegment const & segment) {
    return segment.elevationMeters == 50 && (segment.from == shared || segment.to == shared);
  };
  Check(std::any_of(saddleLeft.segments.begin(), saddleLeft.segments.end(), onShared), "left window exact seam");
  Check(std::any_of(saddleRight.segments.begin(), saddleRight.segments.end(), onShared), "right window exact seam");

  terrain::Grid const contourDateLine(0, 179, 1, 180, 2, 2, terrain::Datum::Egm96, {100, 100, 0, 0});
  auto const seamContours = terrain::ExtractContours(contourDateLine, 0, 1, 0, 1, 50);
  Check(std::any_of(seamContours.segments.begin(), seamContours.segments.end(), [](auto const & segment) {
    return segment.from.longitude == 180.0 || segment.to.longitude == 180.0;
  }), "positive contour date line preserved");
  Check(!terrain::ContourHachureAt({50, {0, 179.99999}, {1, 179.99999}, true}, 0.5, 100),
        "hachure crossing projection seam omitted");

  // A floating-point provider can implement the same regular-node contract.
  class FractionalGrid final : public terrain::IRegularNodeGrid
  {
  public:
    terrain::Datum GetDatum() const override { return terrain::Datum::Egm2008; }
    std::size_t Rows() const override { return 2; }
    std::size_t Columns() const override { return 2; }
    double LatitudeAt(std::size_t row) const override { return 1.0 - static_cast<double>(row); }
    double LongitudeAt(std::size_t col) const override { return static_cast<double>(col); }
    double HeightAt(std::size_t, std::size_t col) const override { return col == 0 ? 0.5 : 1.5; }
  };
  FractionalGrid const fractionalGrid;
  auto const fractionalContours = terrain::ExtractContours(fractionalGrid, 0, 1, 0, 1, 1);
  Check(fractionalContours.datum == terrain::Datum::Egm2008, "fractional grid retains datum");
  Check(fractionalContours.segments.size() == 2, "fractional elevations not rounded to integers");
  Near(fractionalContours.segments.front().from.longitude, 0.5, 0.0, "fractional contour interpolation");

  Throws([&] { (void)terrain::ExtractContours(contourEast, 0, 1, 0, 1, 1, 1); }, "contour segment budget");
  Throws([&] { (void)terrain::ExtractContours(contourEast, 0, 2, 0, 1, 1); }, "contour cell bounds");
  Throws([&] { (void)terrain::ExtractContours(contourEast, 0, 1, 0, 1, 0); }, "contour interval validated");
  std::stop_source contourStop;
  contourStop.request_stop();
  ThrowsRuntimeError([&] { (void)terrain::ExtractContours(contourEast, 0, 1, 0, 1, 50, 1000,
      contourStop.get_token()); }, "contour cancellation aborts");

  // Exact contour stitching is distinct from the map generator's epsilon merge.
  terrain::Grid const stitchGrid(60,30,61,31,3,3,terrain::Datum::Egm96,
      {0,50,100,0,50,100,0,50,100});
  auto topWindow=terrain::ExtractContours(stitchGrid,0,1,0,2,25);
  auto bottomWindow=terrain::ExtractContours(stitchGrid,1,2,0,2,25);
  topWindow.segments.insert(topWindow.segments.end(),bottomWindow.segments.begin(),bottomWindow.segments.end());
  auto const stitched=terrain::StitchContours(topWindow.segments);
  auto const line25=std::find_if(stitched.begin(),stitched.end(),[](auto const & p){return p.elevationMeters==25;});
  Check(line25!=stitched.end(),"stitched contour level present");
  Check(line25->steps.size()==4 && !line25->closed,"adjacent windows form four-step path");
  Check(line25->steps.front().From()==terrain::ContourPoint{60,30.25},"stitched start");
  Check(line25->steps.back().To()==terrain::ContourPoint{61,30.25},"stitched end");
  std::reverse(topWindow.segments.begin(),topWindow.segments.end());
  Check(stitched==terrain::StitchContours(topWindow.segments),"stitch independent of input order");
  using CP=terrain::ContourPoint;
  using CS=terrain::ContourSegment;
  CP const ca{0,0},cb{0,.01},cc{.01,.01},cd{.01,0};
  std::vector<CS> const ringSegments{{50,ca,cb,true},{50,cb,cc,true},{50,cc,cd,true},
      {50,cd,ca,true},{100,ca,cb,true}};
  auto const rings=terrain::StitchContours(ringSegments);
  Check(rings.size()==2,"distinct elevation levels never merge");
  auto const closedRing=std::find_if(rings.begin(),rings.end(),[](auto const & p){return p.elevationMeters==50;});
  auto const openLine=std::find_if(rings.begin(),rings.end(),[](auto const & p){return p.elevationMeters==100;});
  Check(closedRing!=rings.end() && closedRing->closed && closedRing->steps.size()==4,"closed contour ring");
  Check(openLine!=rings.end() && !openLine->closed && openLine->steps.size()==1,"independent open contour");
  std::vector<CS> const branch{{50,ca,cb,true},{50,cb,{0,.02},true},{50,cb,cc,true},
      {50,{0,.0200001},{0,.03},true}};
  auto const branches=terrain::StitchContours(branch);
  Check(branches.size()==4,"branch and tiny gap remain separate");
  for(auto const & p:branches)
    Check(p.steps.size()==1 && !p.closed,"no guessed branch connection");
  std::vector<CS> const same{{50,ca,cb,true},{50,ca,cb,true}};
  auto const samePaths=terrain::StitchContours(same);
  Check(samePaths.size()==1 && samePaths[0].steps[0].segment.hachureEligible,"same edge deduplicated");
  std::vector<CS> const opposite{{50,ca,cb,true},{50,cb,ca,true}};
  auto const oppositePaths=terrain::StitchContours(opposite);
  Check(!oppositePaths[0].steps[0].segment.hachureEligible,"conflicting downhill direction disabled");
  auto const oppositeMarks=terrain::PlaceContourMarks(oppositePaths,50,500,500,10);
  Check(oppositeMarks.labels.size()==2 && oppositeMarks.hachures.empty(),"ambiguous edge labels only");
  std::vector<CS> const reversed{{50,cb,ca,true}};
  auto const reversedPaths=terrain::StitchContours(reversed);
  Check(!reversedPaths[0].steps[0].forward,"original direction retained");
  auto const reverseMarks=terrain::PlaceContourMarks(reversedPaths,50,500,300,10);
  Check(reverseMarks.labels.size()==2 && reverseMarks.hachures.size()==3,"metric candidate counts");
  for(auto const & h:reverseMarks.hachures)
  {
    Check(h.to.latitude>h.from.latitude,"reverse path mark still downhill");
    Near(h.from.longitude,h.to.longitude,1e-12,"reverse path normal");
  }
  Near(reverseMarks.labels[0].tangentDegrees,90,1e-10,"label true-north tangent");
  Check(terrain::PlaceContourMarks(reversedPaths,100,500,300,10).labels.empty(),"only major levels labelled");
  std::vector<CS> const wholeLine{{50,ca,cb,true}};
  std::vector<CS> const splitLine{{50,ca,{0,.004},true},{50,{0,.004},cb,true}};
  auto const wholeMarks=terrain::PlaceContourMarks(terrain::StitchContours(wholeLine),50,500,300,10);
  auto const splitMarks=terrain::PlaceContourMarks(terrain::StitchContours(splitLine),50,500,300,10);
  Check(wholeMarks.hachures.size()==splitMarks.hachures.size(),"marks independent of subdivision");
  for(std::size_t i=0;i<wholeMarks.hachures.size();++i)
    Near(wholeMarks.hachures[i].from.longitude,splitMarks.hachures[i].from.longitude,1e-12,
         "metric mark location independent of subdivision");
  std::vector<CS> const dateSeam{{50,{0,179.9},{0,180},true},{50,{0,-180},{0,-179.9},true}};
  Check(terrain::StitchContours(dateSeam).size()==2,"projection seams separate");
  std::vector<CS> const badSeam{{50,{0,179.9},{0,-179.9},true}};
  Throws([&]{(void)terrain::StitchContours(badSeam);},"world-spanning contour rejected");
  Throws([&]{(void)terrain::PlaceContourMarks(reversedPaths,50,1,1,10,2);},"mark budget enforced");
  auto disconnected=reversedPaths;
  disconnected[0].steps.push_back({{50,{2,2},{2,3},true},true});
  Throws([&]{(void)terrain::PlaceContourMarks(disconnected,50,500,500,10);},"disconnected path rejected");
  ThrowsRuntimeError([&]{(void)terrain::StitchContours(reversed,contourStop.get_token());},"stitch cancellation");
  ThrowsRuntimeError([&]{(void)terrain::PlaceContourMarks(reversedPaths,50,500,500,10,20,contourStop.get_token());},"mark cancellation");
  terrain::Grid const wideContour(0,-180,1,180,2,2,terrain::Datum::Egm96,{0,100,0,100});
  Throws([&]{(void)terrain::ExtractContours(wideContour,0,1,0,1,50);},"wide contour cell rejected");

  // Canonical UInt16 DEM payload: shared Java/C++ golden vectors.
  using terrain::HeightPayload;
  bool codesRoundTrip = true;
  for (std::uint32_t code = 0; code < 65535; ++code)
    if (terrain::QuantizeHeight(terrain::DecodeHeight(static_cast<std::uint16_t>(code))) != code)
      codesRoundTrip = false;
  Check(codesRoundTrip,"all 65535 available height codes round trip");
  Near(terrain::DecodeHeight(0),-1000,0,"minimum encoded height");
  Near(terrain::DecodeHeight(65534),12106.8,0,"maximum encoded height");
  Check(terrain::QuantizeHeight(0)==5000,"real zero encoded");
  Check(terrain::QuantizeHeight(std::numeric_limits<double>::quiet_NaN())==65535,"missing sentinel encoded");
  Check(std::isnan(terrain::DecodeHeight(65535)),"missing sentinel decoded");
  Throws([]{(void)terrain::QuantizeHeight(-1000.001);},"height below range");
  Throws([]{(void)terrain::QuantizeHeight(12106.801);},"height above range");
  Throws([]{(void)terrain::QuantizeHeight(std::numeric_limits<double>::infinity());},"infinite height rejected");
  Near(terrain::DecodeHeight(terrain::QuantizeHeight(-430.23)),-430.2,1e-10,"fractional height quantization");
  bool errorBound=true;
  for (int i=0;i<100000;++i)
  {
    double const z=-1000.0+13106.8*(static_cast<double>(i)/99999.0);
    if(std::abs(z-terrain::DecodeHeight(terrain::QuantizeHeight(z)))>0.10000000001)
      errorBound=false;
  }
  Check(errorBound,"quantization error at most 0.1 m over full range");

  std::vector<std::uint16_t> const heightCodes{5000,65535,0,65534,1,1,0,65535};
  std::vector<std::uint8_t> const rawPayload{0x13,0x88,0xff,0xff,0,0,0xff,0xfe,
      0,1,0,1,0,0,0xff,0xff};
  std::vector<std::uint8_t> const deltaPayload{0x13,0x88,0xec,0x77,0,1,0xff,0xfe,
      0,1,0,0,0xff,0xff,0xff,0xff};
  Check(terrain::PackHeightPayload(heightCodes,2,4,HeightPayload::Raw)==rawPayload,"raw big-endian golden bytes");
  Check(terrain::PackHeightPayload(heightCodes,2,4,HeightPayload::RowDelta)==deltaPayload,"modular row delta golden bytes");
  Check(terrain::UnpackHeightPayload(rawPayload,2,4,HeightPayload::Raw)==heightCodes,"raw golden codes");
  Check(terrain::UnpackHeightPayload(deltaPayload,2,4,HeightPayload::RowDelta)==heightCodes,"delta golden codes");
  std::vector<std::uint16_t> fullCodes(128*128);
  for(std::size_t i=0;i<fullCodes.size();++i)
    fullCodes[i]=static_cast<std::uint16_t>((i*7919u)&65535u);
  auto const fullDelta=terrain::PackHeightPayload(fullCodes,128,128,HeightPayload::RowDelta);
  Check(fullDelta.size()==32768,"height payload bounded");
  Check(terrain::UnpackHeightPayload(fullDelta,128,128,HeightPayload::RowDelta)==fullCodes,"full block round trip");
  Throws([&]{(void)terrain::PackHeightPayload(heightCodes,0,4,HeightPayload::Raw);},"zero dimensions rejected");
  Throws([&]{(void)terrain::PackHeightPayload(heightCodes,129,4,HeightPayload::Raw);},"oversized dimensions rejected");
  Throws([&]{(void)terrain::PackHeightPayload(heightCodes,2,3,HeightPayload::Raw);},"wrong code count rejected");
  Throws([&]{(void)terrain::UnpackHeightPayload(rawPayload,2,3,HeightPayload::Raw);},"extra payload rejected");
  Throws([&]{(void)terrain::UnpackHeightPayload(rawPayload,3,4,HeightPayload::Raw);},"truncated payload rejected");
  Throws([&]{(void)terrain::PackHeightPayload(heightCodes,2,4,static_cast<HeightPayload>(9));},"unknown payload rejected");
  ThrowsRuntimeError([&]{(void)terrain::UnpackHeightPayload(rawPayload,2,4,HeightPayload::Raw,
      contourStop.get_token());},"height payload cancellation");
  std::cout << "ExploreSense height codec exhaustive round trips: 65535, quantization probes: 100000\n";

  // EGB1 framing: use the same fixed zlib stream in Java and C++.
  std::vector<std::uint8_t> const goldenCompressed{1,0x78,0x9c,0x13,0xee,0x78,0x53,0xce,0xc0,
      0xf8,0xff,0x1f,0x03,0x23,0x03,0xc3,0x7f,0x20,0x10,0x1e,0xe5,0x8f,0xf2,
      0x47,0xf9,0x23,0x86,0x0f,0x00,0x0f,0x75,0xfe,0x50};
  std::vector<std::uint16_t> repeatedCodes;
  for (int i=0;i<64;++i)
    repeatedCodes.insert(repeatedCodes.end(),heightCodes.begin(),heightCodes.end());
  Check(terrain::DecompressHeightBlock(goldenCompressed,128,4)==repeatedCodes,
        "cross-language zlib golden stream");
  auto const compressedBlock=terrain::CompressHeightBlock(repeatedCodes,128,4);
  Check(compressedBlock.front()==1 && compressedBlock.size()<1025,"smooth block compressed");
  Check(terrain::DecompressHeightBlock(compressedBlock,128,4)==repeatedCodes,"compressed block round trip");
  auto const rawBlock=terrain::CompressHeightBlock(heightCodes,2,4);
  std::vector<std::uint8_t> expectedRaw{0};
  expectedRaw.insert(expectedRaw.end(),rawPayload.begin(),rawPayload.end());
  Check(rawBlock==expectedRaw,"small block raw fallback matches Java");
  Check(terrain::DecompressHeightBlock(rawBlock,2,4)==heightCodes,"raw framed block round trip");
  std::vector<std::uint16_t> const singleton{65535};
  Check(terrain::CompressHeightBlock(singleton,1,1)==std::vector<std::uint8_t>{0,255,255},
        "singleton raw missing code");
  std::vector<std::uint16_t> noise(128*128);
  std::uint32_t prng=12;
  for(auto & v:noise)
  {
    prng^=prng<<13;prng^=prng>>17;prng^=prng<<5;
    v=static_cast<std::uint16_t>(prng);
  }
  auto const noiseBlock=terrain::CompressHeightBlock(noise,128,128);
  Check(noiseBlock.size()==32769 && noiseBlock.front()==0,"incompressible block raw fallback");
  Check(terrain::DecompressHeightBlock(noiseBlock,128,128)==noise,"incompressible block round trip");

  auto truncatedBlock=goldenCompressed;
  truncatedBlock.pop_back();
  ThrowsRuntimeError([&]{(void)terrain::DecompressHeightBlock(truncatedBlock,128,4);},"truncated zlib rejected");
  auto trailingBlock=goldenCompressed;
  trailingBlock.push_back(0);
  ThrowsRuntimeError([&]{(void)terrain::DecompressHeightBlock(trailingBlock,128,4);},"trailing zlib rejected");
  auto concatenated=goldenCompressed;
  concatenated.insert(concatenated.end(),goldenCompressed.begin()+1,goldenCompressed.end());
  ThrowsRuntimeError([&]{(void)terrain::DecompressHeightBlock(concatenated,128,4);},"second zlib stream rejected");
  auto corruptBlock=goldenCompressed;
  corruptBlock.back()^=1;
  ThrowsRuntimeError([&]{(void)terrain::DecompressHeightBlock(corruptBlock,128,4);},"zlib checksum rejected");
  ThrowsRuntimeError([&]{(void)terrain::DecompressHeightBlock(goldenCompressed,64,4);},"expanded overrun rejected");
  ThrowsRuntimeError([&]{(void)terrain::DecompressHeightBlock(goldenCompressed,128,5);},"short expanded data rejected");
  std::vector<std::uint8_t> const unknownBlock{2,0};
  ThrowsRuntimeError([&]{(void)terrain::DecompressHeightBlock(unknownBlock,1,1);},"unknown block framing");
  std::vector<std::uint8_t> const shortRaw{0,0};
  ThrowsRuntimeError([&]{(void)terrain::DecompressHeightBlock(shortRaw,1,1);},"short raw frame rejected");
  Throws([&]{(void)terrain::CompressHeightBlock(heightCodes,129,1);},"compression dimensions bounded");
  Throws([&]{(void)terrain::DecompressHeightBlock(goldenCompressed,0,1);},"decompression dimensions bounded");
  ThrowsRuntimeError([&]{(void)terrain::CompressHeightBlock(repeatedCodes,128,4,contourStop.get_token());},
      "compression cancellation");
  ThrowsRuntimeError([&]{(void)terrain::DecompressHeightBlock(goldenCompressed,128,4,contourStop.get_token());},
      "decompression cancellation");

  // SHA-256 independent known answers, including the two-block padding case.
  Check(DigestMatches({}, "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        "SHA-256 empty input");
  std::vector<std::uint8_t> const abc{'a','b','c'};
  Check(DigestMatches(abc, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"),
        "SHA-256 abc");
  std::string const boundary="abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq";
  std::vector<std::uint8_t> const boundaryBytes(boundary.begin(),boundary.end());
  Check(DigestMatches(boundaryBytes, "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1"),
        "SHA-256 56-byte padding");
  std::vector<std::uint8_t> pattern(32768);
  for(std::size_t i=0;i<pattern.size();++i) pattern[i]=static_cast<std::uint8_t>(i);
  Check(DigestMatches(pattern, "e11360251d1173650cdcd20f111d8f1ca2e412f572e8b36a4dc067121c1799b8"),
        "SHA-256 32 KiB independent fixture");

  // Fixed EGB1 file made using independent SHA-256 and big-endian packing.
  auto const goldenFile=HexBytes(
      "454742310000000200000004f954fafd8b0b38d7f6ee1cfd8c578432cc8d18623fc0e3a44525a871e9f0c5e1"
      "00000011b184e7ffe80118c3bbcd78e563ddfdaa43e766107c5416d011ea73b8d605072a"
      "001388ffff0000fffe000100010000ffff");
  auto fixtureReader=std::make_shared<MemoryHeightReader>(goldenFile);
  terrain::HeightBlockFile const fixture(fixtureReader);
  Check(fixture.Rows()==2 && fixture.Columns()==4,"EGB1 dimensions");
  Check(fixture.BlockRows()==1 && fixture.BlockColumns()==1,"EGB1 block dimensions");
  Check(fixtureReader->Reads()==2,"EGB1 opens header and index only");
  Check(fixture.ReadBlock(0,0)==heightCodes,"EGB1 independent golden fixture decoded");
  Check(fixtureReader->Reads()==3,"EGB1 random block read");
  Check(terrain::HeightBlockFile::MaximumBytes(2,4)==goldenFile.size(),"EGB1 maximum raw size");
  Check(BuildEgbFixture(2,4,{rawBlock})==goldenFile,"EGB1 byte layout compatible");
  fixture.VerifyAll();
  ThrowsOutOfRange([&]{(void)fixture.ReadBlock(1,0);},"EGB1 block index bounded");
  ThrowsRuntimeError([&]{fixture.VerifyAll(contourStop.get_token());},"EGB1 verify cancellation");
  fixtureReader->Flip(goldenFile.size()-1);
  ThrowsRuntimeError([&]{(void)fixture.ReadBlock(0,0);},"EGB1 changed block checksum rejected");
  auto prefixFile=std::vector<std::uint8_t>(23,0xab);
  prefixFile.insert(prefixFile.end(),goldenFile.begin(),goldenFile.end());
  auto const prefixReader=std::make_shared<MemoryHeightReader>(prefixFile);
  terrain::HeightBlockFile const embedded(prefixReader,23);
  Check(embedded.ReadBlock(0,0)==heightCodes,"EGB1 outer record offset supported");
  ThrowsRuntimeError([&]{terrain::HeightBlockFile invalid(prefixReader,24);},"wrong EGB1 base rejected");
  ThrowsRuntimeError([&]{terrain::HeightBlockFile invalid(prefixReader,std::numeric_limits<std::uint64_t>::max());},
      "overflowing EGB1 base rejected");
  auto const badIndex=std::make_shared<MemoryHeightReader>(goldenFile);
  badIndex->Flip(44);
  ThrowsRuntimeError([&]{terrain::HeightBlockFile invalid(badIndex);},"EGB1 corrupt index rejected at open");
  auto const shortFile=std::make_shared<MemoryHeightReader>(goldenFile);
  shortFile->Truncate();
  ThrowsRuntimeError([&]{terrain::HeightBlockFile invalid(shortFile);},"truncated EGB1 file rejected");
  auto extendedFile=goldenFile;
  extendedFile.push_back(0);
  ThrowsRuntimeError([&]{terrain::HeightBlockFile invalid(std::make_shared<MemoryHeightReader>(extendedFile));},
      "EGB1 trailing bytes rejected");
  auto const tooLongEntry=BuildEgbFixture(1,129,{std::vector<std::uint8_t>(258,0),{0,0,0}});
  ThrowsRuntimeError([&]{terrain::HeightBlockFile invalid(std::make_shared<MemoryHeightReader>(tooLongEntry));},
      "EGB1 rehashed oversized entry rejected");
  auto const tooShortEntry=BuildEgbFixture(1,1,{{0}});
  ThrowsRuntimeError([&]{terrain::HeightBlockFile invalid(std::make_shared<MemoryHeightReader>(tooShortEntry));},
      "EGB1 rehashed short entry rejected");
  auto const badFramingFile=BuildEgbFixture(1,1,{{2,0,0}});
  terrain::HeightBlockFile const badFraming(std::make_shared<MemoryHeightReader>(badFramingFile));
  ThrowsRuntimeError([&]{(void)badFraming.ReadBlock(0,0);},"valid hash does not bypass decoder validation");

  std::vector<std::uint16_t> const firstBlock(128,5000), edgeBlock{65535};
  auto multiFile=BuildEgbFixture(1,129,{terrain::CompressHeightBlock(firstBlock,1,128),
      terrain::CompressHeightBlock(edgeBlock,1,1)});
  auto multiReader=std::make_shared<MemoryHeightReader>(multiFile);
  terrain::HeightBlockFile const multi(multiReader);
  Check(multi.BlockRows()==1 && multi.BlockColumns()==2,"partial rectangular EGB1 edge block");
  Check(multi.ReadBlock(0,1)==edgeBlock,"partial block read first");
  Check(multi.ReadBlock(0,0)==firstBlock,"full block read second");
  multiReader->Flip(multiFile.size()-1);
  Check(multi.ReadBlock(0,0)==firstBlock,"corrupt adjacent block does not poison valid block");
  ThrowsRuntimeError([&]{multi.VerifyAll();},"full EGB1 verify finds corrupt edge block");
  auto resizeReader=std::make_shared<MemoryHeightReader>(goldenFile);
  terrain::HeightBlockFile const changedSize(resizeReader);
  resizeReader->Truncate();
  ThrowsRuntimeError([&]{(void)changedSize.ReadBlock(0,0);},"EGB1 changed size rejected");

  // Stage writer matches existing Java EGB1 bytes for the raw golden file.
  CodeGrid goldenGrid(2, 4, terrain::Datum::Egm2008, [&](std::size_t row, std::size_t col) {
    return terrain::DecodeHeight(heightCodes.at(row * 4 + col));
  });
  NativeMemoryWriter stageWriter;
  terrain::StageAdapter stage(stageWriter);
  auto const writtenHash = terrain::WriteHeightBlockFile(stage, goldenGrid);
  Check(stageWriter.bytes == goldenFile, "native stage exactly matches independent EGB1 bytes");
  Check(stageWriter.flushed && goldenGrid.reads == 8, "one pass over stage samples and flush");
  auto const adaptedReader = std::make_shared<terrain::ReaderAdapter<NativeMemoryReader>>(
      std::make_unique<NativeMemoryReader>(stageWriter.bytes));
  terrain::HeightBlockFile const adaptedFile(adaptedReader);
  Check(adaptedFile.IndexHash() == writtenHash, "written hash matches reopened index");
  Check(adaptedFile.ReadBlock(0,0) == heightCodes, "native reader adapter round trip");
  std::array<std::uint8_t, 4> smallRead{};
  ThrowsRuntimeError([&] { adaptedReader->Read(adaptedReader->Size() - 1, smallRead); },
      "adapter rejects short read before upstream Reader");
  ThrowsRuntimeError([&] { stage.Write(stage.Size() + 1, smallRead); }, "adapter rejects sparse write");
  Throws([&] { (void)terrain::WriteHeightBlockFile(stage, goldenGrid); }, "writer rejects existing file");
  NativeMemoryWriter prefixWriter(std::vector<std::uint8_t>(23, 0xab));
  terrain::StageAdapter prefixStage(prefixWriter);
  Check(terrain::WriteHeightBlockFile(prefixStage, goldenGrid, 23) == writtenHash,
      "stage append hash independent of prefix");
  Check(prefixWriter.bytes == prefixFile, "outer record prefix preserved");

  CodeGrid wrongDatum(2, 4, terrain::Datum::Egm96, [](auto,auto) { return 0.0; });
  NativeMemoryWriter refusedWriter;
  terrain::StageAdapter refusedStage(refusedWriter);
  Throws([&] { (void)terrain::WriteHeightBlockFile(refusedStage, wrongDatum); }, "EGM96 rejected for EGM2008 writer");
  Check(refusedWriter.bytes.empty() && wrongDatum.reads == 0, "wrong datum rejected before writing");
  ThrowsRuntimeError([&] { (void)terrain::WriteHeightBlockFile(refusedStage, goldenGrid, 0,
      contourStop.get_token()); }, "pre-cancelled stage rejected");
  Check(refusedWriter.bytes.empty(), "pre-cancelled write leaves stage empty");
  CodeGrid badGrid(2,4,terrain::Datum::Egm2008,[](auto,auto) {
    return std::numeric_limits<double>::infinity();
  });
  Throws([&] { (void)terrain::WriteHeightBlockFile(refusedStage, badGrid); }, "invalid height aborts write");
  Check(!refusedWriter.flushed && refusedWriter.bytes.front() == 0, "failed stage never finalized");
  NativeMemoryWriter brokenWriter;
  terrain::StageAdapter brokenStage(brokenWriter);
  brokenWriter.failAt = 1;
  ThrowsRuntimeError([&] { (void)terrain::WriteHeightBlockFile(brokenStage, goldenGrid); }, "stage write failure propagates");
  Check(!brokenWriter.flushed && brokenWriter.bytes.front() == 0, "failed payload remains unfinished");
  NativeMemoryWriter flushWriter;
  terrain::StageAdapter flushStage(flushWriter);
  flushWriter.failFlush = true;
  ThrowsRuntimeError([&] { (void)terrain::WriteHeightBlockFile(flushStage, goldenGrid); }, "flush failure propagates");

  std::stop_source writeStop;
  CodeGrid cancelledGrid(129,129,terrain::Datum::Egm2008,[&](auto row,auto col) {
    if (row == 0 && col == 0) writeStop.request_stop();
    return 0.0;
  });
  NativeMemoryWriter cancelledWriter;
  terrain::StageAdapter cancelledStage(cancelledWriter);
  ThrowsRuntimeError([&] { (void)terrain::WriteHeightBlockFile(cancelledStage, cancelledGrid, 0,
      writeStop.get_token()); }, "mid-stage cancellation");
  Check(cancelledGrid.reads <= 128 && !cancelledWriter.flushed && cancelledWriter.bytes.front() == 0,
      "cancelled writer bounded to one row and unfinished");

  CodeGrid rectangularGrid(129,257,terrain::Datum::Egm2008,[](std::size_t row,std::size_t col) {
    return row == 128 && col == 256 ? std::numeric_limits<double>::quiet_NaN() :
      static_cast<double>(row) + static_cast<double>(col) / 5.0;
  });
  NativeMemoryWriter rectangularWriter;
  terrain::StageAdapter rectangularStage(rectangularWriter);
  (void)terrain::WriteHeightBlockFile(rectangularStage,rectangularGrid);
  Check(rectangularGrid.reads == 129 * 257, "streaming writer reads each sample exactly once");
  Check(rectangularWriter.largestWrite <= 32769, "streaming writer bounded block/index write");
  Check(rectangularWriter.bytes.size() <= terrain::HeightBlockFile::MaximumBytes(129,257),
      "stage respects maximum size");
  auto rectangularReader = std::make_shared<MemoryHeightReader>(rectangularWriter.bytes);
  auto rectangularFile = std::make_shared<terrain::HeightBlockFile>(rectangularReader);
  Check(rectangularFile->BlockRows() == 2 && rectangularFile->BlockColumns() == 3,
      "rectangular stage partial edges");
  rectangularFile->VerifyAll();

  // LRU budget and stable file identity, including weak ownership.
  terrain::HeightBlockCache cache(65536,2);
  auto const before = rectangularReader->Reads();
  Near(cache.HeightAt(rectangularFile,0,0),0,0,"cache first sample");
  Near(cache.HeightAt(rectangularFile,10,20),14,1e-10,"cache shared block");
  Check(rectangularReader->Reads() == before + 1 && cache.SampleBytes() == 32768,
      "cache hit avoids repeat reading");
  Near(cache.HeightAt(rectangularFile,0,128),25.6,1e-10,"cache second block");
  Check(cache.EntryCount() == 2 && cache.SampleBytes() == 65536,"cache exact full budget");
  (void)cache.HeightAt(rectangularFile,0,0); // touch A, B now oldest.
  Check(std::isnan(cache.HeightAt(rectangularFile,128,256)),"partial missing edge cached");
  Check(cache.EntryCount() == 2 && cache.SampleBytes() == 32770,"entry bound evicts oldest");
  auto const beforeHit = rectangularReader->Reads();
  (void)cache.HeightAt(rectangularFile,0,0);
  Check(rectangularReader->Reads() == beforeHit,"recently used block retained");
  (void)cache.HeightAt(rectangularFile,0,128);
  Check(rectangularReader->Reads() == beforeHit + 1,"evicted block reloaded");
  Check(cache.SampleBytes() <= 65536 && cache.EntryCount() <= 2,"cache stays bounded");
  terrain::HeightBlockCache tinyCache(2,2);
  (void)tinyCache.HeightAt(rectangularFile,0,0);
  Check(tinyCache.EntryCount() == 0,"block above budget is not retained");
  (void)tinyCache.HeightAt(rectangularFile,128,256);
  Check(tinyCache.SampleBytes() == 2,"edge block uses actual sample bytes");
  terrain::HeightBlockCache disabled(0);
  (void)disabled.HeightAt(rectangularFile,0,0);
  Check(disabled.SampleBytes() == 0 && disabled.EntryCount() == 0,"disabled cache");
  ThrowsOutOfRange([&] { (void)cache.HeightAt(rectangularFile,129,0); },"cache sample bounds");
  ThrowsRuntimeError([&] { (void)cache.HeightAt(rectangularFile,0,128,contourStop.get_token()); },
      "cache hit honors cancellation");
  cache.Clear();
  Check(cache.SampleBytes() == 0 && cache.EntryCount() == 0,"cache clear");
  Throws([] { terrain::HeightBlockCache invalid(terrain::HeightBlockCache::kMaxSampleBytes+1); },
      "cache budget upper bound");

  auto immutableReader = std::make_shared<MemoryHeightReader>(goldenFile);
  auto immutableFile = std::make_shared<terrain::HeightBlockFile>(immutableReader);
  Near(cache.HeightAt(immutableFile,0,0),0,0,"first record value");
  auto replacedReader = std::make_shared<MemoryHeightReader>(BuildEgbFixture(2,4,
      {terrain::CompressHeightBlock(std::vector<std::uint16_t>(8,5050),2,4)}));
  auto replacedFile = std::make_shared<terrain::HeightBlockFile>(replacedReader);
  Near(cache.HeightAt(replacedFile,0,0),10,0,"new opened record cannot hit old cache");
  // Aliasing shared_ptr instances can share ownership but identify two
  // distinct immutable records; the cache must distinguish them.
  using FilePair = std::pair<terrain::HeightBlockFile, terrain::HeightBlockFile>;
  auto pair = std::make_shared<FilePair>(*immutableFile, *replacedFile);
  std::shared_ptr<terrain::HeightBlockFile const> aliasA(pair, &pair->first);
  std::shared_ptr<terrain::HeightBlockFile const> aliasB(pair, &pair->second);
  Near(cache.HeightAt(aliasA,0,0),0,0,"cache alias first record");
  Near(cache.HeightAt(aliasB,0,0),10,0,"cache alias second record");
  std::weak_ptr<terrain::HeightBlockFile> weakFile = replacedFile;
  replacedFile.reset();
  Check(weakFile.expired(),"cached samples do not pin record handles");
  auto damagedReader = std::make_shared<MemoryHeightReader>(goldenFile);
  auto damagedFile = std::make_shared<terrain::HeightBlockFile>(damagedReader);
  damagedReader->Flip(goldenFile.size()-1);
  auto const entriesBeforeFailure = cache.EntryCount();
  ThrowsRuntimeError([&] { (void)cache.HeightAt(damagedFile,0,0); },"cache rejects corrupt input");
  Check(cache.EntryCount() == entriesBeforeFailure,"failed read never inserted");

  using terrain::CopernicusManifest;
  using terrain::CopernicusProduct;
  using terrain::CopernicusLayout;
  using terrain::TileKey;
  // Independent Java-compatible manifest including NUL and surrogate pair.
  auto const manifestBytes = HexBytes(
      "45534434000b43524f505045445f434f470005474c4f3930000832303236c080c3a9000745474d32303038"
      "000dc2a92044454d20eda0bdedb7ba0000000000989680171c8cf6c34fabaa36d44159c03b84b91f81d9b1b8867d0a8aa169fa897c5bc8");
  auto const manifest = CopernicusManifest::Create(CopernicusProduct::Glo90,
      CopernicusLayout::CroppedCog, std::u16string{u'2',u'0',u'2',u'6',0,u'\u00e9'},
      u"\u00a9 DEM \U0001f5fa", 10000000);
  Check(manifest.Bytes() == manifestBytes, "ESD4 matches independent modified UTF fixture");
  auto const parsedManifest = CopernicusManifest::Parse(manifestBytes);
  Check(parsedManifest.Release() == manifest.Release() && parsedManifest.Attribution() == manifest.Attribution(),
      "ESD4 Unicode round trip");
  Check(parsedManifest.Binding() == manifest.Binding() && parsedManifest.Budget() == 10000000,
      "ESD4 original binding and budget");
  Check(parsedManifest.Product() == CopernicusProduct::Glo90 &&
      parsedManifest.Layout() == CopernicusLayout::CroppedCog, "ESD4 product and layout");
  MemoryHeightReader manifestReader(manifestBytes);
  Check(CopernicusManifest::Read(manifestReader).Bytes() == manifestBytes, "ESD4 positional reader");
  ThrowsRuntimeError([&] { (void)CopernicusManifest::Read(manifestReader,contourStop.get_token()); },
      "manifest read cancellation");
  auto corruptManifest = manifestBytes;
  corruptManifest.back() ^= 1;
  ThrowsRuntimeError([&] { (void)CopernicusManifest::Parse(corruptManifest); }, "manifest digest mismatch");
  auto rehashManifest = [](std::vector<std::uint8_t> bytes) {
    bytes.resize(bytes.size()-32);
    auto const digest=terrain::Sha256(bytes);
    bytes.insert(bytes.end(),digest.begin(),digest.end());
    return bytes;
  };
  auto badUtf = manifestBytes;
  badUtf[30] = 0xff;
  ThrowsRuntimeError([&] { (void)CopernicusManifest::Parse(rehashManifest(badUtf)); }, "malformed modified UTF rejected");
  auto legacyManifest = manifestBytes;
  legacyManifest[3] = 0x33;
  ThrowsRuntimeError([&] { (void)CopernicusManifest::Parse(rehashManifest(legacyManifest)); }, "legacy manifest not misread");
  Throws([] { (void)CopernicusManifest::Create(CopernicusProduct::Glo90,CopernicusLayout::ClosedDged,
      u" ",u"fixture",10000000); }, "blank release rejected");
  Throws([] { (void)CopernicusManifest::Create(CopernicusProduct::Glo90,CopernicusLayout::ClosedDged,
      u"r",u"fixture",1); }, "manifest quota minimum");
  Throws([] { (void)CopernicusManifest::Create(CopernicusProduct::Glo90,CopernicusLayout::ClosedDged,
      u"r",u"fixture",CopernicusManifest::kMaxBudget+1); }, "manifest quota maximum");
  Check(TileKey(-90,-180).RecordName()=="S90W180.estb" && TileKey(0,0).RecordName()=="N00E000.estb",
      "canonical record names");
  Throws([] { (void)TileKey(90,0); }, "invalid tile latitude");
  Throws([] { (void)TileKey(0,180); }, "invalid tile longitude");
  Check(terrain::CopernicusRows(CopernicusProduct::Glo30)==3601, "GLO30 rows");
  std::vector<std::pair<int,std::size_t>> const widths{{49,1201},{50,801},{60,601},{70,401},{80,241},{85,121}};
  for (auto const & [south,width] : widths)
  {
    Check(terrain::CopernicusColumns(CopernicusProduct::Glo90,TileKey(south,0))==width,
        "native longitude band");
    Check(terrain::CopernicusColumns(CopernicusProduct::Glo90,TileKey(-south-1,0))==width,
        "southern native longitude band");
  }

  // Full-sized polar GLO90 grid keeps the test cheap while exercising
  // actual product dimensions, partial block edges and negative tile key.
  TileKey const polarKey(-90,-180);
  class PolarGrid final : public terrain::IRegularNodeGrid
  {
  public:
    explicit PolarGrid(bool valid) : m_valid(valid) {}
    terrain::Datum GetDatum() const override { return terrain::Datum::Egm2008; }
    std::size_t Rows() const override { return 1201; }
    std::size_t Columns() const override { return 121; }
    double LatitudeAt(std::size_t r) const override { return -89.0-static_cast<double>(r)/1200.0; }
    double LongitudeAt(std::size_t c) const override { return -180.0+static_cast<double>(c)/120.0; }
    double HeightAt(std::size_t r,std::size_t c) const override
    {
      return m_valid && (r==1200 || c==120) ? std::numeric_limits<double>::quiet_NaN() : 12.4;
    }
  private:
    bool m_valid;
  };
  PolarGrid const polarGrid(true), invalidPolarGrid(false);
  NativeMemoryWriter polarWriter;
  terrain::StageAdapter polarStage(polarWriter);
  terrain::WriteCopernicusRecord(polarStage,manifest,polarKey,polarGrid);
  Check(polarWriter.bytes.size() < manifest.MaximumRecordBytes(polarKey), "EST4 compressed record within bound");
  Check(polarWriter.bytes[0]==0x45 && polarWriter.bytes[3]==0x34, "EST4 envelope magic");
  auto polarReader=std::make_shared<MemoryHeightReader>(polarWriter.bytes);
  auto polarRecord=terrain::OpenCopernicusRecord(polarReader,manifest,polarKey);
  Check(polarReader->Reads()==3, "EST4 envelope and index only at open");
  Check(polarRecord->Rows()==1201 && polarRecord->Columns()==121, "EST4 expected dimensions");
  polarRecord->VerifyAll();
  terrain::HeightBlockCache polarCache;
  Near(polarCache.HeightAt(polarRecord,0,0),12.4,1e-10,"EST4 sample");
  Check(std::isnan(polarCache.HeightAt(polarRecord,1200,0)), "cropped south node remains missing");
  Check(std::isnan(polarCache.HeightAt(polarRecord,0,120)), "cropped east node remains missing");
  ThrowsRuntimeError([&] { (void)terrain::OpenCopernicusRecord(polarReader,manifest,TileKey(-89,-180)); },
      "EST4 wrong coordinate rejected");
  auto const otherManifest=CopernicusManifest::Create(CopernicusProduct::Glo90,
      CopernicusLayout::CroppedCog,u"other",u"fixture",10000000);
  ThrowsRuntimeError([&] { (void)terrain::OpenCopernicusRecord(polarReader,otherManifest,polarKey); },
      "EST4 wrong selected manifest rejected");
  auto changedEnvelope=std::make_shared<MemoryHeightReader>(polarWriter.bytes);
  changedEnvelope->Flip(44);
  ThrowsRuntimeError([&] { (void)terrain::OpenCopernicusRecord(changedEnvelope,manifest,polarKey); },
      "EST4 index binding mismatch");
  NativeMemoryWriter invalidPolarWriter;
  terrain::StageAdapter invalidPolarStage(invalidPolarWriter);
  Throws([&] { terrain::WriteCopernicusRecord(invalidPolarStage,manifest,polarKey,invalidPolarGrid); },
      "cropped writer rejects nonmissing artificial edge");
  Check(invalidPolarWriter.bytes.empty(), "invalid crop rejected before stage writes");
  Throws([&] { terrain::WriteCopernicusRecord(invalidPolarStage,manifest,TileKey(-89,-180),polarGrid); },
      "wrong grid registration rejected");
  // A rehashed EGB1 file is not proof of valid cropped-edge geometry.
  auto invalidCropReader=std::make_shared<MemoryHeightReader>(goldenFile);
  auto invalidCrop=std::make_shared<terrain::HeightBlockFile>(invalidCropReader,0,std::stop_token{},
      terrain::BlockBoundary::CroppedSouthEast);
  terrain::HeightBlockCache invalidCropCache;
  ThrowsRuntimeError([&] { (void)invalidCropCache.HeightAt(invalidCrop,0,0); }, "cropped block checked before caching");
  Check(invalidCropCache.EntryCount()==0, "invalid crop not cached");
  // A directory lease describes a single immutable selected release.
  auto directory=std::make_shared<MemoryDirectory>();
  directory->Add("dataset.esd",manifest.Bytes());
  directory->Add(polarKey.RecordName(),polarWriter.bytes);
  directory->Add(".tile-pending.tmp",{1,2});
  terrain::CopernicusCatalog catalog(directory,65536);
  Check(catalog.Coverage().tiles==std::vector<TileKey>{polarKey},"catalog exact tile inventory");
  Check(catalog.Coverage().recordBytes==polarWriter.bytes.size(),"catalog actual record bytes");
  Check(catalog.Coverage().budget==manifest.Budget(),"catalog declared quota");
  Check(catalog.Coverage().interruptedImports==1,"catalog interrupted imports reported");
  Check(catalog.OpenCount()==0,"inventory retains no opened records");
  Check(catalog.Contains(polarKey)&&!catalog.Contains(TileKey(0,0)),"catalog presence");
  auto const beforeMissing=directory->opens;
  Check(catalog.Sample(TileKey(0,0),0,0).status==terrain::ReadingStatus::NoTile,"catalog missing tile");
  Check(directory->opens==beforeMissing,"absent tile does not attempt disk open");
  Near(catalog.Sample(polarKey,0,0).heightMeters,12.4,1e-10,"catalog known sample");
  Check(catalog.Sample(polarKey,0,120).status==terrain::ReadingStatus::NoData,"catalog void sample");
  Check(catalog.OpenCount()==1,"catalog opened record reused");
  Check(directory->opens==beforeMissing+1,"catalog sample cache reuses handle");
  Check(catalog.CachedSampleBytes()<=65536,"catalog bounded sample cache");
  catalog.ClearCache();
  Check(catalog.OpenCount()==0&&catalog.CachedSampleBytes()==0,"catalog cache clears both levels");
  catalog.VerifyAll();
  ThrowsOutOfRange([&]{(void)catalog.Sample(polarKey,1201,0);},"catalog sample bounds");
  ThrowsRuntimeError([&]{(void)catalog.Sample(polarKey,0,0,contourStop.get_token());},"catalog cancellation");
  Check(terrain::ParseRecordName("S90W180.estb")==polarKey,"canonical signed filename parsed");
  Throws([]{(void)terrain::ParseRecordName("S00E000.estb");},"negative zero filename rejected");
  Throws([]{(void)terrain::ParseRecordName("n00e000.estb");},"noncanonical case rejected");
  Throws([]{(void)terrain::ParseRecordName("../N00E000.estb");},"path rejected");
  auto duplicateDirectory=std::make_shared<MemoryDirectory>(*directory);
  duplicateDirectory->entries.push_back(duplicateDirectory->entries.front());
  ThrowsRuntimeError([&]{terrain::CopernicusCatalog invalid(duplicateDirectory);},"duplicate inventory rejected");
  auto aliasDirectory=std::make_shared<MemoryDirectory>(*directory);
  aliasDirectory->entries[1].regular=false;
  ThrowsRuntimeError([&]{terrain::CopernicusCatalog invalid(aliasDirectory);},"nonregular record rejected");
  auto badSizeDirectory=std::make_shared<MemoryDirectory>(*directory);
  ++badSizeDirectory->entries[1].size;
  ThrowsRuntimeError([&]{terrain::CopernicusCatalog invalid(badSizeDirectory);},"record size mismatch rejected");
  auto badBindingDirectory=std::make_shared<MemoryDirectory>();
  badBindingDirectory->Add("dataset.esd",otherManifest.Bytes());
  badBindingDirectory->Add(polarKey.RecordName(),polarWriter.bytes);
  ThrowsRuntimeError([&]{terrain::CopernicusCatalog invalid(badBindingDirectory);},"foreign release rejected in inventory");
  auto damagedDirectory=std::make_shared<MemoryDirectory>(*directory);
  damagedDirectory->files[polarKey.RecordName()]=std::make_shared<MemoryHeightReader>(polarWriter.bytes);
  terrain::CopernicusCatalog damagedCatalog(damagedDirectory);
  damagedDirectory->files.at(polarKey.RecordName())->Flip(polarWriter.bytes.size()-1);
  ThrowsRuntimeError([&]{damagedCatalog.VerifyAll();},"catalog verify detects payload damage");
  auto disappearedDirectory=std::make_shared<MemoryDirectory>(*directory);
  terrain::CopernicusCatalog disappearedCatalog(disappearedDirectory);
  disappearedDirectory->files.erase(polarKey.RecordName());
  ThrowsRuntimeError([&]{(void)disappearedCatalog.Sample(polarKey,0,0);},"declared vanished record is error, not absent tile");
  auto missingManifest=std::make_shared<MemoryDirectory>();
  ThrowsRuntimeError([&]{terrain::CopernicusCatalog invalid(missingManifest);},"catalog requires manifest");
  // Real-size registered synthetic grids for cross-tile interpolation.
  class RegisteredGrid final : public terrain::IRegularNodeGrid
  {
  public:
    RegisteredGrid(TileKey key, bool cropped, double offset)
      : m_key(key), m_cropped(cropped), m_offset(offset) {}
    terrain::Datum GetDatum() const override { return terrain::Datum::Egm2008; }
    std::size_t Rows() const override { return 1201; }
    std::size_t Columns() const override { return terrain::CopernicusColumns(CopernicusProduct::Glo90,m_key); }
    double LatitudeAt(std::size_t r) const override { return m_key.South()+1-static_cast<double>(r)/1200.0; }
    double LongitudeAt(std::size_t c) const override { return m_key.West()+static_cast<double>(c)/static_cast<double>(Columns()-1); }
    double HeightAt(std::size_t r,std::size_t c) const override
    {
      if(m_cropped && (r==Rows()-1 || c==Columns()-1)) return std::numeric_limits<double>::quiet_NaN();
      return m_offset + static_cast<double>(r)*0.2 + static_cast<double>(c)*0.4;
    }
  private:
    TileKey m_key;
    bool m_cropped;
    double m_offset;
  };
  auto addGrid=[&](MemoryDirectory & dir,CopernicusManifest const & mf,TileKey key,double offset) {
    RegisteredGrid grid(key,mf.Layout()==CopernicusLayout::CroppedCog,offset);
    NativeMemoryWriter writer;
    terrain::StageAdapter stage(writer);
    terrain::WriteCopernicusRecord(stage,mf,key,grid);
    dir.Add(key.RecordName(),std::move(writer.bytes));
  };
  auto seamDirectory=std::make_shared<MemoryDirectory>();
  seamDirectory->Add("dataset.esd",manifest.Bytes());
  addGrid(*seamDirectory,manifest,TileKey(85,30),100);
  auto northOnly=std::make_shared<terrain::CopernicusCatalog>(seamDirectory,65536);
  terrain::CopernicusSurface northSurface(northOnly);
  Check(northSurface.GetElevation(Point(85+0.5/1200,30.25)).status==terrain::ReadingStatus::NoTile,
      "missing south owner remains unknown");
  auto bothDirectory=std::make_shared<MemoryDirectory>(*seamDirectory);
  addGrid(*bothDirectory,manifest,TileKey(84,30),200);
  auto both=std::make_shared<terrain::CopernicusCatalog>(bothDirectory,65536);
  terrain::CopernicusSurface surface(both);
  Check(surface.GetInfo().datum==terrain::Datum::Egm2008,"surface provenance");
  Near(surface.GetElevation(Point(85+0.5/1200,30.25)).heightMeters,
      (100+1199*0.2+30*0.4+200+60*0.4)/2,1e-8,"different-width south row blend");
  Near(surface.GetElevation(Point(85,30.25)).heightMeters,224,1e-8,"exact latitude boundary uses south owner");
  Near(surface.GetElevation(Point(85.5,30.25)).heightMeters,232,1e-8,"interior native sample");
  Near(surface.GetSpacingAt(Point(85,30.25)).longitudeDegrees,1.0/120,1e-12,"stencil coarsest latitude band");
  Near(surface.GetSpacingAt(Point(84.5,30.25)).longitudeDegrees,1.0/240,1e-12,"stencil native spacing");
  Check(surface.GetElevation(Point(85.5,30+119.5/120)).status==terrain::ReadingStatus::NoTile,
      "missing east owner remains unknown");
  Near(surface.GetElevation(Point(85.5,30+119.0/120)).heightMeters,267.6,1e-8,
      "zero-weight east neighbor not required");
  Check(surface.GetElevation(Point(-90,0)).status==terrain::ReadingStatus::NoData,"global cropped south row void");

  auto dateDirectory=std::make_shared<MemoryDirectory>();
  dateDirectory->Add("dataset.esd",manifest.Bytes());
  addGrid(*dateDirectory,manifest,TileKey(85,179),100);
  addGrid(*dateDirectory,manifest,TileKey(85,-180),300);
  terrain::CopernicusSurface dateSurface(std::make_shared<terrain::CopernicusCatalog>(dateDirectory));
  Near(dateSurface.GetElevation(Point(85.5,179+119.5/120)).heightMeters,(267.6+420)/2,1e-8,
      "cropped dateline east interpolation");
  Near(dateSurface.GetElevation(Point(85.5,180)).heightMeters,420,1e-8,"dateline exact owner");

  auto const closedManifest=CopernicusManifest::Create(CopernicusProduct::Glo90,
      CopernicusLayout::ClosedDged,u"fixture",u"fixture",10000000);
  auto closedDirectory=std::make_shared<MemoryDirectory>();
  closedDirectory->Add("dataset.esd",closedManifest.Bytes());
  addGrid(*closedDirectory,closedManifest,TileKey(85,179),100);
  terrain::CopernicusSurface closedSurface(std::make_shared<terrain::CopernicusCatalog>(closedDirectory));
  Near(closedSurface.GetElevation(Point(85.5,-180)).heightMeters,268,1e-8,"closed dateline alternate owner");
  Check(closedSurface.GetElevation(Point(85.5,-179.999)).status==terrain::ReadingStatus::NoTile,
      "closed grid never extrapolates");
  Near(closedSurface.GetElevation(Point(85.5,179+30.5/120)).heightMeters,232.2,1e-8,
      "closed grid bilinear interpolation");
  std::stop_source surfaceStop;
  terrain::CopernicusSurface cancelledSurface(both,surfaceStop.get_token());
  surfaceStop.request_stop();
  ThrowsRuntimeError([&]{(void)cancelledSurface.GetElevation(Point(85,30));},"surface cancellation");

  // 17 records exercise the independent handle limit. Retargeting the
  // signed longitude header is valid for identical native widths.
  auto manyDirectory=std::make_shared<MemoryDirectory>();
  manyDirectory->Add("dataset.esd",manifest.Bytes());
  for(int w=-180;w<-163;++w)
  {
    auto bytes=polarWriter.bytes;
    auto word=static_cast<std::uint32_t>(w);
    for(std::size_t i=0;i<4;++i) bytes[8+i]=static_cast<std::uint8_t>(word>>(24-8*i));
    manyDirectory->Add(TileKey(-90,w).RecordName(),std::move(bytes));
  }
  terrain::CopernicusCatalog manyCatalog(manyDirectory,65536);
  for(int w=-180;w<-163;++w)
    Near(manyCatalog.Sample(TileKey(-90,w),0,0).heightMeters,12.4,1e-10,"catalog handle bound sample");
  Check(manyCatalog.OpenCount()==16,"catalog handle limit");
  auto const beforeReopen=manyDirectory->opens;
  (void)manyCatalog.Sample(TileKey(-90,-180),0,0);
  Check(manyDirectory->opens==beforeReopen+1,"oldest opened record evicted");
  Check(manyCatalog.CachedSampleBytes()<=65536,"catalog sample bound independent of handle limit");

  // Force total quota overflow with two individually admissible raw records.
  auto const minimumBudget=manifest.MaximumRecordBytes(polarKey);
  auto const smallManifest=CopernicusManifest::Create(CopernicusProduct::Glo90,
      CopernicusLayout::CroppedCog,u"quota",u"fixture",minimumBudget);
  std::vector<std::vector<std::uint8_t>> rawPolarBlocks;
  for(std::size_t by=0;by<10;++by)
  {
    auto const nr=std::min<std::size_t>(128,1201-by*128);
    std::vector<std::uint16_t> codes(nr*121,5062);
    for(std::size_t row=0;row<nr;++row) codes[row*121+120]=65535;
    if(by==9) std::fill(codes.end()-121,codes.end(),terrain::kMissingHeightCode);
    auto bytes=terrain::PackHeightPayload(codes,nr,121,terrain::HeightPayload::Raw);
    bytes.insert(bytes.begin(),0);
    rawPolarBlocks.push_back(std::move(bytes));
  }
  auto const rawPolarPayload=BuildEgbFixture(1201,121,rawPolarBlocks);
  auto quotaDirectory=std::make_shared<MemoryDirectory>();
  quotaDirectory->Add("dataset.esd",smallManifest.Bytes());
  for(int w=-180;w<-178;++w)
  {
    std::vector<std::uint8_t> bytes;
    AppendWord(bytes,0x45535434);AppendWord(bytes,static_cast<std::uint32_t>(-90));
    AppendWord(bytes,static_cast<std::uint32_t>(w));
    auto const & binding=smallManifest.Binding();
    bytes.insert(bytes.end(),binding.begin(),binding.end());
    bytes.insert(bytes.end(),rawPolarPayload.begin()+12,rawPolarPayload.begin()+44);
    bytes.insert(bytes.end(),rawPolarPayload.begin(),rawPolarPayload.end());
    Check(bytes.size()==minimumBudget,"single raw record exactly fits quota");
    quotaDirectory->Add(TileKey(-90,w).RecordName(),std::move(bytes));
  }
  ThrowsRuntimeError([&]{terrain::CopernicusCatalog invalid(quotaDirectory);},"aggregate quota checked");

  // Shared route coverage fixtures mirror RouteTerrainCorridorTest and
  // RouteTerrainDownloadTest; independent dense probes check the cap bound.
  auto includesTile=[](std::vector<TileKey> const & keys,TileKey key) {
    return std::find(keys.begin(),keys.end(),key)!=keys.end();
  };
  auto corridor=[&](double radius,std::vector<Point> const & route) {
    return terrain::RouteCorridorTiles(route,radius);
  };
  auto const longRoute=corridor(12000,{Point(.1,.1),Point(.1,3.9)});
  for(int w=-1;w<=4;++w)
    Check(includesTile(longRoute,TileKey(0,w)),"continuous corridor includes interior and end caps");
  Check(!includesTile(longRoute,TileKey(3,2)),"corridor excludes remote tile");
  auto const bent=corridor(10000,{Point(.5,.5),Point(.5,4.5),Point(4.5,4.5)});
  Check(includesTile(bent,TileKey(0,2))&&includesTile(bent,TileKey(2,4)),"bent route includes both legs");
  Check(!includesTile(bent,TileKey(2,2)),"bent route does not fill bounding rectangle");
  Point const routeFrom(59.9,179.7),routeTo(60.3,-179.6);
  auto const seamKeys=corridor(30000,{routeFrom,routeTo});
  Check(seamKeys==corridor(30000,{routeTo,routeFrom}),"corridor reversal invariant");
  Check(std::none_of(seamKeys.begin(),seamKeys.end(),[](auto k){return std::abs(k.West())<170;}),
      "corridor wraps date line without unrelated tiles");
  Arc const seamArc(routeFrom,routeTo);
  bool denseCovered=true;
  for(int i=0;i<=100;++i)
    for(int b=0;b<360;b+=10)
    {
      auto const target=terrain::Destination(seamArc.At(static_cast<double>(i)/100.0),b,30000);
      TileKey const owner(std::min(89,static_cast<int>(std::floor(target.latitude()))),
                          static_cast<int>(std::floor(target.longitude())));
      denseCovered &= includesTile(seamKeys,owner);
    }
  Check(denseCovered,"3636 independent dense corridor probes covered");
  auto const poleKeys=corridor(15000,{Point(89.95,10),Point(89.96,20)});
  Check(poleKeys.size()==360,"pole cap covers all longitude tiles");
  for(int w=-180;w<180;++w)
    Check(includesTile(poleKeys,TileKey(89,w)),"north pole closed cap");
  auto const southPoleKeys=corridor(15000,{Point(-89.95,10),Point(-89.96,20)});
  Check(southPoleKeys.size()==360,"south pole cap covers all longitude tiles");
  for (auto const p : {Point(1,1), Point(60.123,30.456), Point(-87.25,179.91),
                       Point(90,180), Point(0,-180)})
  {
    Check(terrain::Distance(p,p)==0.0,"identical point distance exactly zero");
    terrain::Arc const identical(p,p);
    Check(identical.DistanceMeters()==0.0 && identical.At(0.5)==p,
        "identical arc is exactly stationary");
  }
  std::vector<Point> const repeatedRoute{Point(1,1),Point(1,1)};
  Throws([&]{(void)corridor(1000,repeatedRoute);},"empty route rejected");
  Throws([&]{(void)corridor(0,{Point(1,1),Point(2,2)});},"zero corridor radius rejected");
  Throws([&]{(void)corridor(500001,{Point(1,1),Point(2,2)});},"corridor radius bounded");
  Throws([&]{(void)corridor(std::numeric_limits<double>::quiet_NaN(),{Point(1,1),Point(2,2)});},
      "nonfinite corridor radius rejected");
  Throws([&]{(void)corridor(500000,{Point(89.9,0),Point(89.9,1)});},"corridor tile limit fails closed");
  ThrowsRuntimeError([&]{(void)terrain::RouteCorridorTiles(repeatedRoute,1000,contourStop.get_token());},
      "corridor cancellation");

  auto owners=[&](double lat,double lon){return terrain::CroppedSampleOwners(CopernicusProduct::Glo90,Point(lat,lon));};
  Check(owners(85.5,30.5)==std::vector<TileKey>{TileKey(85,30)},"profile interior owner");
  Check(owners(85,30)==std::vector<TileKey>{TileKey(84,30)},"profile exact south owner");
  Check(owners(85.5,31)==std::vector<TileKey>{TileKey(85,31)},"profile exact east owner");
  Check(owners(85.0001,30.999)==std::vector<TileKey>{TileKey(84,30),TileKey(84,31),TileKey(85,30),TileKey(85,31)},
      "profile corner four owners");
  Check(owners(85.0001,30.994)==std::vector<TileKey>{TileKey(84,30),TileKey(85,30),TileKey(85,31)},
      "profile south row native width");
  Check(owners(85.5,31-1.0/120)==std::vector<TileKey>{TileKey(85,30)},"zero-weight east owner not required");
  Check(owners(85.5,179.999)==std::vector<TileKey>{TileKey(85,-180),TileKey(85,179)},"profile date line owners");
  Check(owners(90,180)==std::vector<TileKey>{TileKey(89,0)}&&owners(-90,20).empty(),"profile polar ownership");

  using terrain::CoveragePurpose;
  std::vector<Point> const localRoute{Point(85.5,30.2),Point(85.5,30.3)};
  auto const opensBeforePlan=bothDirectory->opens;
  auto const localPlan=terrain::PlanRouteCoverage(*both,localRoute,1000);
  Check(localPlan.primary==std::vector<TileKey>{TileKey(85,30)},"corridor primary coverage");
  Check(localPlan.halo==std::vector<TileKey>{TileKey(84,30),TileKey(84,31),TileKey(85,31)},"corridor interpolation halo");
  Check(localPlan.missingPrimary.empty()&&localPlan.missingHalo==std::vector<TileKey>{TileKey(84,31),TileKey(85,31)},
      "installed primary and halo skipped");
  Check(localPlan.missingRecordBytes==manifest.MaximumRecordBytes(TileKey(84,31))+manifest.MaximumRecordBytes(TileKey(85,31)),
      "coverage size uses native width and exact missing set");
  Check(localPlan.manifestBinding==manifest.Binding()&&localPlan.remainingBudget==manifest.Budget()-both->Coverage().recordBytes,
      "coverage review bound to selected manifest and remaining quota");
  Check(localPlan.CanImport()&&!localPlan.RecordsPresent(),"missing data within budget");
  auto const samplePlan=terrain::PlanRouteCoverage(*both,localRoute,0);
  Check(samplePlan.primary==localPlan.primary&&samplePlan.halo.empty()&&samplePlan.RecordsPresent()&&
      samplePlan.missingRecordBytes==0,"profile plan has exact installed owners");
  Check(bothDirectory->opens==opensBeforePlan,"coverage planning opens no additional records");
  {
    using terrain::DemArchiveRegion;
    using terrain::RegionMapPolygon;
    auto const polygonTiles=[](std::initializer_list<RegionMapPolygon> rings)
    {
      return terrain::RegionPolygonTiles(std::span<RegionMapPolygon const>(rings.begin(),rings.size()));
    };
    Check(polygonTiles({{{.1,.1},{.2,.1},{.2,.2},{.1,.2}}})==
        std::vector<TileKey>{TileKey(0,0)},"Region tiny island inside tile");
    auto const concave=polygonTiles({{{.1,.1},{3.9,.1},{3.9,.9},{.9,.9},
        {.9,3.9},{.1,3.9}}});
    Check(concave==std::vector<TileKey>{TileKey(0,0),TileKey(0,1),TileKey(0,2),
        TileKey(0,3),TileKey(1,0),TileKey(2,0),TileKey(3,0)},
        "Region concavity does not export bounding rectangle");
    auto const enclosing=polygonTiles({{{.1,.1},{3.9,.1},{3.9,3.9},{.1,3.9}}});
    Check(enclosing.size()==16 &&
        std::find(enclosing.begin(),enclosing.end(),TileKey(1,1))!=enclosing.end(),
        "Region includes tiles wholly inside outer polygon");
    Check(polygonTiles({{{179.2,.1},{180,.1},{180,.2},{179.2,.2}},
        {{-180,.1},{-179.2,.1},{-179.2,.2},{-180,.2}},
        {{179.2,.1},{180,.1},{180,.2},{179.2,.2}}})==
        std::vector<TileKey>{TileKey(0,-180),TileKey(0,179)},
        "Region seam parts and repeated polygons deduplicate");
    auto const regionHighLatitude=polygonTiles({{{.1,179.8},{.2,179.8},{.2,180},{.1,180}}});
    Check(regionHighLatitude==std::vector<TileKey>{TileKey(85,0)},
        "Region clipped Mercator cap does not claim polar coverage");
    Throws([&]{(void)polygonTiles({{{0,0},{1,0},{2,0}}});},"Region degenerate");
    Throws([&]{(void)polygonTiles({{{0,0},{181,1},{0,1}}});},"Region invalid coordinate");
    Throws([&]{(void)polygonTiles({});},"Region empty polygon list");
    std::array<RegionMapPolygon,1> const cancelledPolygon{
        RegionMapPolygon{{.1,.1},{.2,.1},{.2,.2}}};
    ThrowsRuntimeError([&]{(void)terrain::RegionPolygonTiles(cancelledPolygon,
        contourStop.get_token());},"Region intersection cancellation");
    std::vector<DemArchiveRegion> const regions{
        {"Region B",{TileKey(85,30),TileKey(85,31)}},
        {"Region A",{TileKey(85,30),TileKey(85,30)}}};
    auto const selectedArchive=terrain::PlanDemArchive(*both,regions,CoveragePurpose::Interior);
    auto const northRecord=both->RecordInfo(TileKey(85,30));
    Check(northRecord && selectedArchive.CanExport() &&
          selectedArchive.regionIds==std::vector<std::string>{"Region A","Region B"} &&
          selectedArchive.records==std::vector<terrain::DemArchiveRecord>{
              {TileKey(85,30),*northRecord,false}} &&
          selectedArchive.missingPrimary==std::vector<TileKey>{TileKey(85,31)} &&
          selectedArchive.missingHalo.empty() &&
          selectedArchive.PayloadBytes()==northRecord->size+manifest.Bytes().size() &&
          selectedArchive.catalogIdentity==both->ContentIdentity(),
          "Archive only selected installed records, deduplicated with exact bytes");
    auto const archiveHalo=terrain::PlanDemArchive(*both,regions,CoveragePurpose::Interpolation);
    Check(archiveHalo.records.size()==2 &&
          archiveHalo.records[0].key==TileKey(84,30) && archiveHalo.records[0].halo &&
          archiveHalo.records[1].key==TileKey(85,30) && !archiveHalo.records[1].halo &&
          archiveHalo.recordBytes==both->Coverage().recordBytes &&
          !archiveHalo.missingHalo.empty(),
          "Archive optional interpolation halo with explicit missing records");
    std::array<DemArchiveRegion,1> const uninstalled{
        DemArchiveRegion{"Elsewhere",{TileKey(0,0)}}};
    auto const emptyArchive=terrain::PlanDemArchive(*both,uninstalled,CoveragePurpose::Interior);
    Check(!emptyArchive.CanExport() && emptyArchive.PayloadBytes()==0 &&
          emptyArchive.missingPrimary==std::vector<TileKey>{TileKey(0,0)},
          "Archive does not export unrelated installed regions");
    std::array<DemArchiveRegion,1> const emptyRegion{DemArchiveRegion{"Ocean",{}}};
    auto const noMembership=terrain::PlanDemArchive(*both,emptyRegion,CoveragePurpose::Interior);
    Check(!noMembership.CanExport() && noMembership.records.empty(),
          "Empty region never means whole catalog");
    auto duplicateRegions=regions;duplicateRegions.push_back(regions.front());
    Throws([&]{(void)terrain::PlanDemArchive(*both,duplicateRegions,CoveragePurpose::Interior);},
          "Archive duplicate region identities rejected");
    Throws([&]{(void)terrain::PlanDemArchive(*both,{},CoveragePurpose::Interior);},
          "Archive empty selection rejected");
    ThrowsRuntimeError([&]{(void)terrain::PlanDemArchive(*both,regions,CoveragePurpose::Interior,
          contourStop.get_token());},"Archive plan cancellation");
    Check(bothDirectory->opens==opensBeforePlan,"Archive planning opens no DEM payloads");
  }
  {
    auto const observerKeys=terrain::ObserverRadiusTiles(Point(85.5,30.5),1000);
    Check(observerKeys==std::vector<TileKey>{TileKey(85,30)},
          "Observer radius interior tile");
    auto const observerPlan=terrain::PlanObserverCoverage(*both,Point(85.5,30.5),1000);
    Check(observerPlan==localPlan,"Observer radius includes interpolation halo");
    auto const seamCap=terrain::ObserverRadiusTiles(Point(0.5,179.999),1000);
    Check(seamCap==std::vector<TileKey>{TileKey(0,-180),TileKey(0,179)},
          "Observer radius crosses antimeridian");
    Check(terrain::ObserverRadiusTiles(Point(90,0),1000).size()==360,
          "Observer radius covers north pole longitude row");
    Throws([&]{(void)terrain::ObserverRadiusTiles(Point(0,0),0);},"Observer zero radius rejected");
    ThrowsRuntimeError([&]{(void)terrain::ObserverRadiusTiles(Point(0,0),1000,
        contourStop.get_token());},"Observer coverage cancellation");
    terrain::VisibilitySettings const sightSettings(100,20000,1);
    auto const sight=terrain::PlanSightlineCoverage(*both,localRoute.front(),localRoute.back(),
        sightSettings);
    Check(sight.plan.primary==samplePlan.primary && sight.plan.RecordsPresent() &&
          sight.plan.halo.empty() && !sight.missingBoundary,
          "Sightline review uses exact owner set");
    auto const sightAcross=terrain::PlanSightlineCoverage(*both,Point(85.5,30.99),
        Point(85.5,31.01),sightSettings);
    Check(sightAcross.plan.missingPrimary==std::vector<TileKey>{TileKey(85,31)},
          "Sightline review detects missing east owner");
    auto const sightSouth=terrain::PlanSightlineCoverage(*both,Point(-90,0),
        Point(-89.999,0),sightSettings);
    Check(sightSouth.missingBoundary,"Sightline review flags inherently absent south boundary");
    Check(bothDirectory->opens==opensBeforePlan,"Analytical coverage opens no DEM records");
    auto sightFixtureDirectory=std::make_shared<MemoryDirectory>(*bothDirectory);
    terrain::CopernicusSurface sightFixture(std::make_shared<terrain::CopernicusCatalog>(
        sightFixtureDirectory,65536));
    auto const actualSight=terrain::CalculateVisibility(sightFixture,localRoute.front(),localRoute.back(),
        1.5,0,sightSettings);
    Check(actualSight.samples.size()==sight.samples,"Sightline review shares exact kernel sample count");
    std::set<TileKey,terrain::TileKeyLess> expectedSightKeys;
    for(auto const & sampled:actualSight.samples)
    {
      auto const keys=terrain::CroppedSampleOwners(CopernicusProduct::Glo90,sampled.point);
      expectedSightKeys.insert(keys.begin(),keys.end());
    }
    Check(sight.plan.primary==std::vector<TileKey>(expectedSightKeys.begin(),expectedSightKeys.end()),
          "Sightline review owner parity with actual sampled positions");
    Throws([&]{(void)terrain::PlanSightlineCoverage(*both,Point(0,0),Point(0,0),sightSettings);},
          "Sightline zero distance rejected");
    Throws([&]{(void)terrain::PlanSightlineCoverage(*both,Point(0,0),Point(0,1),
          terrain::VisibilitySettings(1,3,1));},"Sightline sample budget rejected");
    ThrowsRuntimeError([&]{(void)terrain::PlanSightlineCoverage(*both,localRoute.front(),
        localRoute.back(),sightSettings,contourStop.get_token());},"Sightline review cancellation");
  }
  {
    using terrain::CoverageSpace;
    auto const bytesRequired=localPlan.missingRecordBytes;
    auto const offered=terrain::ReviewCoverage(*both,localPlan.primary,
        CoveragePurpose::Interpolation,{bytesRequired+100,100});
    Check(offered.plan==localPlan && offered.catalogIdentity==both->ContentIdentity() &&
          offered.FitsDeviceSpace() && offered.CanStartDownload(),
          "Coverage offer binds plan and exact free space boundary");
    auto const shortSpace=terrain::RecheckCoverage(*both,offered,{bytesRequired+99,100});
    Check(shortSpace.inventoryUnchanged && !shortSpace.updated.FitsDeviceSpace() &&
          !shortSpace.updated.CanStartDownload(),"Coverage recheck notices reduced free space");
    auto const hugeReserve=terrain::RecheckCoverage(*both,offered,{0,
          std::numeric_limits<std::uint64_t>::max()});
    Check(!hugeReserve.updated.FitsDeviceSpace(),"Coverage reserve subtraction cannot wrap");
    auto const changedInventory=terrain::RecheckCoverage(*northOnly,offered,{bytesRequired+100,100});
    Check(!changedInventory.inventoryUnchanged &&
          changedInventory.updated.plan.missingHalo.size()==localPlan.missingHalo.size()+1,
          "Coverage recheck detects removed record and recomputes need");

    auto replacementDir=std::make_shared<MemoryDirectory>();
    replacementDir->Add("dataset.esd",manifest.Bytes());
    addGrid(*replacementDir,manifest,TileKey(85,30),150);
    addGrid(*replacementDir,manifest,TileKey(84,30),200);
    terrain::CopernicusCatalog const replacement(replacementDir,65536);
    auto const replacementCheck=terrain::RecheckCoverage(replacement,offered,{bytesRequired+100,100});
    Check(!replacementCheck.inventoryUnchanged &&
          replacementCheck.updated.catalogIdentity!=offered.catalogIdentity,
          "Coverage recheck detects same-footprint changed record content index");
    auto interruptedDir=std::make_shared<MemoryDirectory>(*bothDirectory);
    interruptedDir->Add(".tile-test.tmp",{1});
    terrain::CopernicusCatalog const interrupted(interruptedDir,65536);
    auto const recordNorth=both->RecordInfo(TileKey(85,30));
    auto const recordSouth=both->RecordInfo(TileKey(84,30));
    Check(recordNorth && recordSouth && recordNorth->size+recordSouth->size==both->Coverage().recordBytes &&
          !both->RecordInfo(TileKey(85,31)),"Exact catalog record sizes without reading samples");
    auto const removeBoth=terrain::ReviewDemAreaRemoval(*both,{84,30,86,31});
    Check(removeBoth.removable==std::vector<TileKey>{TileKey(84,30),TileKey(85,30)} &&
          removeBoth.recordBytes==both->Coverage().recordBytes &&
          removeBoth.CanRemove(),"Removal review exact committed record lengths");
    std::array<TileKey,1> const keepNorth{TileKey(85,30)};
    std::array<TileKey,4> const removeSelection{TileKey(85,31),TileKey(85,30),TileKey(84,30),TileKey(84,30)};
    auto const partialRemoval=terrain::ReviewDemRemoval(*both,removeSelection,keepNorth);
    Check(partialRemoval.removable==std::vector<TileKey>{TileKey(84,30)} &&
          partialRemoval.protectedRecords==std::vector<TileKey>{TileKey(85,30)} &&
          partialRemoval.absent==std::vector<TileKey>{TileKey(85,31)} &&
          partialRemoval.recordBytes==recordSouth->size && partialRemoval.requested.size()==3,
          "Removal review deduplicates selection and preserves protected records");
    auto const identicalRemoval=terrain::RecheckDemRemoval(*both,partialRemoval,keepNorth);
    Check(identicalRemoval.unchanged,"Removal recheck identical catalog and protection");
    auto const changedProtection=terrain::RecheckDemRemoval(*both,partialRemoval,{});
    Check(!changedProtection.unchanged && changedProtection.updated.removable.size()==2,
          "Removal recheck detects changed protection");
    auto const changedRemoval=terrain::RecheckDemRemoval(replacement,partialRemoval,keepNorth);
    Check(!changedRemoval.unchanged,"Removal recheck detects same-footprint replacement");
    auto const blockedRemoval=terrain::RecheckDemRemoval(interrupted,partialRemoval,keepNorth);
    Check(!blockedRemoval.unchanged && !blockedRemoval.updated.CanRemove(),
          "Interrupted import blocks removal review");
    Check(!terrain::ReviewDemRemoval(*both,keepNorth,keepNorth).CanRemove(),
          "Protected-only selection never deletes records");
    Throws([&]{(void)terrain::ReviewDemRemoval(*both,{});},"Empty removal selection rejected");
    ThrowsRuntimeError([&]{(void)terrain::ReviewDemRemoval(*both,removeSelection,keepNorth,
          contourStop.get_token());},"Removal review cancellation");

    auto const removedDelta=terrain::CompareDemCatalogs(*both,*northOnly);
    Check(removedDelta.removed==std::vector<TileKey>{TileKey(84,30)} &&
          removedDelta.added.empty() && removedDelta.replaced.empty() &&
          removedDelta.previousRecordBytes-removedDelta.currentRecordBytes==recordSouth->size &&
          removedDelta.RequiresAnalysisInvalidation(),"Catalog delta removed record and bytes");
    auto const addedDelta=terrain::CompareDemCatalogs(*northOnly,*both);
    Check(addedDelta.added==removedDelta.removed && addedDelta.removed.empty() &&
          addedDelta.RequiresAnalysisInvalidation(),"Catalog delta added record");
    auto const replacedDelta=terrain::CompareDemCatalogs(*both,replacement);
    Check(!replacedDelta.manifestChanged && replacedDelta.replaced==std::vector<TileKey>{TileKey(85,30)} &&
          replacedDelta.added.empty() && replacedDelta.removed.empty() &&
          replacedDelta.RequiresAnalysisInvalidation(),"Catalog delta same-footprint replacement");
    auto const stageDelta=terrain::CompareDemCatalogs(*both,interrupted);
    Check(!stageDelta.RequiresAnalysisInvalidation() && stageDelta.currentInterruptedImports==1 &&
          stageDelta.previousInterruptedImports==0,"Catalog delta stages separate from analysis");
    auto const identicalDelta=terrain::CompareDemCatalogs(*both,*both);
    Check(!identicalDelta.RequiresAnalysisInvalidation() && identicalDelta.added.empty() &&
          identicalDelta.removed.empty() && identicalDelta.replaced.empty(),
          "Identical catalog delta empty");
    ThrowsRuntimeError([&]{(void)terrain::CompareDemCatalogs(*both,replacement,
          contourStop.get_token());},"Catalog comparison cancellation");
    auto const interruptedCheck=terrain::RecheckCoverage(interrupted,offered,{bytesRequired+100,100});
    Check(!interruptedCheck.inventoryUnchanged &&
          interruptedCheck.updated.catalogIdentity==offered.catalogIdentity &&
          interruptedCheck.updated.plan.interruptedImports==1 &&
          !interruptedCheck.updated.CanStartDownload(),
          "Coverage recheck detects new interrupted stage without record changes");

    auto const detailedManifest=CopernicusManifest::Create(CopernicusProduct::Glo30,
        CopernicusLayout::CroppedCog,u"fine",u"fixture",100000000);
    auto detailedDir=std::make_shared<MemoryDirectory>();
    detailedDir->Add("dataset.esd",detailedManifest.Bytes());
    terrain::CopernicusCatalog const detailedCatalog(detailedDir,65536);
    auto const detailedOpens=detailedDir->opens;
    Throws([&]{(void)terrain::CompareDemCatalogs(*both,detailedCatalog);},
          "Catalog comparison rejects different product");
    Throws([&]{(void)terrain::RecheckDemRemoval(detailedCatalog,partialRemoval);},
          "Removal review rejects different product");
    terrain::CopernicusCatalog const differentManifest(closedDirectory,65536);
    auto const manifestDelta=terrain::CompareDemCatalogs(*both,differentManifest);
    Check(manifestDelta.manifestChanged && manifestDelta.RequiresAnalysisInvalidation(),
          "Changed manifest invalidates source even independently of footprint");
    CoverageSpace const ample{100000000,1000};
    auto const areaOptions=terrain::ReviewAreaOptions(&detailedCatalog,both.get(),
        {85.1,30.1,85.9,30.9},CoveragePurpose::Interior,ample);
    Check(areaOptions.glo30 && areaOptions.glo90 &&
          areaOptions.glo30->product==CopernicusProduct::Glo30 &&
          areaOptions.glo30->plan.missingPrimary==localPlan.primary &&
          areaOptions.glo30->CanStartDownload() &&
          areaOptions.glo90->plan.RecordsPresent() &&
          !areaOptions.glo90->CanStartDownload(),
          "Area review compares installed coarse with missing fine without automatic choice");
    auto const routeOptions=terrain::ReviewRouteOptions(&detailedCatalog,both.get(),
        localRoute,1000,ample);
    Check(routeOptions.glo30 && routeOptions.glo90 &&
          routeOptions.glo30->plan.primary==routeOptions.glo90->plan.primary &&
          routeOptions.glo90->plan==localPlan,"Route alternatives share corridor geometry");
    auto const profileOptions=terrain::ReviewRouteOptions(nullptr,both.get(),localRoute,0,ample);
    Check(!profileOptions.glo30 && profileOptions.glo90 &&
          profileOptions.glo90->plan==samplePlan,
          "Profile alternatives retain product-specific sampling");
    auto const noOptions=terrain::ReviewAreaOptions(nullptr,nullptr,{0,0,1,1},
        CoveragePurpose::Interior,ample);
    Check(!noOptions.glo30 && !noOptions.glo90,"Missing catalogs are unavailable options");
    auto const noTransfer=terrain::ReviewCoverage(*both,samplePlan.primary,
        CoveragePurpose::Interior,{0,std::numeric_limits<std::uint64_t>::max()});
    Check(noTransfer.FitsDeviceSpace() && !noTransfer.CanStartDownload(),
          "Already installed records need no transfer or staging budget");
    Throws([&]{(void)terrain::ReviewAreaOptions(both.get(),nullptr,{0,0,1,1},
        CoveragePurpose::Interior,ample);},"Coverage options validate product slots");
    Throws([&]{(void)terrain::RecheckCoverage(detailedCatalog,offered,ample);},
        "Coverage recheck rejects a different product");
    ThrowsRuntimeError([&]{(void)terrain::ReviewRouteOptions(&detailedCatalog,both.get(),
        localRoute,1000,ample,contourStop.get_token());},"Coverage options cancellation");
    Check(bothDirectory->opens==opensBeforePlan && detailedDir->opens==detailedOpens,
          "Coverage reviews and identity require no additional record opens");
  }
  {
    using terrain::DemCoverageField;
    using terrain::DemCoverageStrip;
    using terrain::InstalledDem;
    auto const installed=DemCoverageField::FromCatalogs(nullptr,both.get());
    Check(installed.At(TileKey(85,30))==InstalledDem::Glo90 &&
          installed.At(TileKey(84,30))==InstalledDem::Glo90 &&
          installed.At(TileKey(85,31))==InstalledDem::None,
          "Installed DEM uses validated local catalog inventory");
    Check(bothDirectory->opens==opensBeforePlan,"DEM overlay opens no additional records");
    using terrain::DemPointReadiness;
    auto const interiorReview=terrain::ReviewDemPoint(*both,Point(85.5,30.5));
    Check(interiorReview.readiness==DemPointReadiness::RecordsPresent &&
          interiorReview.required==std::vector<TileKey>{TileKey(85,30)} &&
          interiorReview.missing.empty(),"Point inventory interpolation interior ready");
    auto const edgeReview=terrain::ReviewDemPoint(*both,Point(85.5,30.999));
    Check(edgeReview.readiness==DemPointReadiness::MissingRecords &&
          edgeReview.missing==std::vector<TileKey>{TileKey(85,31)},
          "Point inventory distinguishes missing east interpolation owner");
    auto const southReview=terrain::ReviewDemPoint(*both,Point(-89.9999,30.5));
    Check(southReview.readiness==DemPointReadiness::MissingBoundary,
          "Point inventory rejects omitted positive-weight south pole row");
    Check(terrain::ReviewDemPoint(*both,Point(-90,0)).readiness==
          DemPointReadiness::MissingBoundary,"Point inventory omitted south pole");
    Check(bothDirectory->opens==opensBeforePlan,"Point inventory opens no records");
    ThrowsRuntimeError([&]{(void)terrain::ReviewDemPoint(*both,Point(85.5,30.5),
        contourStop.get_token());},"Point inventory cancellation");
    Throws([&]{(void)DemCoverageField::FromCatalogs(both.get(),nullptr);},
        "DEM overlay rejects wrong product slot");
    std::array<TileKey,5> const fineKeys{TileKey(0,0),TileKey(0,1),TileKey(0,2),
        TileKey(0,2),TileKey(89,0)};
    std::array<TileKey,5> const coarseKeys{TileKey(0,2),TileKey(0,3),TileKey(0,4),
        TileKey(0,-180),TileKey(0,179)};
    auto const coverageField=DemCoverageField::Build(fineKeys,coarseKeys);
    Check(coverageField.At(Point(.5,.5))==InstalledDem::Glo30 &&
          coverageField.At(Point(.5,2.5))==InstalledDem::Both &&
          coverageField.At(Point(.5,3.5))==InstalledDem::Glo90 &&
          coverageField.At(Point(.5,5))==InstalledDem::None,
          "DEM coverage preserves overlap and missing regions");
    Check(coverageField.At(Point(.5,180))==coverageField.At(Point(.5,-180)) &&
          coverageField.At(Point(90,50))==InstalledDem::Glo30,
          "DEM coverage canonical seam and pole");
    std::vector<DemCoverageStrip> const expectedStrips{
        {0,-180,-179,InstalledDem::Glo90},{0,0,2,InstalledDem::Glo30},
        {0,2,3,InstalledDem::Both},{0,3,5,InstalledDem::Glo90},
        {0,179,180,InstalledDem::Glo90},{89,0,1,InstalledDem::Glo30}};
    Check(std::vector<DemCoverageStrip>(coverageField.Strips().begin(),coverageField.Strips().end())==
          expectedStrips,"DEM coverage ordered merged strips retain seam and overlap");
    using terrain::DemCoverageRectangle;
    std::vector<DemCoverageRectangle> const verticalExpected{
        {84,30,86,31,InstalledDem::Glo90}};
    Check(std::vector<DemCoverageRectangle>(installed.Rectangles().begin(),installed.Rectangles().end())==
          verticalExpected,"DEM overlay merges identical runs in adjacent latitude rows");
    Check(installed.Clip({84.25,30.25,85.75,30.75})==
        std::vector<DemCoverageRectangle>{{84.25,30.25,85.75,30.75,InstalledDem::Glo90}},
        "DEM overlay clips geographic rectangle exactly");
    Check(installed.Clip({84,31,86,32}).empty(),"DEM overlay excludes touching borders");
    Check(coverageField.Clip({0,179.5,1,-179.5})==std::vector<DemCoverageRectangle>{
        {0,-180,1,-179.5,InstalledDem::Glo90},{0,179.5,1,180,InstalledDem::Glo90}},
        "DEM overlay clips separate antimeridian fragments");
    std::array<TileKey,7> const rectangleFine{TileKey(0,0),TileKey(0,1),
        TileKey(1,0),TileKey(1,1),TileKey(3,0),TileKey(3,1),TileKey(4,0)};
    std::array<TileKey,2> const rectangleCoarse{TileKey(1,0),TileKey(4,0)};
    auto const rectangleField=DemCoverageField::Build(rectangleFine,rectangleCoarse);
    std::vector<DemCoverageRectangle> const exactRectangles{
        {0,0,1,2,InstalledDem::Glo30},{1,0,2,1,InstalledDem::Both},
        {1,1,2,2,InstalledDem::Glo30},{3,0,4,2,InstalledDem::Glo30},
        {4,0,5,1,InstalledDem::Both}};
    Check(std::vector<DemCoverageRectangle>(rectangleField.Rectangles().begin(),
        rectangleField.Rectangles().end())==exactRectangles,
        "DEM rectangle merge never bridges gaps or distinct product states");
    auto const entireWorld=terrain::AreaTiles({-90,-180,90,180});
    auto const fullCoverage=DemCoverageField::Build(entireWorld,{});
    Check(fullCoverage.Rectangles().size()==1 &&
        fullCoverage.Rectangles().front()==DemCoverageRectangle{-90,-180,90,180,InstalledDem::Glo30},
        "Full world inventory compact geographic extent");
    Check(fullCoverage.Clip({-10,.8,10,.2})==std::vector<DemCoverageRectangle>{
        {-10,-180,10,.2,InstalledDem::Glo30},{-10,.8,10,180,InstalledDem::Glo30}},
        "Wide wrapped clipping retains the unsampled gap");
    Throws([&]{(void)fullCoverage.Clip({0,180,1,-180});},"Invalid DEM clip area");
    ThrowsRuntimeError([&]{(void)fullCoverage.Clip({-90,-180,90,180},contourStop.get_token());},
        "DEM rectangle clipping cancellation");
    auto const removed=DemCoverageField::Build({},coarseKeys);
    Check(removed.At(Point(.5,2.5))==InstalledDem::Glo90 &&
          removed.At(Point(.5,.5))==InstalledDem::None &&
          coverageField.At(Point(.5,2.5))==InstalledDem::Both,
          "New inventory snapshot reflects removal without mutating old snapshot");
    auto const areaSummary=coverageField.Summarize({0,0,1,5});
    Near(areaSummary.fineOnlySquareMeters/areaSummary.totalSquareMeters,.4,1e-12,
         "DEM area summary fine only");
    Near(areaSummary.coarseOnlySquareMeters/areaSummary.totalSquareMeters,.4,1e-12,
         "DEM area summary coarse only");
    Near(areaSummary.bothSquareMeters/areaSummary.totalSquareMeters,.2,1e-12,
         "DEM area summary overlap exclusive");
    Near(areaSummary.missingSquareMeters/areaSummary.totalSquareMeters,0,1e-12,
         "DEM area summary no missing");
    auto const fractionalSummary=coverageField.Summarize({0,4.5,1,5.5});
    Near(fractionalSummary.coarseOnlySquareMeters/fractionalSummary.totalSquareMeters,.5,
         1e-12,"DEM area summary fractional coverage");
    Near(fractionalSummary.missingSquareMeters/fractionalSummary.totalSquareMeters,.5,
         1e-12,"DEM area summary fractional missing");
    auto const polarSummary=coverageField.Summarize({89,0,90,1});
    auto const equatorSummary=coverageField.Summarize({0,0,1,1});
    Check(polarSummary.totalSquareMeters<equatorSummary.totalSquareMeters*.01,
          "DEM area summary weights latitude");
    auto const wrappedSummary=coverageField.Summarize({0,179.5,1,-179.5});
    Near(wrappedSummary.coarseOnlySquareMeters/wrappedSummary.totalSquareMeters,1,
         1e-12,"DEM area summary seam");
    auto const globalSummary=fullCoverage.Summarize({-90,-180,90,180});
    Near(globalSummary.totalSquareMeters,4*std::numbers::pi_v<double>*
         terrain::kEarthRadiusMeters*terrain::kEarthRadiusMeters,1,
         "DEM area summary sphere");
    Near(globalSummary.fineOnlySquareMeters/globalSummary.totalSquareMeters,1,1e-12,
         "DEM area summary world complete");
    using terrain::DemCoverageChange;
    Check(removed.ChangesSince(coverageField)==std::vector<DemCoverageChange>{
        {TileKey(0,0),InstalledDem::Glo30,InstalledDem::None},
        {TileKey(0,1),InstalledDem::Glo30,InstalledDem::None},
        {TileKey(0,2),InstalledDem::Both,InstalledDem::Glo90},
        {TileKey(89,0),InstalledDem::Glo30,InstalledDem::None}},
        "DEM changes report removed fine product and remaining coarse");
    Check(coverageField.ChangesSince(coverageField).empty(),"Unchanged coverage no updates");
    auto const addedChanges=coverageField.ChangesSince(removed);
    Check(addedChanges.size()==4 && addedChanges[2].previous==InstalledDem::Glo90 &&
          addedChanges[2].current==InstalledDem::Both,"DEM changes report added product");
    ThrowsRuntimeError([&]{(void)removed.ChangesSince(coverageField,contourStop.get_token());},
        "DEM coverage delta cancellation");
    ThrowsRuntimeError([&]{(void)coverageField.Summarize({0,0,1,5},contourStop.get_token());},
        "DEM summary cancellation");
    auto const emptyCoverage=DemCoverageField::FromCatalogs(nullptr,nullptr);
    Check(emptyCoverage.Strips().empty() && emptyCoverage.At(Point(0,0))==InstalledDem::None,
          "No DEM installed overlay empty");
    std::vector<TileKey> excessiveCoverage(terrain::CopernicusCatalog::kMaxTiles+1,TileKey(0,0));
    Throws([&]{(void)DemCoverageField::Build(excessiveCoverage,{});},"DEM inventory cap");
    ThrowsRuntimeError([&]{(void)DemCoverageField::Build(fineKeys,coarseKeys,contourStop.get_token());},
        "DEM inventory cancellation");
  }
  {
    using terrain::AreaTiles;
    using terrain::DemArea;
    auto const areaInventoryOpens=bothDirectory->opens;
    auto const areaPlan=terrain::PlanAreaCoverage(*both,{84.1,30.1,85.9,30.9},
        CoveragePurpose::Interior);
    Check(areaPlan.primary==std::vector<TileKey>{TileKey(84,30),TileKey(85,30)} &&
          areaPlan.RecordsPresent() && areaPlan.missingRecordBytes==0,
          "Geographic DEM area uses installed catalog records");
    auto const areaHalo=terrain::PlanAreaCoverage(*both,{85,30,86,31},
        CoveragePurpose::Interpolation);
    Check(areaHalo.primary==localPlan.primary && areaHalo.halo==localPlan.halo &&
          areaHalo.missingHalo==localPlan.missingHalo &&
          areaHalo.missingRecordBytes==localPlan.missingRecordBytes,
          "Geographic DEM area shares interpolation planning");
    Check(bothDirectory->opens==areaInventoryOpens,"Area review opens no DEM records");
    Check(AreaTiles({-1,-2,1,0})==std::vector<TileKey>{
          TileKey(-1,-2),TileKey(-1,-1),TileKey(0,-2),TileKey(0,-1)},
          "Area exact borders do not include touching tiles");
    Check(AreaTiles({0,179.5,1,-179.5})==std::vector<TileKey>{
          TileKey(0,-180),TileKey(0,179)},"Area antimeridian crossing");
    Check(AreaTiles({89,179.5,90,180})==std::vector<TileKey>{TileKey(89,179)},
          "Area north pole bounds");
    Check(AreaTiles({-90,-180,-89,-179})==std::vector<TileKey>{TileKey(-90,-180)},
          "Area south pole bounds");
    Check(AreaTiles({0,180,1,-179.5})==std::vector<TileKey>{TileKey(0,-180)} &&
          AreaTiles({0,179.5,1,-180})==std::vector<TileKey>{TileKey(0,179)},
          "Area permits nonempty one-sided seam selection");
    auto const almostWorldRow=AreaTiles({0,.8,1,.2});
    Check(almostWorldRow.size()==360 && almostWorldRow.front()==TileKey(0,-180) &&
          almostWorldRow.back()==TileKey(0,179) &&
          std::adjacent_find(almostWorldRow.begin(),almostWorldRow.end())==almostWorldRow.end(),
          "Wrapped area with both edges in one cell deduplicates");
    auto const worldArea=AreaTiles({-90,-180,90,180});
    Check(worldArea.size()==terrain::CopernicusCatalog::kMaxTiles &&
          worldArea.front()==TileKey(-90,-180) && worldArea.back()==TileKey(89,179),
          "Area full world bounded");
    Throws([&]{(void)AreaTiles({0,0,0,1});},"Area zero latitude extent");
    Throws([&]{(void)AreaTiles({0,1,1,1});},"Area zero longitude extent");
    Throws([&]{(void)AreaTiles({0,180,1,-180});},"Area empty seam");
    Throws([&]{(void)AreaTiles({0,0,91,1});},"Area invalid latitude");
    Throws([&]{(void)AreaTiles({0,std::numeric_limits<double>::quiet_NaN(),1,1});},
          "Area nonfinite edge");
    ThrowsRuntimeError([&]{(void)AreaTiles({-90,-180,90,180},contourStop.get_token());},
          "Area cancellation");
  }
  std::vector<TileKey> const seamPrimary{TileKey(85,179),TileKey(85,179)};
  auto const derivativePlan=terrain::PlanCoverage(*both,seamPrimary,CoveragePurpose::Derivatives);
  Check(derivativePlan.primary.size()==1&&derivativePlan.halo.size()==8&&includesTile(derivativePlan.halo,TileKey(86,-180)),
      "derivative halo wraps and deduplicates");
  std::vector<TileKey> const polarPrimary{TileKey(89,100)};
  auto const polePlan=terrain::PlanCoverage(*both,polarPrimary,CoveragePurpose::Interpolation);
  Check(includesTile(polePlan.halo,TileKey(89,0)),"coverage includes canonical pole owner");
  auto const blockedPlan=terrain::PlanCoverage(catalog,polarPrimary,CoveragePurpose::Interior);
  Check(blockedPlan.interruptedImports==1&&!blockedPlan.CanImport(),"interrupted stage prevents import");
  std::vector<TileKey> const worldSubset{TileKey(0,0),TileKey(0,1),TileKey(0,2),TileKey(0,3)};
  auto const quotaPlan=terrain::PlanCoverage(*both,worldSubset,CoveragePurpose::Interior);
  Check(!quotaPlan.FitsBudget()&&!quotaPlan.CanImport(),"coverage quota uses conservative bytes");
  ThrowsRuntimeError([&]{(void)terrain::PlanRouteCoverage(*both,localRoute,1000,contourStop.get_token());},
      "coverage cancellation");
  std::vector<Point> const ownerRoute{Point(84.95,179.8),Point(85.12,-179.7)};
  auto const ownerPlan=terrain::PlanRouteCoverage(*both,ownerRoute,10000);
  Arc const ownerArc(ownerRoute[0],ownerRoute[1]);
  bool allOwners=true;
  for(int i=0;i<=50;++i)
    for(int b=0;b<360;b+=15)
    {
      auto const point=terrain::Destination(ownerArc.At(static_cast<double>(i)/50.0),b,10000);
      for(auto key:terrain::CroppedSampleOwners(CopernicusProduct::Glo90,point))
        allOwners &= includesTile(ownerPlan.primary,key)||includesTile(ownerPlan.halo,key);
    }
  Check(allOwners,"1224 independent corridor probes include all interpolating owners");

  // Independent GDAL/libtiff predictor golden row, shared with JVM tests.
  std::vector<std::uint8_t> predictorRow{194,62,66,132,2,56,247,8,65,192,0,254,2,0,0,0};
  terrain::UndoFloatPredictor(predictorRow);
  std::array<float,4> const expectedPredictor{-100.125f,0.0f,123.5f,-32767.0f};
  for(std::size_t c=0;c<4;++c)
  {
    std::uint32_t bits=0;
    for(std::size_t p=0;p<4;++p) bits=(bits<<8)|predictorRow[p*4+c];
    Near(std::bit_cast<float>(bits),expectedPredictor[c],0,"independent GDAL predictor row");
  }
  using terrain::CopernicusImportGrid;
  TileKey const importKey(85,30);
  auto readImport=[&](std::vector<std::uint8_t> bytes,bool cropped) {
    MemoryHeightReader reader(std::move(bytes));
    return CopernicusImportGrid::Read(reader,importKey,CopernicusProduct::Glo90,
        cropped?CopernicusLayout::CroppedCog:CopernicusLayout::ClosedDged);
  };
  for(bool little:{false,true})
    for(bool tiled:{false,true})
      for(bool compressed:{false,true})
        for(bool predictor:{false,true})
        {
          if(predictor&&!compressed)continue;
          auto const grid=readImport(ImportFixture(false,tiled,compressed,predictor,little,false),false);
          Check(grid.Rows()==1201&&grid.Columns()==121&&grid.GetDatum()==terrain::Datum::Egm2008,
              "closed TIFF native grid");
          Near(grid.HeightAt(0,0),ImportSample(0,0),0,"TIFF first fractional sample");
          Check(std::isnan(grid.HeightAt(0,1)),"TIFF no-data sentinel");
          Near(grid.HeightAt(629,93),ImportSample(629,93),0,"TIFF interior fractional sample");
          Near(grid.HeightAt(1200,120),ImportSample(1200,120),0,"TIFF last sample");
        }
  for(bool area:{false,true})
  {
    auto const grid=readImport(ImportFixture(true,true,true,true,true,area),true);
    Near(grid.HeightAt(1199,119),ImportSample(1199,119),0,"cropped TIFF last native sample");
    Check(std::isnan(grid.HeightAt(1200,119))&&std::isnan(grid.HeightAt(1199,120)),
        "cropped TIFF does not invent removed edges");
    Near(grid.LatitudeAt(1200),85,0,"cropped grid south coordinate");
    Near(grid.LongitudeAt(120),31,0,"cropped grid east coordinate");
    ThrowsOutOfRange([&]{(void)grid.HeightAt(1201,0);},"import sample bounds");
  }
  for(int fault=1;fault<=4;++fault)
    ThrowsRuntimeError([&]{(void)readImport(ImportFixture(true,true,true,true,true,false,fault),true);},
        "malformed TIFF DEFLATE or overlapping metadata rejected");
  auto const importBytes=ImportFixture(true,true,true,true,true,false);
  ThrowsRuntimeError([&]{(void)readImport(importBytes,false);},"wrong TIFF layout rejected");
  MemoryHeightReader importReader(importBytes);
  ThrowsRuntimeError([&]{(void)CopernicusImportGrid::Read(importReader,TileKey(85,31),
      CopernicusProduct::Glo90,CopernicusLayout::CroppedCog);},"wrong TIFF registration rejected");
  ThrowsRuntimeError([&]{(void)CopernicusImportGrid::Read(importReader,importKey,
      CopernicusProduct::Glo90,CopernicusLayout::CroppedCog,contourStop.get_token());},"TIFF cancellation");
  auto badPredictor=importBytes;
  PutTiffWord(badPredictor,10+8*12+8,2,2,true);
  ThrowsRuntimeError([&]{(void)readImport(badPredictor,true);},"unsupported TIFF predictor rejected");
  auto badDatum=importBytes;
  PutTiffWord(badDatum,2200+19*2,5773,2,true);
  ThrowsRuntimeError([&]{(void)readImport(badDatum,true);},"wrong TIFF vertical datum rejected");
  auto const importedGrid=readImport(importBytes,true);
  NativeMemoryWriter importedWriter;
  terrain::StageAdapter importedStage(importedWriter);
  terrain::WriteCopernicusRecord(importedStage,manifest,importKey,importedGrid);
  auto importedRecord=terrain::OpenCopernicusRecord(std::make_shared<MemoryHeightReader>(importedWriter.bytes),
      manifest,importKey);
  importedRecord->VerifyAll();
  terrain::HeightBlockCache importedCache;
  Near(importedCache.HeightAt(importedRecord,629,93),
      terrain::DecodeHeight(terrain::QuantizeHeight(ImportSample(629,93))),0,
      "GeoTIFF to EST4 full import path");
  Check(std::isnan(importedCache.HeightAt(importedRecord,1200,119)),
      "GeoTIFF to EST4 preserves cropped missing edge");

  // Match the Java Egm2008GridTest full-size synthetic PGM fixture.
  using terrain::Egm2008Grid;
  std::string const pgmHeader="P5\n# Description synthetic fixture\n# Offset -108\n# Scale 0.003\n4320 2161\n65535\n";
  std::vector<std::uint8_t> pgm(pgmHeader.begin(),pgmHeader.end());
  pgm.resize(pgmHeader.size()+Egm2008Grid::kSampleBytes);
  for(int y=0;y<Egm2008Grid::kHeight;++y)
    for(int x=0;x<Egm2008Grid::kWidth;++x)
    {
      auto const value=static_cast<std::uint16_t>(y==0?40000:y==Egm2008Grid::kHeight-1?30000:35000+2*y+x);
      auto const index=pgmHeader.size()+2*(static_cast<std::size_t>(y)*Egm2008Grid::kWidth+static_cast<std::size_t>(x));
      pgm[index]=static_cast<std::uint8_t>(value>>8);
      pgm[index+1]=static_cast<std::uint8_t>(value&255);
    }
  {
    MemoryHeightReader pgmReader(pgm);
    auto const geoid=Egm2008Grid::ReadPgm(pgmReader);
    Point const geoidPoint(60.025,30.025);
    double const expectedGeoid=-108+.003*(35000+2*(90-60.025)*12+30.025*12);
    Near(geoid.Separation(geoidPoint),expectedGeoid,1e-10,"geoid cubic affine interior");
    Near(geoid.OrthometricHeight(geoidPoint,123),123-expectedGeoid,1e-10,"geoid H=h-N");
    Near(geoid.EllipsoidalHeight(geoidPoint,123),123+expectedGeoid,1e-10,"geoid h=H+N");
    Near(geoid.OrthometricHeight(geoidPoint,geoid.EllipsoidalHeight(geoidPoint,-30)),
        -30,1e-10,"geoid round trip below sea level");
    auto const ecefEquator=terrain::ToEarthPosition(Point(0,0),0);
    Near(ecefEquator.x,6378137,0,"WGS84 equatorial radius");
    Near(ecefEquator.y,0,0,"WGS84 Greenwich y");
    Near(ecefEquator.z,0,0,"WGS84 equatorial z");
    auto const ecefPole=terrain::ToEarthPosition(Point(90,123),0);
    Near(ecefPole.x,0,0,"WGS84 exact pole x");
    Near(ecefPole.y,0,0,"WGS84 exact pole y");
    Near(ecefPole.z,6356752.314245179,1e-7,"WGS84 polar radius");
    auto const ecefSea=geoid.EarthPositionAt(Point(90,0),0);
    Near(ecefSea.z,ecefPole.z+12,1e-8,"Orthometric sea level includes geoid separation");
    auto const eastEcef=terrain::ToEarthPosition(Point(0,90),-100);
    Near(eastEcef.y,6378037,1e-8,"WGS84 east equator negative height");
    auto const westSeam=terrain::ToEarthPosition(Point(45,-180),20);
    auto const eastSeam=terrain::ToEarthPosition(Point(45,180),20);
    Check(westSeam.x==eastSeam.x && westSeam.y==eastSeam.y &&
        westSeam.z==eastSeam.z,"ECEF exact antimeridian");
    auto const earth=geoid.EarthPositionAt(geoidPoint,123);
    auto const earthReference=terrain::ToEarthPosition(geoidPoint,123+expectedGeoid);
    Near(earth.x,earthReference.x,1e-8,"Geoid ECEF x");
    Near(earth.y,earthReference.y,1e-8,"Geoid ECEF y");
    Near(earth.z,earthReference.z,1e-8,"Geoid ECEF z");
    Throws([&]{(void)geoid.EarthPositionAt(geoidPoint,std::numeric_limits<double>::quiet_NaN());},
        "Missing height cannot become Earth position");
    Near(geoid.Separation(Point(90,80)),12,1e-10,"geoid north pole");
    Near(geoid.Separation(Point(-90,-120)),-18,1e-10,"geoid south pole");
    Near(geoid.Separation(Point(45,180)),geoid.Separation(Point(45,-180)),0,"geoid date line exact");
    Near(geoid.Separation(Point(45,179.999999)),geoid.Separation(Point(45,-179.999999)),1e-6,
        "geoid date line continuous");
    bool polarFinite=true;
    for(int longitude=-180;longitude<180;longitude+=10)
      for(double latitude:{89.99,-89.99,89.9,-89.9})
        polarFinite &= std::isfinite(geoid.Separation(Point(latitude,longitude)));
    Check(polarFinite,"geoid constrained polar stencils");
    Throws([&]{(void)geoid.OrthometricHeight(geoidPoint,std::numeric_limits<double>::quiet_NaN());},
        "geoid rejects nonfinite ellipsoid altitude");
    ThrowsRuntimeError([&]{(void)Egm2008Grid::ReadPgm(pgmReader,contourStop.get_token());},"geoid cancellation");
  }
  {
    auto malformed=pgm;
    malformed[1]='2';
    ThrowsRuntimeError([&]{(void)Egm2008Grid::ReadPgm(MemoryHeightReader(malformed));},"geoid PGM magic");
    malformed=pgm;
    malformed[pgmHeader.find("4320")+3]='1';
    ThrowsRuntimeError([&]{(void)Egm2008Grid::ReadPgm(MemoryHeightReader(malformed));},"geoid dimensions");
    malformed=pgm;
    malformed[pgmHeader.find("65535")]='2';
    ThrowsRuntimeError([&]{(void)Egm2008Grid::ReadPgm(MemoryHeightReader(malformed));},"geoid sample depth");
    malformed=pgm;
    malformed[pgmHeader.find("0.003")]='9';
    ThrowsRuntimeError([&]{(void)Egm2008Grid::ReadPgm(MemoryHeightReader(malformed));},"geoid invalid scale");
    malformed=pgm;
    malformed[pgmHeader.size()+2]^=1;
    ThrowsRuntimeError([&]{(void)Egm2008Grid::ReadPgm(MemoryHeightReader(malformed));},"geoid nonconstant pole");
    malformed=pgm;
    malformed.pop_back();
    ThrowsRuntimeError([&]{(void)Egm2008Grid::ReadPgm(MemoryHeightReader(malformed));},"geoid truncated raster");
    malformed=pgm;
    malformed.push_back(0);
    ThrowsRuntimeError([&]{(void)Egm2008Grid::ReadPgm(MemoryHeightReader(malformed));},"geoid trailing data");
  }
  {
    std::vector<std::uint8_t> resource{'E','S','G','1'};
    auto const hash=terrain::Sha256(pgm);
    resource.insert(resource.end(),hash.begin(),hash.end());
    resource.insert(resource.end(),pgm.begin(),pgm.end());
    auto const grid=Egm2008Grid::ReadResource(MemoryHeightReader(resource));
    Near(grid.Separation(Point(90,0)),12,1e-10,"ESG1 local resource verified");
    resource[resource.size()-2*Egm2008Grid::kWidth*10]^=1;
    ThrowsRuntimeError([&]{(void)Egm2008Grid::ReadResource(MemoryHeightReader(resource));},
        "ESG1 interior corruption detected");
  }

  // Independent Swiss Ephemeris/Moshier reference positions, shared with
  // InstrumentMathTest. Tolerances describe the approximate ephemeris.
  namespace astro = terrain::astronomy;
  using Body = astro::Body;
  using State = astro::State;
  struct AstronomyFixture
  {
    std::int64_t utc;
    double lat, lon, sunAz, sunAlt, moonAz, moonAlt, illuminated;
  };
  std::array<AstronomyFixture,7> const astronomicalFixtures{{
    {1798200000000LL,60.17,24.94,202.81821,3.99422,2.21804,-7.22370,.96807},
    {1782032400000LL,60.17,24.94,149.58980,50.57903,77.52058,-7.07094,.44531},
    {1712599200000LL,32.78,-96.8,163.55561,63.93334,164.12678,63.78394,.00001},
    {1711350000000LL,0,0,87.90752,13.52223,268.81818,-14.02645,.99993},
    {-2194214400000LL,-33.87,151.21,29.87704,26.33807,301.82584,24.73929,.39143},
    {4101548400000LL,51.5,-.12,220.95311,5.17541,104.04410,23.83616,.68714},
    {946728000000LL,89,0,179.18461,-22.03482,237.84583,-11.25717,.23009}
  }};
  auto angleError=[](double a,double b){return std::abs(std::remainder(a-b,360.0));};
  for(auto const & f:astronomicalFixtures)
  {
    auto const sun=astro::Position(Body::Sun,f.lat,f.lon,f.utc);
    auto const moon=astro::Position(Body::Moon,f.lat,f.lon,f.utc);
    Check(angleError(sun.azimuthDeg,f.sunAz)<.25,"solar reference azimuth");
    Near(sun.altitudeDeg,f.sunAlt,.25,"solar reference altitude");
    Check(angleError(moon.azimuthDeg,f.moonAz)<.5,"lunar reference azimuth");
    Near(moon.altitudeDeg,f.moonAlt,.25,"lunar reference altitude");
    Near(astro::Phase(f.utc).illuminated,f.illuminated,.01,"lunar reference illuminated fraction");
  }
  auto const polaris=astro::Position(Body::Polaris,60.17,24.94,1798200000000LL);
  Check(angleError(polaris.azimuthDeg,0)<2,"Polaris true north");
  Near(polaris.altitudeDeg,60.17,1,"Polaris altitude");
  Check(astro::Phase(1712599200000LL).sector==0,"new moon phase");
  Check(astro::Phase(1711350000000LL).sector==4,"full moon phase");
  auto const daytimeSun=astro::Position(Body::Sun,60.17,24.94,1782032400000LL);
  auto const shadow=astro::CalculateShadow(daytimeSun,1);
  Check(shadow.has_value(),"daytime shadow");
  Near(angleError(shadow->azimuthDeg,daytimeSun.azimuthDeg+180),0,1e-10,"shadow opposite sun");
  Near(shadow->lengthM*std::tan(daytimeSun.altitudeDeg*std::numbers::pi_v<double>/180),1,1e-10,
      "shadow length");
  Check(!astro::CalculateShadow(daytimeSun,0),"zero rod rejected");
  Check(!astro::CalculateShadow({90,-1},1),"night shadow unavailable");
  Check(!astro::CalculateShadow({std::numeric_limits<double>::quiet_NaN(),45},1),"undefined shadow direction");
  constexpr std::int64_t dayMs=86400000LL, equinox=1710892800000LL, summer=1718928000000LL,
      winter=1734739200000LL;
  auto const eq=astro::Events(Body::Sun,0,0,equinox,equinox+dayMs,astro::kSunHorizon);
  Check(eq.Complete()&&eq.aboveMs.has_value()&&eq.events.size()==2,"equinox events");
  Check(eq.events[0].rising&&!eq.events[1].rising,"rise precedes set");
  Near(eq.events[0].azimuthDeg,90,2,"equinox rising bearing");
  Near(eq.events[1].azimuthDeg,270,2,"equinox setting bearing");
  Check(std::abs(*eq.aboveMs-dayMs/2)<600000,"equinox daylight duration");
  for(auto const & e:eq.events)
    Near(e.azimuthDeg,astro::Position(Body::Sun,0,0,e.utcMs).azimuthDeg,0,"event uses exact instant");
  auto const civil=astro::Events(Body::Sun,0,0,equinox,equinox+dayMs,-6);
  auto const nautical=astro::Events(Body::Sun,0,0,equinox,equinox+dayMs,-12);
  auto const astronomical=astro::Events(Body::Sun,0,0,equinox,equinox+dayMs,-18);
  Check(*eq.aboveMs<*civil.aboveMs&&*civil.aboveMs<*nautical.aboveMs&&
      *nautical.aboveMs<*astronomical.aboveMs,"twilight thresholds ordered");
  for(auto const hours:{23,24,25,27})
  {
    auto const span=static_cast<std::int64_t>(hours)*3600000;
    auto const light=astro::Events(Body::Sun,85,0,summer,summer+span,astro::kSunHorizon);
    auto const dark=astro::Events(Body::Sun,85,0,winter,winter+span,astro::kSunHorizon);
    Check(light.Complete()&&light.aboveMs==span&&light.events.empty(),"polar day and civil interval");
    Check(dark.Complete()&&dark.aboveMs==0&&dark.events.empty(),"polar night and civil interval");
  }
  Check(astro::OrdinaryCurrent(Point(0,0),equinox).visibility==State::Below,"ordinary current night");
  Check(astro::OrdinaryCurrent(Point(0,0),equinox+dayMs/2).visibility==State::Above,"ordinary current day");
  Near(astro::ScreenBearing(0,90),270,0,"solar screen west of heading");
  Near(astro::ScreenBearing(1,359),2,0,"solar screen seam");
  Near(astro::ScreenBearing(120,std::numeric_limits<double>::quiet_NaN()),120,0,"solar north-up fallback");
  Check(std::isnan(astro::ScreenBearing(std::numeric_limits<double>::quiet_NaN(),90)),"undefined solar direction");
  Throws([&]{(void)astro::Position(Body::Sun,91,0,equinox);},"astronomy latitude bounds");
  Throws([&]{(void)astro::Position(Body::Sun,0,181,equinox);},"astronomy longitude bounds");
  Throws([&]{(void)astro::Position(static_cast<Body>(9),0,0,equinox);},"invalid celestial body");
  Throws([&]{(void)astro::Phase(std::numeric_limits<std::int64_t>::max());},"ephemeris time bound");
  Throws([&]{(void)astro::Events(Body::Sun,0,0,equinox,equinox,-6);},"zero day interval");
  Throws([&]{(void)astro::Events(Body::Sun,0,0,equinox,equinox+2*dayMs,-6);},"day interval limit");
  Throws([&]{(void)astro::Events(Body::Sun,0,0,equinox,equinox+dayMs,91);},"horizon bound");
  ThrowsRuntimeError([&]{(void)astro::Events(Body::Sun,0,0,equinox,equinox+dayMs,-6,
      contourStop.get_token());},"astronomy cancellation");

  Point const solarObserver(45,0);
  terrain::ViewshedSettings const solarSettings(1000,36,10,1);
  auto constantSkyline=[&](double angle){
    LambdaSurface surface(info,[&](Point const & p){
      double const distance=terrain::Distance(solarObserver,p);
      if(distance==0)return HeightReading(0);
      double const t=distance/terrain::kEarthRadiusMeters;
      return HeightReading(terrain::kEarthRadiusMeters/
          (std::cos(t)-std::tan(angle*std::numbers::pi_v<double>/180)*std::sin(t))-
          terrain::kEarthRadiusMeters);
    });
    return terrain::CalculateHorizon(surface,solarObserver,0,solarSettings);
  };
  auto const zeroSkyline=constantSkyline(0);
  auto const highSkyline=constantSkyline(10);
  auto const flatSolar=astro::TerrainEvents(zeroSkyline,summer,summer+dayMs);
  auto const highSolar=astro::TerrainEvents(highSkyline,summer,summer+dayMs);
  auto const normalSolar=astro::Events(Body::Sun,45,0,summer,summer+dayMs,astro::kSunHorizon);
  Check(flatSolar.Complete()&&flatSolar.events.size()==2&&normalSolar.events.size()==2,"terrain zero horizon events");
  for(std::size_t i=0;i<2;++i)
    Check(std::abs(flatSolar.events[i].utcMs-normalSolar.events[i].utcMs)<=2000,
        "zero skyline agrees with ordinary events");
  Check(highSolar.Complete()&&highSolar.events.size()==2,"raised skyline events");
  Check(highSolar.events[0].utcMs>flatSolar.events[0].utcMs&&
      highSolar.events[1].utcMs<flatSolar.events[1].utcMs&&*highSolar.aboveMs<*flatSolar.aboveMs,
      "raised skyline delays sunrise advances sunset");
  auto const hiddenInstant=flatSolar.events[0].utcMs+60000;
  Check(astro::OrdinaryCurrent(solarObserver,hiddenInstant).visibility==State::Above&&
      astro::TerrainCurrent(highSkyline,hiddenInstant).visibility==State::Below,
      "live sun may be hidden during ordinary day");
  auto const blockedSkyline=constantSkyline(85);
  auto const blockedSolar=astro::TerrainEvents(blockedSkyline,summer,summer+dayMs);
  Check(blockedSolar.Complete()&&blockedSolar.events.empty()&&blockedSolar.aboveMs==0,
      "terrain may block entire day");
  auto unknownSkyline=zeroSkyline;
  for(auto & d:unknownSkyline.directions)d.coverage=terrain::HorizonCoverage::Unknown;
  auto const unknownSolar=astro::TerrainEvents(unknownSkyline,summer,summer+dayMs);
  Check(!unknownSolar.Complete()&&!unknownSolar.aboveMs&&unknownSolar.events.empty()&&
      unknownSolar.unknownEvaluations>0,"unknown skyline never treated as zero");
  auto const unknownCurrent=astro::TerrainCurrent(unknownSkyline,summer+dayMs/2);
  Check(unknownCurrent.visibility==State::Unknown&&std::isfinite(unknownCurrent.position.azimuthDeg),
      "missing skyline does not erase real solar position");
  auto eastUnknown=zeroSkyline;
  for(auto & d:eastUnknown.directions)
    if(d.bearingDegrees>0&&d.bearingDegrees<180)d.coverage=terrain::HorizonCoverage::Partial;
  auto const partialSolar=astro::TerrainEvents(eastUnknown,summer,summer+dayMs);
  Check(!partialSolar.Complete()&&!partialSolar.aboveMs&&partialSolar.events.size()==1&&
      !partialSolar.events[0].rising,"known sunset retained when sunrise unknown");
  auto ridgeSkyline=zeroSkyline;
  for(auto & d:ridgeSkyline.directions)
    if(d.bearingDegrees>=90&&d.bearingDegrees<=110)d.highestKnownDegrees=85;
  auto const ridgeSolar=astro::TerrainEvents(ridgeSkyline,summer,summer+dayMs);
  Check(ridgeSolar.Complete()&&ridgeSolar.events.size()==4,"ridge can cause multiple daily crossings");
  Check(ridgeSolar.events[0].rising&&!ridgeSolar.events[1].rising&&ridgeSolar.events[2].rising&&
      !ridgeSolar.events[3].rising,"terrain crossings preserve chronological order");
  ThrowsRuntimeError([&]{(void)astro::TerrainEvents(zeroSkyline,summer,summer+dayMs,
      contourStop.get_token());},"terrain solar cancellation");


  // Direct beam terrain shadows use the directional ray, not a local slope.
  {
    using terrain::BeamState;
    terrain::ShadowRaySettings const ray{1000,100,11};
    Point const origin(0,0);
    LambdaSurface beamFlatSurface(info,[](Point const &){return HeightReading(0);});
    auto const lit=terrain::CalculateShadowRay(beamFlatSurface,origin,0,90,5,ray);
    Check(lit.state==BeamState::Lit && lit.elevationReads==11 &&
        lit.availableSamples==10 && std::isnan(lit.firstObstructionMeters),"flat beam lit");
    LambdaSurface ridge(info,[&](Point const & p){
      double const d=terrain::Distance(origin,p);
      return HeightReading(p.longitude()>0 && d>450 && d<550 ? 100 : 0);
    });
    auto const beamObstruction=terrain::CalculateShadowRay(ridge,origin,0,90,5,ray);
    Check(beamObstruction.state==BeamState::Shadow,"ridge casts shadow on flat receiver");
    Near(beamObstruction.firstObstructionMeters,500,0,"first sampled blocker");
    Check(terrain::CalculateShadowRay(ridge,origin,0,270,5,ray).state==BeamState::Lit,
        "opposite beam direction clear");
    Check(terrain::CalculateShadowRay(ridge,origin,0,90,20,ray).state==BeamState::Lit,
        "higher sun clears ridge");
    Check(terrain::CalculateShadowRay(ridge,origin,100,90,5,ray).state==BeamState::Lit,
        "observer elevation clears ridge");
    LambdaSurface gaps(info,[&](Point const & p){
      double const d=terrain::Distance(origin,p);
      if(d>150 && d<250)return terrain::Reading(terrain::ReadingStatus::NoTile,std::numeric_limits<double>::quiet_NaN());
      if(d>250 && d<350)return terrain::Reading(terrain::ReadingStatus::NoData,std::numeric_limits<double>::quiet_NaN());
      return HeightReading(0);
    });
    auto const unknown=terrain::CalculateShadowRay(gaps,origin,0,90,5,ray);
    Check(unknown.state==BeamState::Unknown && unknown.missingTileSamples==1 &&
        unknown.voidSamples==1 && unknown.availableSamples==8,"missing samples not lit");
    LambdaSurface gappedRidge(info,[&](Point const & p){
      double const d=terrain::Distance(origin,p);
      if(d>150 && d<250)return terrain::Reading(terrain::ReadingStatus::NoTile,std::numeric_limits<double>::quiet_NaN());
      return HeightReading(d>450 && d<550 ? 100 : 0);
    });
    auto const known=terrain::CalculateShadowRay(gappedRidge,origin,0,90,5,ray);
    Check(known.state==BeamState::Shadow && known.missingTileSamples==1,
        "known blocker retained despite gap");
    LambdaSurface absent(info,[](Point const &){return terrain::Reading(terrain::ReadingStatus::NoTile,std::numeric_limits<double>::quiet_NaN());});
    auto const noGround=terrain::CalculateShadowRay(absent,origin,0,90,5,ray);
    Check(noGround.state==BeamState::Unknown && noGround.elevationReads==1,"missing receiver");
    auto const beamUndefined=std::numeric_limits<double>::quiet_NaN();
    auto const night=terrain::CalculateShadowRay(absent,origin,0,beamUndefined,-90,ray);
    Check(night.state==BeamState::Night && night.elevationReads==0,"night without DEM reads");
    auto const zenith=terrain::CalculateShadowRay(beamFlatSurface,origin,0,beamUndefined,90,ray);
    Check(zenith.state==BeamState::Lit && zenith.elevationReads==1,"zenith without arbitrary bearing");
    Check(terrain::CalculateShadowRay(absent,origin,0,beamUndefined,90,ray).state==BeamState::Unknown,
        "zenith missing receiver");
    Check(terrain::CalculateShadowRay(beamFlatSurface,Point(0,179.999),0,90,5,ray).state==BeamState::Lit,
        "shadow ray crosses antimeridian");
    Throws([&]{(void)terrain::CalculateShadowRay(beamFlatSurface,origin,0,90,5,{1000,100,10});},
        "shadow sample budget preflight");
    Throws([&]{(void)terrain::CalculateShadowRay(beamFlatSurface,origin,0,beamUndefined,5,ray);},"undefined daytime azimuth");
    Throws([&]{(void)terrain::CalculateShadowRay(beamFlatSurface,origin,0,90,91,ray);},"invalid solar altitude");
    Throws([&]{(void)terrain::CalculateShadowRay(beamFlatSurface,origin,-1,90,5,ray);},"invalid receiver offset");
    ThrowsRuntimeError([&]{(void)terrain::CalculateShadowRay(beamFlatSurface,origin,0,90,5,ray,
        contourStop.get_token());},"shadow cancellation");
    std::stop_source during;
    LambdaSurface cancel(info,[&](Point const &){during.request_stop();return HeightReading(0);});
    ThrowsRuntimeError([&]{(void)terrain::CalculateShadowRay(cancel,origin,0,90,5,ray,
        during.get_token());},"shadow cancellation during DEM read");
    LambdaSurface changed(info,[](Point const &){return HeightReading(0);});
    auto other=info;other.release+="changed";
    changed.ChangeInfoAfterRead(other);
    ThrowsRuntimeError([&]{(void)terrain::CalculateShadowRay(changed,origin,0,90,5,ray);},
        "shadow source change");
    auto const sunNight=astro::CalculateSolarBeam(beamFlatSurface,origin,0,equinox,ray);
    auto const sunDay=astro::CalculateSolarBeam(beamFlatSurface,origin,0,equinox+dayMs/2,ray);
    Check(sunNight.terrain.state==BeamState::Night && sunNight.terrain.elevationReads==0,
        "ephemeris drives night without DEM");
    Check(sunDay.terrain.state==BeamState::Lit && sunDay.sun.altitudeDeg>80,
        "ephemeris drives geometric daytime beam");

    // Arbitrary geographic batch, not a map tile. One solar instant for
    // all receivers; dark hemisphere consumes no DEM read budget.
    std::array<Point,3> const receivers{origin,Point(0,180),Point(0,0.001)};
    auto const noon=equinox+dayMs/2;
    auto const fieldReadsBefore=beamFlatSurface.Reads();
    auto const field=astro::CalculateSolarField(beamFlatSurface,receivers,0,noon,ray,22);
    Check(field.source==info && field.utcMs==noon && field.samples.size()==3 &&
        field.elevationReads==22 && beamFlatSurface.Reads()==fieldReadsBefore+22,
        "Solar field shared source, time and bounded daylight reads");
    Check(field.samples[0].state==BeamState::Lit && field.samples[1].state==BeamState::Night &&
        field.samples[1].elevationReads==0 && field.samples[2].state==BeamState::Lit,
        "Solar field day night distinction");
    for(std::size_t i=0;i<receivers.size();++i)
    {
      auto const direct=astro::CalculateSolarBeam(beamFlatSurface,receivers[i],0,noon,ray);
      auto const & sampled=field.samples[i];
      Check(sampled.point==receivers[i] && sampled.state==direct.terrain.state &&
          sampled.elevationReads==direct.terrain.elevationReads &&
          sampled.sun.altitudeDeg==direct.sun.altitudeDeg && !sampled.unsupportedGeometry,
          "Solar field point kernel parity and input order");
    }
    auto const beforeReject=beamFlatSurface.Reads();
    Throws([&]{(void)astro::CalculateSolarField(beamFlatSurface,receivers,0,noon,ray,21);},
        "Solar field rejects insufficient budget before any reads");
    Throws([&]{(void)astro::CalculateSolarField(beamFlatSurface,{},0,astro::kMaxUtcMs+1,ray);},
        "Empty solar field validates time");
    Throws([&]{(void)astro::CalculateSolarField(beamFlatSurface,{},-1,noon,ray);},
        "Empty solar field validates offset");
    Throws([&]{(void)astro::CalculateSolarField(beamFlatSurface,{},0,noon,ray,
        astro::kMaxSolarFieldReads+1);},"Solar field hard read cap");
    std::vector<Point> oversized(astro::kMaxSolarFieldPoints+1,origin);
    Throws([&]{(void)astro::CalculateSolarField(beamFlatSurface,oversized,0,noon,ray);},
        "Solar field hard point cap");
    Check(beamFlatSurface.Reads()==beforeReject,"Invalid solar batch performs no DEM reads");
    auto const onlyNight=astro::CalculateSolarField(absent,std::array{origin},0,equinox,ray,0);
    Check(onlyNight.samples[0].state==BeamState::Night && onlyNight.elevationReads==0,
        "Night-only field accepts zero read budget");
    auto const noCoverage=astro::CalculateSolarField(absent,std::array{origin},0,noon,ray,11);
    Check(noCoverage.samples[0].state==BeamState::Unknown &&
        !noCoverage.samples[0].unsupportedGeometry && noCoverage.elevationReads==1,
        "Unknown DEM coverage is not night or unsupported geometry");
    auto const summerPole=astro::CalculateSolarField(beamFlatSurface,std::array{Point(90,0)},
        0,summer,ray,0);
    Check(summerPole.samples[0].sun.altitudeDeg>0 &&
        summerPole.samples[0].state==BeamState::Unknown &&
        summerPole.samples[0].unsupportedGeometry && summerPole.elevationReads==0,
        "Daytime exact pole explicitly unsupported without DEM reads");
    std::stop_source cancelledField;cancelledField.request_stop();
    ThrowsRuntimeError([&]{(void)astro::CalculateSolarField(beamFlatSurface,receivers,0,noon,
        ray,22,cancelledField.get_token());},"Solar field pre-cancellation");
    std::stop_source midField;
    LambdaSurface fieldCancel(info,[&](Point const &){midField.request_stop();return HeightReading(0);});
    ThrowsRuntimeError([&]{(void)astro::CalculateSolarField(fieldCancel,receivers,0,noon,
        ray,22,midField.get_token());},"Solar field cancellation during DEM read");
    LambdaSurface fieldChanged(info,[](Point const &){return HeightReading(0);});
    fieldChanged.ChangeInfoAfterRead(other);
    ThrowsRuntimeError([&]{(void)astro::CalculateSolarField(fieldChanged,receivers,0,noon,
        ray,22);},"Solar field rejects changed source");
    LambdaSurface fieldRidge(info,[&](Point const & p){
      double const d=terrain::Distance(origin,p);
      return HeightReading(d>50 && d<150?10000:0);
    });
    auto const cast=astro::CalculateSolarField(fieldRidge,std::array{origin},0,noon,ray,11);
    // The actual noon solar angle may exceed this ridge's apparent angle.
    // Check exact parity rather than assume a specific approximate ephemeris.
    auto const castReference=astro::CalculateSolarBeam(fieldRidge,origin,0,noon,ray);
    Check(cast.samples[0].state==castReference.terrain.state &&
        cast.samples[0].availableSamples==castReference.terrain.availableSamples,
        "Solar field preserves obstruction and ray coverage semantics");
  }

  std::cout << "ExploreSense portable terrain geometry/grid/derivatives/profile/visibility/raster/contours/stitching/height-codec/block/file/cache/manifest/catalog/surface/coverage/import/geoid/astronomy: " << g_checks << " checks passed\n";
  return 0;
}
