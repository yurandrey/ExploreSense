// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_platform/file_terrain.hpp"
#include "terrain/terrain_copernicus_surface.hpp"

#include <array>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <fstream>
#include <iostream>

namespace
{
namespace fs=std::filesystem;
using namespace terrain;
using namespace exploresense::platform;
unsigned checks=0;
void Check(bool ok,char const * message)
{
  ++checks;
  if(!ok) { std::cerr<<message<<'\n'; std::exit(1); }
}
template<class F> void Reject(F f,char const * message)
{
  bool rejected=false;
  try { f(); } catch(std::exception const &) { rejected=true; }
  Check(rejected,message);
}
struct Temp
{
  fs::path path;
  Temp()
  {
    auto stamp=std::chrono::steady_clock::now().time_since_epoch().count();
    for(unsigned i=0;i<100;++i)
    {
      path=fs::temp_directory_path()/("exploresense-dem-"+std::to_string(stamp)+"-"+std::to_string(i));
      if(fs::create_directory(path)) return;
    }
    throw std::runtime_error("Cannot create test directory");
  }
  ~Temp() { std::error_code ec; fs::remove_all(path,ec); }
};
class FlatGrid final : public IRegularNodeGrid
{
public:
  FlatGrid(TileKey key,double height) : m_key(key),m_height(height) {}
  Datum GetDatum() const override { return Datum::Egm2008; }
  std::size_t Rows() const override { return CopernicusRows(CopernicusProduct::Glo90); }
  std::size_t Columns() const override { return CopernicusColumns(CopernicusProduct::Glo90,m_key); }
  double LatitudeAt(std::size_t row) const override
  { return m_key.South()+1-static_cast<double>(row)/static_cast<double>(Rows()-1); }
  double LongitudeAt(std::size_t col) const override
  { return m_key.West()+static_cast<double>(col)/static_cast<double>(Columns()-1); }
  double HeightAt(std::size_t,std::size_t) const override { return m_height; }
private:
  TileKey m_key;
  double m_height;
};
}
int main()
{
  Temp temp;
  auto const root=temp.path/"dem";
  fs::create_directory(root);
  auto const manifest=CopernicusManifest::Create(CopernicusProduct::Glo90,
      CopernicusLayout::ClosedDged,u"fixture",u"synthetic test",32*1024*1024);
  TileKey const key(60,24),other(60,25);
  FlatGrid grid(key,123.4);
  Check(InitializeTerrainDataset(root,manifest)==TerrainPublication::Published,"Initialize ESD4");
  Check(InitializeTerrainDataset(root,manifest)==TerrainPublication::AlreadyExists,"No overwrite manifest");
  Check(PublishTerrainTile(root,key,grid)==TerrainPublication::Published,"Publish EST4");
  Check(PublishTerrainTile(root,key,FlatGrid(key,999))==TerrainPublication::AlreadyExists,
        "Existing tile never overwritten");
  {
    auto directory=std::make_shared<FileTerrainDirectory>(root);
    auto catalog=std::make_shared<CopernicusCatalog>(directory,1024*1024);
    Check(catalog->Contains(key) && catalog->Coverage().tiles.size()==1u &&
          catalog->Coverage().recordBytes==fs::file_size(root/key.RecordName()),"Real inventory");
    CopernicusSurface surface(catalog);
    auto height=surface.GetElevation(Point(60.5,24.5));
    Check(height.IsAvailable() && std::abs(height.heightMeters-123.4)<1e-8,"Real block elevation");
    Check(!surface.GetElevation(Point(60.5,25.5)).IsAvailable(),"Absent tile");
    Check(catalog->CachedSampleBytes()<=1024u*1024u,"Bounded cache");
    catalog->VerifyAll();
    Reject([&]{(void)PublishTerrainTile(root,other,FlatGrid(other,1));},"Lease blocks import");
    Reject([&]{(void)directory->Open("../dataset.esd");},"Path escape");
    Reject([&]{(void)directory->List(1);},"Inventory bound");
    Check(!directory->Open(other.RecordName()),"Missing file");
  }
  {
    auto directory=std::make_shared<FileTerrainDirectory>(root);
    auto reader=directory->Open(key.RecordName());
    directory.reset();
    Reject([&]{FileTerrainDirectory busy(root);},"Opened reader retains lock");
    std::array<std::uint8_t,4> bytes{};
    reader->Read(0,bytes);
    Check(bytes==std::array<std::uint8_t,4>{'E','S','T','4'},"Exact read");
    Reject([&]{reader->Read(reader->Size(),bytes);},"Out of range");
  }
  std::stop_source cancelled;
  cancelled.request_stop();
  Reject([&]{(void)PublishTerrainTile(root,other,FlatGrid(other,1),cancelled.get_token());},"Cancelled");
  Check(!fs::exists(root/other.RecordName()),"No cancelled publication");
  Reject([&]{(void)PublishTerrainTile(root,other,FlatGrid(other,99999));},"Invalid grid");
  Check(!fs::exists(root/other.RecordName()),"No invalid publication");
  auto const invalidTiff=temp.path/"invalid.tif";
  { std::ofstream out(invalidTiff,std::ios::binary); out<<"bad TIFF"; }
  Reject([&]{(void)ImportTerrainTile(root,other,invalidTiff);},"Invalid TIFF refused");
  { std::ofstream out(root/".tile-native-0.tmp"); out<<"interrupted"; }
  {
    auto dir=std::make_shared<FileTerrainDirectory>(root);
    CopernicusCatalog catalog(dir,0);
    Check(catalog.Coverage().interruptedImports==1u && !catalog.Contains(other),"Stage not a tile");
  }
  Check(PublishTerrainTile(root,other,FlatGrid(other,321))==TerrainPublication::Published,
        "New stage does not overwrite abandoned stage");
  Check(fs::exists(root/".tile-native-0.tmp"),"Interrupted stage preserved");
  {
    auto dir=std::make_shared<FileTerrainDirectory>(root);
    CopernicusCatalog catalog(dir,0);
    Check(catalog.Coverage().tiles.size()==2u,"Reopen");
    Check(catalog.Sample(other,10,10).IsAvailable(),"Second tile");
  }
  // Damage a sample block (not the record header/index).
  {
    std::fstream file(root/key.RecordName(),std::ios::in|std::ios::out|std::ios::binary);
    file.seekg(-1,std::ios::end);
    auto const c=file.get();
    file.seekp(-1,std::ios::end);
    file.put(static_cast<char>(c^1));
  }
  {
    auto dir=std::make_shared<FileTerrainDirectory>(root);
    CopernicusCatalog catalog(dir,0);
    Reject([&]{catalog.VerifyAll();},"Block corruption detected");
  }
  Check(fs::exists(root/key.RecordName()),"Corrupt data not removed");
  std::cout<<checks<<" ExploreSense real DEM file checks passed\n";
}
