// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/resource_package.hpp"
#include <algorithm>
#include <cstdlib>
#include <iostream>
#include <stdexcept>

using namespace exploresense::api;
namespace
{
void Check(bool ok,char const * message)
{
  if(!ok) {std::cerr<<message<<'\n';std::exit(1);}
}
template<class F> void Reject(F fn)
{
  try {fn();} catch(std::invalid_argument const &) {return;}
  Check(false,"Invalid package accepted");
}
}
int main()
{
  portable_hash::Sha256Digest hash{};hash[0]=1;
  ResourcePackage p{hash,261105,{{"Estonia","Estonia"},{"Finland","Finland"}},
      {{PackageKind::Map,"CoMaps","Estonia","261105","ODbL","OpenStreetMap contributors",
        100,hash,{0}},
       {PackageKind::Dem30,"Copernicus","N59E024","2021","Copernicus DEM","Copernicus",
        5000000000ULL,hash,{0,1}},
       {PackageKind::Overview,"EOX","world","2025","CC BY-NC-SA 4.0","EOX",
        700,hash,{}}}};
  Check(ValidateResourcePackage(p)==5000000800ULL,"64-bit payload total");
  auto const encoded=EncodeResourcePackage(p);
  Check(DecodeResourcePackage(encoded)==p && EncodeResourcePackage(DecodeResourcePackage(encoded))==encoded,
        "Canonical manifest roundtrip");
  auto corrupted=encoded;corrupted[8]^=1;
  Reject([&]{(void)DecodeResourcePackage(corrupted);});
  Reject([&]{(void)DecodeResourcePackage(std::span(encoded).first(encoded.size()-1));});
  auto trailing=encoded;trailing.push_back(0);
  Reject([&]{(void)DecodeResourcePackage(trailing);});
  auto bad=p;bad.resources[1].regions={0,0};
  Reject([&]{(void)EncodeResourcePackage(bad);});
  bad=p;bad.resources[1].regions={2};
  Reject([&]{(void)EncodeResourcePackage(bad);});
  bad=p;bad.resources[1].regions.clear();
  Reject([&]{(void)EncodeResourcePackage(bad);});
  bad=p;bad.resources[2].regions={0};
  Reject([&]{(void)EncodeResourcePackage(bad);});
  bad=p;bad.resources[1]=bad.resources[0];bad.resources[1].version="other";
  Reject([&]{(void)EncodeResourcePackage(bad);});
  bad=p;bad.regions[1].id=bad.regions[0].id;
  Reject([&]{(void)EncodeResourcePackage(bad);});
  bad=p;bad.resources[0].license.clear();
  Reject([&]{(void)EncodeResourcePackage(bad);});
  bad=p;bad.regions[0].name="bad\nname";
  Reject([&]{(void)EncodeResourcePackage(bad);});
  bad=p;bad.regions[0].name=std::string(1,static_cast<char>(0xff));
  Reject([&]{(void)EncodeResourcePackage(bad);});
  bad=p;bad.resources[0].bytes=kMaxPackagePayload;
  Reject([&]{(void)EncodeResourcePackage(bad);});
  bad=p;bad.resources[0].kind=static_cast<PackageKind>(0);
  Reject([&]{(void)EncodeResourcePackage(bad);});
  std::vector<PackageEntry> entries{{kPackageManifestEntry,encoded.size(),true}};
  for(std::size_t i=0;i<p.resources.size();++i)
    entries.push_back({PackagePayloadEntry(i),p.resources[i].bytes,true});
  std::reverse(entries.begin(),entries.end());
  ValidatePackageEntries(p,encoded.size(),entries);
  auto wrong=entries;wrong[0].name="../outside";
  Reject([&]{ValidatePackageEntries(p,encoded.size(),wrong);});
  wrong=entries;wrong[0]=wrong[1];
  Reject([&]{ValidatePackageEntries(p,encoded.size(),wrong);});
  wrong=entries;wrong[0].storedRegular=false;
  Reject([&]{ValidatePackageEntries(p,encoded.size(),wrong);});
  wrong=entries;++wrong[0].bytes;
  Reject([&]{ValidatePackageEntries(p,encoded.size(),wrong);});
  wrong=entries;wrong.pop_back();
  Reject([&]{ValidatePackageEntries(p,encoded.size(),wrong);});
  std::vector<InstalledPackageResource> local{
      {PackageKind::Map,"CoMaps","Estonia","261105",100,hash},
      {PackageKind::Overview,"EOX","world","2024",700,hash}};
  auto const review=ReviewPackageImport(p,local);
  Check(review.actions==std::vector<PackageImportAction>{PackageImportAction::VerifyExisting,
      PackageImportAction::Install,PackageImportAction::Conflict} &&
      review.newBytes==5000000000ULL && review.hasConflict,"Import preflight conflict and size");
  local.push_back(local.front());
  Reject([&]{(void)ReviewPackageImport(p,local);});
  std::stop_source stop;stop.request_stop();
  bool cancelled=false;
  try {(void)ReviewPackageImport(p,{},stop.get_token());}
  catch(std::runtime_error const &) {cancelled=true;}
  Check(cancelled,"Import review cancellation");
  // Regional import selection: one shared DEM tile, independent product
  // metadata, missing region/product pairs and no implicit overview.
  auto regional=p;
  regional.resources.push_back({PackageKind::Dem30Metadata,"Copernicus","dataset.esd",
      "2021","Copernicus DEM","Copernicus",80,hash,{0,1}});
  std::vector<std::uint32_t> const both{0,1},finland{1},estonia{0};
  auto const selected=SelectRegionalPackageResources(regional,both,true,true,true);
  Check(selected.maps==std::vector<std::size_t>{0} &&
        selected.dem30==std::vector<std::size_t>{1} && selected.dem90.empty() &&
        selected.dem30Metadata==3 && !selected.dem90Metadata &&
        selected.payloadBytes==5000000180ULL &&
        selected.missing==std::vector<RegionalPackageSelection::Missing>{
          {0,PackageKind::Dem90},{1,PackageKind::Map},{1,PackageKind::Dem90}},
        "Regional selection deduplicates shared tile and counts metadata once");
  auto const onlyFine=SelectRegionalPackageResources(regional,finland,false,true,false);
  Check(onlyFine.maps.empty() && onlyFine.dem30==std::vector<std::size_t>{1} &&
        onlyFine.payloadBytes==5000000080ULL && onlyFine.missing.empty(),
        "Explicit subset excludes maps and overview");
  auto const absent=SelectRegionalPackageResources(regional,finland,true,false,false);
  Check(absent.maps.empty() && absent.payloadBytes==0 &&
        absent.missing==std::vector<RegionalPackageSelection::Missing>{{1,PackageKind::Map}},
        "Missing selected map is reported without automatic download");
  Reject([&]{(void)SelectRegionalPackageResources(regional,{},true,false,false);});
  Reject([&]{(void)SelectRegionalPackageResources(regional,both,false,false,false);});
  std::vector<std::uint32_t> const duplicate{0,0},reversed{1,0},outside{2};
  for(auto const & invalid:{duplicate,reversed,outside})
    Reject([&]{(void)SelectRegionalPackageResources(regional,invalid,true,false,false);});
  Reject([&]{(void)SelectRegionalPackageResources(p,both,false,true,false);});
  bad=regional;bad.resources.back().version="wrong";
  Reject([&]{(void)SelectRegionalPackageResources(bad,both,false,true,false);});
  bad=regional;bad.resources.back().regions={0};
  Reject([&]{(void)SelectRegionalPackageResources(bad,both,false,true,false);});
  bad=regional;bad.resources[1].provider="Unknown";
  Reject([&]{(void)SelectRegionalPackageResources(bad,both,false,true,false);});
  bad=regional;bad.resources[0].key="Finland";
  Reject([&]{(void)SelectRegionalPackageResources(bad,estonia,true,false,false);});
  cancelled=false;
  try {(void)SelectRegionalPackageResources(regional,both,true,true,true,stop.get_token());}
  catch(std::runtime_error const &) {cancelled=true;}
  Check(cancelled,"Regional selection cancellation");
  std::cout<<"Resource package manifest checks passed\n";
}
