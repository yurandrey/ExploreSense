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
  std::cout<<"Resource package manifest checks passed\n";
}
