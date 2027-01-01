// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/resource_zip.hpp"
#include <algorithm>
#include <cstdlib>
#include <iostream>
#include <stdexcept>
#include <fstream>

using namespace exploresense::api;
namespace
{
using Bytes=std::vector<std::uint8_t>;
void Check(bool ok,char const * msg)
{
  if(!ok) {std::cerr<<msg<<'\n';std::exit(1);}
}
template<class F> void Reject(F fn)
{
  bool rejected=false;
  try {fn();} catch(std::exception const &) {rejected=true;}
  Check(rejected,"Bad ZIP accepted");
}
}
int main(int argc,char ** argv)
{
  Bytes first(200003),second{1,2,3,4};
  for(std::size_t i=0;i<first.size();++i) first[i]=static_cast<std::uint8_t>(i%251);
  ResourcePackage p{portable_hash::Sha256(first),261105,{{"Region","Region"}},
      {{PackageKind::Map,"CoMaps","Region","261105","ODbL","OSM contributors",
        first.size(),portable_hash::Sha256(first),{0}},
       {PackageKind::Dem30,"Copernicus","N59E024","2021","Copernicus DEM","Copernicus",
        second.size(),portable_hash::Sha256(second),{0}}}};
  Bytes zip;
  auto source=[&](std::size_t index,std::uint64_t offset,std::span<std::uint8_t> out)
  {
    auto const & data=index==0?first:second;
    Check(out.size()<=kPackageTransferChunk && offset<=data.size() &&
        out.size()<=data.size()-offset,"Bounded exact resource reads");
    std::copy_n(data.data()+static_cast<std::size_t>(offset),out.size(),out.data());
  };
  auto append=[&](std::span<std::uint8_t const> in){zip.insert(zip.end(),in.begin(),in.end());};
  auto const bytes=WriteResourceZip(p,source,append);
  Check(bytes==zip.size() && bytes==ResourceZipSize(p),"ZIP exact preflight length");
  auto large=p;large.resources[0].bytes=5ULL*1024*1024*1024;
  Check(ResourceZipSize(large)==bytes-first.size()+large.resources[0].bytes,
      "ZIP64 preflight above four GiB without payload reads");
  auto open=[](Bytes const & b)
  {
    return ResourceZip::Open(b.size(),[&b](std::uint64_t off,std::span<std::uint8_t> out){
      Check(off<=b.size() && out.size()<=b.size()-off,"Archive reads bounded");
      std::copy_n(b.data()+static_cast<std::size_t>(off),out.size(),out.data());
    });
  };
  auto const reader=open(zip);
  Check(reader.Manifest()==p,"Manifest roundtrip");
  reader.VerifyAll();
  Bytes restored;
  reader.CopyVerified(0,[&](std::span<std::uint8_t const> b){
    Check(b.size()<=kPackageTransferChunk,"Bounded copy");
    restored.insert(restored.end(),b.begin(),b.end());
  });
  Check(restored==first,"Payload roundtrip");
  auto damaged=zip;damaged[0]^=1;
  Reject([&]{(void)open(damaged);});
  damaged=zip;damaged.back()^=1;
  Reject([&]{(void)open(damaged);});
  damaged=zip;damaged.pop_back();
  Reject([&]{(void)open(damaged);});
  damaged=zip;damaged.push_back(0);
  Reject([&]{(void)open(damaged);});
  damaged=zip;damaged[6]=9; // encrypted flag
  Reject([&]{(void)open(damaged);});
  damaged=zip;damaged[8]=8; // unsupported deflate
  Reject([&]{(void)open(damaged);});
  damaged=zip;damaged[30]='.'; // arbitrary local filename
  Reject([&]{(void)open(damaged);});
  auto const payload=std::search(zip.begin(),zip.end(),first.begin(),first.end());
  Check(payload!=zip.end(),"Stored data present");
  damaged=zip;damaged[static_cast<std::size_t>(payload-zip.begin())+5]^=1;
  auto const corrupted=open(damaged);
  Reject([&]{corrupted.VerifyAll();});
  Reject([&]{reader.CopyVerified(99,[](std::span<std::uint8_t const>){});});
  std::stop_source cancel;
  cancel.request_stop();
  Reject([&]{reader.VerifyAll(cancel.get_token());});
  Reject([&]{(void)WriteResourceZip(p,source,[](std::span<std::uint8_t const>){},cancel.get_token());});
  std::stop_source mid;
  Reject([&]{reader.CopyVerified(0,[&](std::span<std::uint8_t const>){mid.request_stop();},mid.get_token());});
  first[3]^=1;
  Reject([&]{(void)WriteResourceZip(p,source,[](std::span<std::uint8_t const>){});});
  if(argc==2)
  {
    std::ofstream out(argv[1],std::ios::binary);
    out.write(reinterpret_cast<char const *>(zip.data()),static_cast<std::streamsize>(zip.size()));
    Check(static_cast<bool>(out),"Fixture file written");
  }
  std::cout<<"Resource ZIP64 checks passed\n";
}
