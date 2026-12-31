// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_platform/file_terrain_cache.hpp"
#include <chrono>
#include <cstdlib>
#include <fstream>
#include <iostream>

namespace
{
namespace fs=std::filesystem;
using Cache=exploresense::platform::FileTerrainCache;
unsigned checks=0;
void Check(bool ok,char const * message)
{
  ++checks;
  if(!ok) { std::cerr<<message<<'\n';std::exit(1); }
}
struct Temp
{
  fs::path path;
  Temp()
  {
    auto const stamp=std::chrono::steady_clock::now().time_since_epoch().count();
    for(unsigned i=0;i<100;++i)
    {
      path=fs::temp_directory_path()/("exploresense-cache-"+std::to_string(stamp)+"-"+std::to_string(i));
      if(fs::create_directory(path)) return;
    }
    throw std::runtime_error("Temp directory");
  }
  ~Temp() { std::error_code ec;fs::remove_all(path,ec); }
};
Cache::Digest Key(unsigned n)
{
  Cache::Digest k{};k[0]=static_cast<std::uint8_t>(n);return k;
}
}
int main()
{
  Temp temp;
  Cache::Bytes const a(10,42),b(10,9);
  constexpr auto size=Cache::kOverhead+10;
  Check(Cache::kDefaultLimit==1073741824ULL,"Default 1 GiB");
  {
    Cache cache(temp.path,Key(9),size*2);
    Check(cache.Ready(),"Open cache");
    Cache busy(temp.path,Key(9),size);
    Check(!busy.Ready(),"Exclusive cache owner");
    Check(cache.Put(Key(1),a) && cache.Put(Key(2),b),"Store two records");
    Check(cache.UsedBytes()==size*2 && cache.Count()==2,"Envelope included in quota");
    Check(cache.Get(Key(1))==a,"Touch first");
    Check(cache.Put(Key(3),b),"Third evicts old");
    Check(!cache.Get(Key(2)) && cache.Get(Key(1))==a,"LRU order");
    Check(!cache.Put(Key(1),b),"Immutable cache key");
  }
  { std::ofstream stage(temp.path/".stage");stage<<"interrupted"; }
  {
    Cache cache(temp.path,Key(9),size);
    Check(cache.Ready() && !fs::exists(temp.path/".stage"),"Recover stage");
    Check(cache.Count()==1 && cache.Get(Key(1))==a && !cache.Get(Key(3)),"Persistent LRU and reduced quota");
    Check(cache.SetLimit(0) && cache.UsedBytes()==0 && !cache.Put(Key(2),a),"Disable and clear");
    Check(cache.SetLimit(size) && cache.Put(Key(2),b),"Reenable");
  }
  for(auto const & file:fs::directory_iterator(temp.path))
    if(file.path().extension()==".esc")
    {
      std::fstream out(file.path(),std::ios::binary|std::ios::in|std::ios::out);
      out.seekp(68);out.put('X');
    }
  {
    Cache cache(temp.path,Key(9),size);
    Check(!cache.Get(Key(2)) && cache.Ready() && cache.Count()==0,"Corruption becomes cache miss");
    Check(cache.Put(Key(2),a) && cache.Get(Key(2))==a,"Recompute corrupt entry");
  }
  {
    Cache cache(temp.path,Key(8),size);
    Check(cache.Ready() && cache.Count()==0 && !cache.Get(Key(2)),"Changed DEM generation purged");
    Check(cache.Put(Key(2),b),"New generation data");
    Check(!cache.SetLimit(Cache::kMaxLimit+1),"Reject invalid limit");
  }
  auto const stranger=temp.path/"dataset.esd";
  { std::ofstream out(stranger);out<<"original data"; }
  {
    Cache cache(temp.path,Key(7),0);
    Check(!cache.Ready() && fs::exists(stranger),"Unexpected file refuses directory without deletion");
  }
  Check(fs::file_size(stranger)==13,"Original data untouched");
  std::cout<<"File terrain cache: "<<checks<<" checks passed\n";
}
