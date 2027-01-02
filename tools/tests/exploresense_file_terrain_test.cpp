// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_platform/file_terrain.hpp"
#include "exploresense_platform/file_resource_package.hpp"
#include "exploresense_platform/workspace_layout.hpp"
#include "terrain/terrain_copernicus_surface.hpp"
#include "portable_hash/sha256.hpp"
#include "exploresense_tiff_fixture.hpp"
#include "../portable-core/virtual_reference_network.hpp"

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <iterator>
#ifndef _WIN32
#include <fcntl.h>
#include <unistd.h>
#endif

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
  FlatGrid(TileKey key,double height,CopernicusProduct product=CopernicusProduct::Glo90)
    :m_key(key),m_height(height),m_product(product) {}
  Datum GetDatum() const override { return Datum::Egm2008; }
  std::size_t Rows() const override { return CopernicusRows(m_product); }
  std::size_t Columns() const override { return CopernicusColumns(m_product,m_key); }
  double LatitudeAt(std::size_t row) const override
  { return m_key.South()+1-static_cast<double>(row)/static_cast<double>(Rows()-1); }
  double LongitudeAt(std::size_t col) const override
  { return m_key.West()+static_cast<double>(col)/static_cast<double>(Columns()-1); }
  double HeightAt(std::size_t,std::size_t) const override { return m_height; }
private:
  TileKey m_key;
  double m_height;
  CopernicusProduct m_product;
};
}
int main()
{
  Temp temp;
  {
    namespace api=exploresense::api;
    auto const parent=fs::canonical(temp.path);
    auto const mapPath=parent/"selected.mwm";
    std::string const payload="synthetic map bytes";
    {std::ofstream out(mapPath,std::ios::binary);out<<payload;}
    auto const validator=[&](fs::path const & path){
      std::ifstream in(path,std::ios::binary);
      std::string bytes((std::istreambuf_iterator<char>(in)),std::istreambuf_iterator<char>());
      return bytes==payload;
    };
    MapArchiveFile const map{"Region A",mapPath,261105,payload.size(),validator};
    MapArchiveFile const unrelated{"Region C",mapPath,261105,payload.size(),validator};
    std::array<MapArchiveFile,2> const maps{map,unrelated};
    std::array<api::PackageRegion,2> const regions{
        api::PackageRegion{"Region B","B"},api::PackageRegion{"Region A","A"}};
    auto const target=parent/"maps.espack";
    auto const result=ExportSelectedMapArchive(target,regions,maps,{},261105);
    Check(result.publication==TerrainPublication::Published &&
          result.missing==std::vector<std::string>{"Region B"} &&
          result.payloadBytes==payload.size(),"Map export selected current resource only");
    auto const archive=OpenResourceArchiveFile(target);
    Check(archive.Manifest().resources.size()==1 &&
          archive.Manifest().resources.front().key=="Region A",
          "Map export excludes unrelated region");
#ifndef _WIN32
    // Exercise document-descriptor I/O, including retained ownership
    // after the caller closes the original and nonseekable rejection.
    auto const doc=parent/"document.espack";
    int fd=open(doc.c_str(),O_RDWR|O_CREAT|O_EXCL|O_CLOEXEC,0600);
    Check(fd>=0,"Open new document");
    auto const docSource=[&](std::size_t index,std::uint64_t offset,std::span<std::uint8_t> out){
      Check(index==0 && offset<=payload.size() && out.size()<=payload.size()-offset,
          "Descriptor source range");
      std::copy_n(payload.data()+static_cast<std::size_t>(offset),out.size(),out.data());
    };
    Check(lseek(fd,7,SEEK_SET)==7,"Set caller descriptor position");
    auto const docBytes=WriteResourceArchiveDescriptor(fd,archive.Manifest(),docSource);
    Check(docBytes==api::ResourceZipSize(archive.Manifest()) &&
        fs::file_size(doc)==docBytes && lseek(fd,0,SEEK_CUR)==7,
        "Verified descriptor output without changing caller position");
    Reject([&]{(void)WriteResourceArchiveDescriptor(fd,archive.Manifest(),docSource);},
        "Refuse nonempty document without truncation");
    Check(fs::file_size(doc)==docBytes,"Existing document preserved");
    auto const docArchive=OpenResourceArchiveDescriptor(fd);
    Check(lseek(fd,0,SEEK_CUR)==7 && close(fd)==0,"Original descriptor remains owned by caller");
    docArchive.VerifyAll();
    Check(docArchive.Manifest()==archive.Manifest(),"Duplicated descriptor stays usable");
    auto docDestination=map;docDestination.path=parent/"descriptor-import.mwm";
    Check(ImportMapArchiveFile(docDestination,docArchive,0)==TerrainPublication::Published,
        "Import from descriptor without archive copy");
    // The reviewed document worker can prepare a new map, close its
    // descriptor, then hand only a verified stage to the owner thread.
    auto pinnedDestination=map;
    pinnedDestination.path=parent/"pinned-document.mwm";
    pinnedDestination.catalogPin="trusted fixture checksum";
    auto const pin=portable_hash::Sha256(api::EncodeResourcePackage(archive.Manifest()));
    auto badPin=pin;badPin[0]^=1;
    fd=open(doc.c_str(),O_RDONLY|O_CLOEXEC);
    Check(fd>=0,"Reopen reviewed document");
    Reject([&]{(void)StageMapArchiveDescriptor(pinnedDestination,fd,badPin,0);},
        "Changed document manifest rejected before staging");
    Reject([&]{(void)StageMapArchiveDescriptor(pinnedDestination,fd,pin,1);},
        "Invalid document record rejected");
    bool checkedCatalog=false;
    auto cancellable=pinnedDestination;
    cancellable.verify=[&](fs::path const & path){checkedCatalog=true;return validator(path);};
    Reject([&]{(void)StageMapArchiveDescriptor(cancellable,fd,pin,0,{},[&]{
      if(checkedCatalog) throw std::runtime_error("Cancelled after catalog verification");
    });},"Cancelled verified document stage");
    Check(checkedCatalog && !fs::exists(pinnedDestination.path),"No publication after cancellation");
    for(auto const & entry:fs::directory_iterator(parent))
      Check(!entry.path().filename().string().starts_with(".espack-stage-"),"Document stage cleanup");
    auto preparedDocument=StageMapArchiveDescriptor(pinnedDestination,fd,pin,0);
    Check(close(fd)==0 && !fs::exists(pinnedDestination.path),"Prepared document releases source");
    Check(PublishPreparedMapArchive(std::move(preparedDocument),pinnedDestination)==TerrainPublication::Published &&
        validator(pinnedDestination.path),"Owner publishes independently verified document stage");
    int pipes[2]{};
    Check(pipe(pipes)==0,"Create nonseekable document fixture");
    Reject([&]{(void)OpenResourceArchiveDescriptor(pipes[0]);},"Reject nonseekable descriptor");
    Reject([&]{(void)WriteResourceArchiveDescriptor(pipes[1],archive.Manifest(),docSource);},
        "Reject pipe output");
    close(pipes[0]);close(pipes[1]);
    Reject([&]{(void)OpenResourceArchiveDescriptor(-1);},"Reject invalid descriptor");
    auto const partial=parent/"partial-document.espack";
    fd=open(partial.c_str(),O_RDWR|O_CREAT|O_EXCL|O_CLOEXEC,0600);
    Check(fd>=0,"Open cancellable new document");
    std::stop_source docStop;
    Reject([&]{(void)WriteResourceArchiveDescriptor(fd,archive.Manifest(),
        [&](std::size_t index,std::uint64_t offset,std::span<std::uint8_t> out){
          docSource(index,offset,out);docStop.request_stop();
        },docStop.get_token());},"Cancelled document output");
    Reject([&]{(void)OpenResourceArchiveDescriptor(fd);},"Partial document rejected");
    Check(close(fd)==0,"Close partial document");
    fs::remove(partial); // provider owner discards its own new document
    fd=open(partial.c_str(),O_RDWR|O_CREAT|O_EXCL|O_CLOEXEC,0600);
    Check(fd>=0,"Open callback-cancellable output");
    bool wrotePayload=false;
    Reject([&]{(void)WriteResourceArchiveDescriptor(fd,archive.Manifest(),
        [&](std::size_t index,std::uint64_t offset,std::span<std::uint8_t> out){
          docSource(index,offset,out);wrotePayload=true;
        },{},[&]{if(wrotePayload) throw std::runtime_error("Cancel output");});},
        "Descriptor callback cancels after payload read");
    Check(wrotePayload && close(fd)==0,"Caller owns cancelled output");
    fs::remove(partial);
    fd=open(partial.c_str(),O_RDWR|O_CREAT|O_EXCL|O_CLOEXEC,0600);
    Check(fd>=0,"Open final verification cancellation fixture");
    bool reachedCompleteSize=false;
    Reject([&]{(void)WriteResourceArchiveDescriptor(fd,archive.Manifest(),docSource,{},[&]{
      if(fs::file_size(partial)==docBytes)
      {
        reachedCompleteSize=true;
        throw std::runtime_error("Cancel before verified success");
      }
    });},"Complete byte count does not bypass cancellation");
    Check(reachedCompleteSize && close(fd)==0,"Caller discards unqualified full-size output");
    fs::remove(partial);
#endif
    auto destination=map;destination.path=parent/"imported.mwm";
    Check(ImportMapArchiveFile(destination,archive,0)==TerrainPublication::Published &&
          ImportMapArchiveFile(destination,archive,0)==TerrainPublication::AlreadyExists,
          "Verified map publication and repeat");
    // Prepare on worker-compatible API, publish separately with a fresh
    // catalog pin. Unpublished stages are not visible as installed maps.
    auto split=map;split.path=parent/"split.mwm";split.catalogPin="trusted fixture checksum";
    {
      auto prepared=StageMapArchiveFile(split,archive,0);
      Check(!fs::exists(split.path),"Worker stage does not publish");
      auto stale=split;stale.catalogPin="changed catalog";
      Reject([&]{(void)PublishPreparedMapArchive(std::move(prepared),stale);},"Reject stale catalog pin");
      Check(!fs::exists(split.path),"Stale stage leaves no installed map");
    }
    {
      auto prepared=StageMapArchiveFile(split,archive,0);
      std::stop_source cancelled;cancelled.request_stop();
      Reject([&]{(void)PublishPreparedMapArchive(std::move(prepared),split,cancelled.get_token());},
          "Cancelled prepared map");
      Check(!fs::exists(split.path),"Cancelled stage leaves no installed map");
    }
    {
      auto prepared=StageMapArchiveFile(split,archive,0);
      {std::ofstream out(split.path,std::ios::binary);out<<"other";}
      Reject([&]{(void)PublishPreparedMapArchive(std::move(prepared),split);},"Destination appeared");
      Check(fs::file_size(split.path)==5,"Late conflict preserved");
      fs::remove(split.path);
    }
    {
      auto prepared=StageMapArchiveFile(split,archive,0);
      Check(PublishPreparedMapArchive(std::move(prepared),split)==TerrainPublication::Published &&
          validator(split.path),"Publish verified prepared map");
    }
    for(auto const & entry:fs::directory_iterator(parent))
      Check(!entry.path().filename().string().starts_with(".espack-stage-"),"Prepared stages cleaned");
    auto wrong=destination;wrong.path=parent/"wrong.mwm";wrong.version++;
    Reject([&]{(void)ImportMapArchiveFile(wrong,archive,0);},"Wrong map version");
    wrong=destination;wrong.path=parent/"wrong.mwm";wrong.regionId="Region B";
    Reject([&]{(void)ImportMapArchiveFile(wrong,archive,0);},"Wrong map identity");
    wrong=destination;wrong.path=parent/"wrong.mwm";
    wrong.verify=[](fs::path const &){return false;};
    Reject([&]{(void)ImportMapArchiveFile(wrong,archive,0);},"Independent catalog check required");
    Check(!fs::exists(wrong.path),"Rejected map never published");
    {std::ofstream out(destination.path,std::ios::binary|std::ios::trunc);out<<"conflict";}
    Reject([&]{(void)ImportMapArchiveFile(destination,archive,0);},"Existing map conflict");
    Check(fs::file_size(destination.path)==8,"Existing conflicting map preserved");
    auto badMap=map;badMap.verify=[](fs::path const &){return false;};
    std::array<MapArchiveFile,1> const badMaps{badMap};
    Reject([&]{(void)ExportSelectedMapArchive(parent/"bad-map.espack",regions,badMaps,{},261105);},
        "Export rejects map failing trusted catalog check");
    Check(!fs::exists(parent/"bad-map.espack"),"Invalid map export not published");
  }
  {
    auto const workspace=WorkspaceLayout::Initialize(fs::canonical(temp.path));
    Check(workspace.Root()==fs::canonical(temp.path)/"ExploreSense","Workspace root");
    for(auto section:WorkspaceLayout::Sections())
      Check(fs::is_directory(workspace.Directory(section)),"Workspace section created");
    Check(workspace.Directory(WorkspaceSection::Maps)==workspace.Root()/"local"/"maps",
        "Maps are local transferable resources");
    Check(workspace.Directory(WorkspaceSection::ResourceRequests)==workspace.Root()/"sync"/"resources",
        "Only resource requests are synchronized");
    Check(workspace.SyncRoot()==workspace.Root()/"sync" &&
          workspace.LocalRoot()==workspace.Root()/"local","Separate sync/local trees");
    auto const keep=workspace.Directory(WorkspaceSection::Notes)/"keep.md";
    { std::ofstream out(keep);out<<"user note"; }
    (void)WorkspaceLayout::Initialize(fs::canonical(temp.path));
    Check(fs::file_size(keep)==9,"Workspace initialization preserves existing files");
    auto const conflict=workspace.Directory(WorkspaceSection::Imagery);
    fs::remove(conflict);
    { std::ofstream out(conflict);out<<"existing"; }
    Reject([&]{(void)WorkspaceLayout::Initialize(fs::canonical(temp.path));},
        "Workspace refuses file/directory collision");
    Check(fs::is_regular_file(conflict) && fs::file_size(conflict)==8,
        "Workspace collision never overwrites existing data");
    fs::remove(conflict);
    (void)WorkspaceLayout::Initialize(fs::canonical(temp.path));
    Reject([&]{(void)WorkspaceLayout::Initialize(fs::path("relative"));},
        "Workspace requires trusted absolute parent");
  }
  auto const root=temp.path/"dem";
  fs::create_directory(root);
  auto const manifest=CopernicusManifest::Create(CopernicusProduct::Glo90,
      CopernicusLayout::ClosedDged,u"fixture",u"synthetic test",32*1024*1024);
  TileKey const key(60,24),other(60,25);
  FlatGrid grid(key,123.4);
  Check(InitializeTerrainDataset(root,manifest)==TerrainPublication::Published,"Initialize ESD4");
  Check(InitializeTerrainDataset(root,manifest)==TerrainPublication::AlreadyExists,"No overwrite manifest");
  auto const identity=[&] {
    auto directory=std::make_shared<FileTerrainDirectory>(root);
    return CopernicusCatalog(directory,0).ContentIdentity();
  };
  auto const emptyIdentity=identity();
  Check(PublishTerrainTile(root,key,grid)==TerrainPublication::Published,"Publish EST4");
  Check(PublishTerrainTile(root,key,FlatGrid(key,999))==TerrainPublication::AlreadyExists,
        "Existing tile never overwritten");
  auto const populatedIdentity=identity();
  Check(populatedIdentity!=emptyIdentity && identity()==populatedIdentity,"Content identity changes on publication, stable on reopen");
  {
    namespace api=exploresense::api;
    auto const parent=fs::canonical(temp.path);
    auto const archivePath=parent/"selected.espack";
    // Fixture is small; production exporter uses immutable positional reads.
    std::vector<std::uint8_t> record(static_cast<std::size_t>(fs::file_size(root/key.RecordName())));
    {
      std::ifstream in(root/key.RecordName(),std::ios::binary);
      in.read(reinterpret_cast<char *>(record.data()),static_cast<std::streamsize>(record.size()));
      Check(static_cast<bool>(in),"Read encoded fixture");
    }
    auto const & meta=manifest.Bytes();
    api::ResourcePackage selection{portable_hash::Sha256(meta),261105,{{"Region","Region"}},
        {{api::PackageKind::Dem90,"Copernicus",key.RecordName(),"fixture","Copernicus DEM",
            "Copernicus",record.size(),portable_hash::Sha256(record),{0}},
         {api::PackageKind::Dem90Metadata,"Copernicus","dataset.esd","fixture","Copernicus DEM",
            "Copernicus",meta.size(),portable_hash::Sha256(meta),{0}}}};
    auto const source=[&](std::size_t index,std::uint64_t offset,std::span<std::uint8_t> out){
      auto const & data=index==0?record:meta;
      std::copy_n(data.data()+static_cast<std::size_t>(offset),out.size(),out.data());
    };
    Check(ExportResourceArchiveFile(archivePath,selection,source)==TerrainPublication::Published,
          "Publish selected archive");
    Check(ExportResourceArchiveFile(archivePath,selection,source)==TerrainPublication::AlreadyExists,
          "Export never replaces existing archive");
    auto const archive=OpenResourceArchiveFile(archivePath);
    Check(archive.Manifest()==selection,"Reopen actual archive manifest");
    std::array<NamedDemArchiveRegion,3> const selectedRegions{
        NamedDemArchiveRegion{{"Region B",{key,other}},"B"},
        NamedDemArchiveRegion{{"Region A",{key}},"A"},
        NamedDemArchiveRegion{{"Region C",{other}},"C"}};
    auto const regionalPath=parent/"regional.espack";
    auto const regional=ExportSelectedDemArchive(root,regionalPath,selectedRegions,
        CoveragePurpose::Interior,populatedIdentity,portable_hash::Sha256(meta),261105,
        "Copernicus DEM","Copernicus");
    Check(regional.publication==TerrainPublication::Published &&
        regional.plan.records.size()==1 && regional.plan.missingPrimary==std::vector<TileKey>{other},
        "Export actual selected regional DEM without unrelated records");
    auto const regionalArchive=OpenResourceArchiveFile(regionalPath);
    auto const & regionalManifest=regionalArchive.Manifest();
    std::vector<api::PackageRegion> const expectedRegions{
        {"Region A","A"},{"Region B","B"},{"Region C","C"}};
    Check(regionalManifest.regions==expectedRegions &&
        regionalManifest.resources.size()==2 &&
        regionalManifest.resources[0].regions==std::vector<std::uint32_t>{0,1} &&
        regionalManifest.resources[1].regions==std::vector<std::uint32_t>{0,1},
        "Regional archive retains actual shared memberships");
    Reject([&]{(void)ExportSelectedDemArchive(root,parent/"stale.espack",selectedRegions,
        CoveragePurpose::Interior,emptyIdentity,portable_hash::Sha256(meta),261105,
        "Copernicus DEM","Copernicus");},"Reject stale regional review");
    Check(!fs::exists(parent/"stale.espack"),"Stale review publishes nothing");
    auto const fineRoot=parent/"fine-source";
    fs::create_directory(fineRoot);
    auto const fineManifest=CopernicusManifest::Create(CopernicusProduct::Glo30,
        CopernicusLayout::ClosedDged,u"fixture",u"synthetic test",128*1024*1024);
    Check(InitializeTerrainDataset(fineRoot,fineManifest)==TerrainPublication::Published &&
        PublishTerrainTile(fineRoot,key,FlatGrid(key,456.2,CopernicusProduct::Glo30))==
            TerrainPublication::Published,"Prepare detailed DEM source");
    auto const fineIdentity=[&]{
      auto dir=std::make_shared<FileTerrainDirectory>(fineRoot);
      return CopernicusCatalog(dir,0).ContentIdentity();
    }();
    auto const fineReview=ReviewRegionalDemArchive(fineRoot,CopernicusProduct::Glo30,
        selectedRegions,CoveragePurpose::Interior);
    auto const coarseReview=ReviewRegionalDemArchive(root,CopernicusProduct::Glo90,
        selectedRegions,CoveragePurpose::Interior);
    Check(fineReview.catalogIdentity==fineIdentity && coarseReview.catalogIdentity==populatedIdentity &&
        fineReview.CanExport() && coarseReview.CanExport() &&
        fineReview.records.size()==1 && coarseReview.records.size()==1,
        "Independent metadata-only regional DEM reviews");
    Reject([&]{(void)ReviewRegionalDemArchive(root,CopernicusProduct::Glo30,
        selectedRegions,CoveragePurpose::Interior);},"Reject wrong product review");
    std::size_t reviewChecks=0;
    Reject([&]{(void)ReviewRegionalDemArchive(root,CopernicusProduct::Glo90,
        selectedRegions,CoveragePurpose::Interior,{},[&]{
          // Initial review + one per region + pre-lease directory check.
          // Cancel at the first catalog read while the lease is held.
          if(++reviewChecks==selectedRegions.size()+3) throw std::runtime_error("cancel review");
        });},"Review checkpoint cancellation during leased inventory");
    Check(reviewChecks==selectedRegions.size()+3,"Review reached leased inventory");
    // A review must release its cooperative lease on both success and
    // cancellation, so the subsequent actual export can acquire it.
    DemArchiveSource const fineSource{fineRoot,fineReview.catalogIdentity,"Copernicus DEM","Copernicus"};
    DemArchiveSource const coarseSource{root,coarseReview.catalogIdentity,"Copernicus DEM","Copernicus"};
    auto const combinedPath=parent/"both-products.espack";
    auto const combined=ExportCombinedDemArchive(fineSource,coarseSource,combinedPath,
        selectedRegions,CoveragePurpose::Interior,portable_hash::Sha256(meta),261105);
    Check(combined.publication==TerrainPublication::Published && combined.plans.size()==2 &&
        combined.plans[0].product==CopernicusProduct::Glo30 &&
        combined.plans[1].product==CopernicusProduct::Glo90,"Export both DEM products");
    auto const combinedArchive=OpenResourceArchiveFile(combinedPath);
    auto const & combinedResources=combinedArchive.Manifest().resources;
    Check(combinedArchive.Manifest().regions==expectedRegions && combinedResources.size()==4 &&
        combinedResources[0].kind==api::PackageKind::Dem30 &&
        combinedResources[1].kind==api::PackageKind::Dem90 &&
        combinedResources[0].key==combinedResources[1].key &&
        combinedResources[2].kind==api::PackageKind::Dem30Metadata &&
        combinedResources[3].kind==api::PackageKind::Dem90Metadata,
        "Combined package retains both tile resolutions and matching metadata");
    // Real encoded DEM plus independently validated synthetic MWM bytes.
    auto const mixedMapPath=parent/"mixed-source.mwm";
    std::string const mixedMapBytes="selected map content";
    {std::ofstream out(mixedMapPath,std::ios::binary);out<<mixedMapBytes;}
    MapArchiveFile const mixedMap{"Region A",mixedMapPath,261105,mixedMapBytes.size(),
      [&](fs::path const & file){
        std::ifstream in(file,std::ios::binary);
        std::string bytes((std::istreambuf_iterator<char>(in)),std::istreambuf_iterator<char>());
        return bytes==mixedMapBytes;
      }};
    std::array<MapArchiveFile,1> const mixedMaps{mixedMap};
    auto const mixedPath=parent/"mixed.espack";
    auto const mixedResult=ExportRegionalArchive(std::span<MapArchiveFile const>(mixedMaps),
        fineSource,coarseSource,mixedPath,selectedRegions,CoveragePurpose::Interior,
        portable_hash::Sha256(meta),261105);
    std::vector<std::string> const missingMaps{"Region B","Region C"};
    Check(mixedResult.publication==TerrainPublication::Published &&
        mixedResult.demPlans.size()==2 && mixedResult.mapBytes==mixedMapBytes.size() &&
        mixedResult.missingMaps==missingMaps,"Mixed export with unavailable maps");
    auto const mixedArchive=OpenResourceArchiveFile(mixedPath);
    auto const & mixedManifest=mixedArchive.Manifest();
    Check(mixedManifest.regions==expectedRegions && mixedManifest.resources.size()==5 &&
        mixedManifest.resources[0].kind==api::PackageKind::Map &&
        std::equal(combinedResources.begin(),combinedResources.end(),mixedManifest.resources.begin()+1),
        "Mixed archive retains one region table and unchanged DEM metadata");
    mixedArchive.VerifyAll();
    Check(mixedResult.manifestSha256==portable_hash::Sha256(api::EncodeResourcePackage(mixedManifest)) &&
        mixedResult.payloadBytes==api::ValidateResourcePackage(mixedManifest) &&
        mixedResult.payloadBytes>mixedResult.mapBytes,
        "Mixed export reports trusted manifest identity and total payload");
    Check(mixedResult.payloadBytes==mixedResult.mapBytes+fineReview.PayloadBytes()+coarseReview.PayloadBytes() &&
        mixedResult.demPlans[0].catalogIdentity==fineReview.catalogIdentity &&
        mixedResult.demPlans[1].catalogIdentity==coarseReview.catalogIdentity,
        "Reviewed logical payload and source identities match mixed export");
#ifndef _WIN32
    auto const mixedDocument=parent/"mixed-document.espack";
    int mixedFd=open(mixedDocument.c_str(),O_RDWR|O_CREAT|O_EXCL|O_CLOEXEC,0600);
    Check(mixedFd>=0,"Open mixed export document");
    auto const direct=ExportRegionalArchiveDescriptor(std::span<MapArchiveFile const>(mixedMaps),
        fineSource,coarseSource,mixedFd,selectedRegions,CoveragePurpose::Interior,
        portable_hash::Sha256(meta),261105);
    auto const directArchive=OpenResourceArchiveDescriptor(mixedFd);
    Check(close(mixedFd)==0,"Close original mixed document descriptor");
    Check(direct.publication==TerrainPublication::Published &&
        direct.missingMaps==mixedResult.missingMaps && direct.mapBytes==mixedResult.mapBytes &&
        direct.demPlans.size()==2 && directArchive.Manifest()==mixedManifest &&
        direct.manifestSha256==mixedResult.manifestSha256 &&
        direct.payloadBytes==mixedResult.payloadBytes,
        "Direct mixed descriptor export uses same canonical regional manifest");
    directArchive.VerifyAll();
    Check(fs::file_size(mixedDocument)==fs::file_size(mixedPath),
        "Direct mixed descriptor export exact file length");
#endif
    auto mixedDestination=mixedMap;mixedDestination.path=parent/"mixed-import.mwm";
    Check(ImportMapArchiveFile(mixedDestination,mixedArchive,0)==TerrainPublication::Published,
        "Import only map from mixed archive");
    auto const mixedDemTarget=parent/"mixed-import-dem";
    fs::create_directory(mixedDemTarget);
    Check(InitializeTerrainDataset(mixedDemTarget,manifest)==TerrainPublication::Published &&
        ImportTerrainArchiveRecord(mixedDemTarget,mixedArchive,2)==TerrainPublication::Published,
        "Import only GLO90 from mixed archive");
    auto const emptyFineRoot=parent/"empty-fine-source";
    fs::create_directory(emptyFineRoot);
    Check(InitializeTerrainDataset(emptyFineRoot,fineManifest)==TerrainPublication::Published,
        "Initialize unpopulated fine source");
    auto const emptyFineIdentity=[&]{
      auto dir=std::make_shared<FileTerrainDirectory>(emptyFineRoot);
      return CopernicusCatalog(dir,0).ContentIdentity();
    }();
    DemArchiveSource const emptyFine{emptyFineRoot,emptyFineIdentity,"Copernicus DEM","Copernicus"};
    auto const partialPath=parent/"mixed-missing.espack";
    auto const missingResult=ExportRegionalArchive(std::span<MapArchiveFile const>{},
        emptyFine,coarseSource,partialPath,selectedRegions,CoveragePurpose::Interior,
        portable_hash::Sha256(meta),261105);
    Check(missingResult.publication==TerrainPublication::Published &&
        missingResult.demPlans.size()==2 && missingResult.demPlans[0].records.empty() &&
        missingResult.missingMaps.size()==3 && missingResult.mapBytes==0 &&
        OpenResourceArchiveFile(partialPath).Manifest().resources.size()==2,
        "Missing selected products do not block installed coarse export");
    Reject([&]{(void)ExportRegionalArchive(std::span<MapArchiveFile const>{},
        emptyFine,std::nullopt,parent/"empty-mixed.espack",selectedRegions,CoveragePurpose::Interior,
        portable_hash::Sha256(meta),261105);},"No empty package published");
    Check(!fs::exists(parent/"empty-mixed.espack"),"Empty selection has no output");
    auto const combinedFineTarget=parent/"combined-fine";
    auto const combinedCoarseTarget=parent/"combined-coarse";
    fs::create_directory(combinedFineTarget);fs::create_directory(combinedCoarseTarget);
    Check(InitializeTerrainDataset(combinedFineTarget,fineManifest)==TerrainPublication::Published &&
        InitializeTerrainDataset(combinedCoarseTarget,manifest)==TerrainPublication::Published,
        "Initialize both destination datasets");
    std::array<std::size_t,1> const fineSelection{0},coarseSelection{1};
    Check(ImportSelectedDemArchive(combinedFineTarget,combinedArchive,fineSelection).state==
          DemBatchState::Complete &&
        ImportSelectedDemArchive(combinedCoarseTarget,combinedArchive,coarseSelection).state==
          DemBatchState::Complete,"Import resolutions independently from same archive");
    {
      auto dir=std::make_shared<FileTerrainDirectory>(combinedFineTarget);
      CopernicusCatalog catalog(dir,0);
      Check(catalog.ContentIdentity()==fineIdentity,"Fine product preserved exactly");
    }
    {
      auto dir=std::make_shared<FileTerrainDirectory>(combinedCoarseTarget);
      CopernicusCatalog catalog(dir,0);
      Check(catalog.ContentIdentity()==populatedIdentity,"Coarse product preserved exactly");
    }
    Reject([&]{(void)ExportCombinedDemArchive(coarseSource,std::nullopt,parent/"wrong-slot.espack",
        selectedRegions,CoveragePurpose::Interior,portable_hash::Sha256(meta),261105);},
        "Reject wrong combined product slot");
    Reject([&]{(void)ExportCombinedDemArchive(std::nullopt,std::nullopt,parent/"no-product.espack",
        selectedRegions,CoveragePurpose::Interior,portable_hash::Sha256(meta),261105);},
        "Reject empty combined product selection");
    auto const batchRoot=parent/"batch-dem";
    fs::create_directory(batchRoot);
    Check(InitializeTerrainDataset(batchRoot,manifest)==TerrainPublication::Published,
        "Initialize batch target");
    std::array<std::size_t,1> const batchSelection{0};
    std::array<std::size_t,2> const invalidBatch{0,1};
    Reject([&]{(void)ImportSelectedDemArchive(batchRoot,regionalArchive,invalidBatch);},
        "Batch rejects metadata index before publication");
    Check(!fs::exists(batchRoot/key.RecordName()),"Invalid batch leaves no new record");
    auto const batchResult=ImportSelectedDemArchive(batchRoot,regionalArchive,batchSelection);
    Check(batchResult.state==DemBatchState::Complete &&
        batchResult.published==std::vector<std::size_t>{0} &&
        batchResult.verifiedExisting.empty(),"Batch installs selected encoded tile");
    auto const repeatedBatch=ImportSelectedDemArchive(batchRoot,regionalArchive,batchSelection);
    Check(repeatedBatch.state==DemBatchState::Complete && repeatedBatch.published.empty() &&
        repeatedBatch.verifiedExisting==std::vector<std::size_t>{0},
        "Batch repeat verifies and skips installed tile");
    // Exercise two real records and a conflict later in the selection,
    // not merely the one-record batch path.
    auto const multiRoot=parent/"multi-source";
    fs::create_directory(multiRoot);
    Check(InitializeTerrainDataset(multiRoot,manifest)==TerrainPublication::Published &&
        PublishTerrainTile(multiRoot,key,FlatGrid(key,123.4))==TerrainPublication::Published &&
        PublishTerrainTile(multiRoot,other,FlatGrid(other,234.5))==TerrainPublication::Published,
        "Prepare two encoded records");
    auto const multiIdentity=[&]{
      auto dir=std::make_shared<FileTerrainDirectory>(multiRoot);
      return CopernicusCatalog(dir,0).ContentIdentity();
    }();
    auto const multiPath=parent/"multi.espack";
    auto const multiExport=ExportSelectedDemArchive(multiRoot,multiPath,selectedRegions,
        CoveragePurpose::Interior,multiIdentity,portable_hash::Sha256(meta),261105,
        "Copernicus DEM","Copernicus");
    Check(multiExport.publication==TerrainPublication::Published &&
        multiExport.plan.records.size()==2 && multiExport.plan.missingPrimary.empty(),
        "Export two selected records");
    auto const multiArchive=OpenResourceArchiveFile(multiPath);
    std::array<std::size_t,2> const multiIndices{0,1};
    auto const multiTarget=parent/"multi-target";
    fs::create_directory(multiTarget);
    Check(InitializeTerrainDataset(multiTarget,manifest)==TerrainPublication::Published,
        "Prepare two-record batch destination");
    auto const multiResult=ImportSelectedDemArchive(multiTarget,multiArchive,multiIndices);
    Check(multiResult.state==DemBatchState::Complete &&
        multiResult.published==std::vector<std::size_t>{0,1} &&
        multiResult.verifiedExisting.empty(),"Two-record batch publication");
    {
      auto dir=std::make_shared<FileTerrainDirectory>(multiTarget);
      CopernicusCatalog catalog(dir,0);
      Check(catalog.ContentIdentity()==multiIdentity,"Both records retained with exact dataset identity");
      auto const sample=catalog.Sample(other,10,10);
      Check(sample.IsAvailable() && std::abs(sample.heightMeters-234.5)<=0.100001,
          "Second record height within DEM quantization tolerance");
    }
    auto const cancelledBatchRoot=parent/"cancelled-batch";
    fs::create_directory(cancelledBatchRoot);
    Check(InitializeTerrainDataset(cancelledBatchRoot,manifest)==TerrainPublication::Published,
        "Prepare cancellation batch destination");
    std::stop_source batchStop;
    auto const cancelledBatch=ImportSelectedDemArchive(cancelledBatchRoot,multiArchive,multiIndices,
        batchStop.get_token(),[&]{
          if(fs::exists(cancelledBatchRoot/key.RecordName())) batchStop.request_stop();
          if(batchStop.stop_requested()) throw std::runtime_error("Cancelled by checkpoint");
        });
    Check(cancelledBatch.state==DemBatchState::Cancelled &&
        cancelledBatch.published==std::vector<std::size_t>{0} &&
        cancelledBatch.stoppedAt==1 && !fs::exists(cancelledBatchRoot/other.RecordName()),
        "Cancellation between publications preserves completed prefix");
    auto const resumedBatch=ImportSelectedDemArchive(cancelledBatchRoot,multiArchive,multiIndices);
    Check(resumedBatch.state==DemBatchState::Complete &&
        resumedBatch.verifiedExisting==std::vector<std::size_t>{0} &&
        resumedBatch.published==std::vector<std::size_t>{1},
        "Cancelled batch resumes with verified prefix");
    auto const lateConflict=parent/"late-conflict";
    fs::create_directory(lateConflict);
    Check(InitializeTerrainDataset(lateConflict,manifest)==TerrainPublication::Published &&
        PublishTerrainTile(lateConflict,other,FlatGrid(other,888))==TerrainPublication::Published,
        "Prepare later conflicting record");
    Reject([&]{(void)ImportSelectedDemArchive(lateConflict,multiArchive,multiIndices);},
        "Later conflict fails whole preflight");
    Check(!fs::exists(lateConflict/key.RecordName()),"No first record published on preflight conflict");
    {
      auto dir=std::make_shared<FileTerrainDirectory>(lateConflict);
      CopernicusCatalog catalog(dir,0);
      Check(catalog.Sample(other,10,10).heightMeters==888,"Later conflict preserved");
    }
    // A valid container hash is not proof of the inner DEM format.
    // Malform the second native record but recompute its outer digest.
    auto malformedManifest=multiArchive.Manifest();
    std::vector<std::vector<std::uint8_t>> malformedPayload(malformedManifest.resources.size());
    for(std::size_t i=0;i<malformedPayload.size();++i)
      multiArchive.CopyVerified(i,[&](std::span<std::uint8_t const> bytes){
        malformedPayload[i].insert(malformedPayload[i].end(),bytes.begin(),bytes.end());
      });
    malformedPayload[1][0]^=1;
    malformedManifest.resources[1].digest=portable_hash::Sha256(malformedPayload[1]);
    auto const malformedPath=parent/"malformed-native.espack";
    Check(ExportResourceArchiveFile(malformedPath,malformedManifest,
        [&](std::size_t index,std::uint64_t offset,std::span<std::uint8_t> bytes){
          std::copy_n(malformedPayload[index].data()+static_cast<std::size_t>(offset),
              bytes.size(),bytes.data());
        })==TerrainPublication::Published,"Create valid container with invalid second native record");
    auto const malformedArchive=OpenResourceArchiveFile(malformedPath);
    auto const partialTarget=parent/"partial-target";
    fs::create_directory(partialTarget);
    Check(InitializeTerrainDataset(partialTarget,manifest)==TerrainPublication::Published,
        "Prepare partial import target");
    auto const partialResult=ImportSelectedDemArchive(partialTarget,malformedArchive,multiIndices);
    Check(partialResult.state==DemBatchState::Failed &&
        partialResult.published==std::vector<std::size_t>{0} &&
        partialResult.stoppedAt==std::optional<std::size_t>{1} && !partialResult.error.empty(),
        "Native validation failure reports precise partial result");
    Check(fs::exists(partialTarget/key.RecordName()) && !fs::exists(partialTarget/other.RecordName()),
        "Invalid second record not published; first retained");
    auto const repairedBatch=ImportSelectedDemArchive(partialTarget,multiArchive,multiIndices);
    Check(repairedBatch.state==DemBatchState::Complete &&
        repairedBatch.verifiedExisting==std::vector<std::size_t>{0} &&
        repairedBatch.published==std::vector<std::size_t>{1},
        "Correct archive resumes partial import without duplicates");
    auto const target=parent/"archive-dem";
    fs::create_directory(target);
    Check(InitializeTerrainDataset(target,manifest)==TerrainPublication::Published,
          "Initialize archive target");
    Check(ImportTerrainArchiveRecord(target,archive,0)==TerrainPublication::Published,
          "Import encoded DEM from archive");
    Check(ImportTerrainArchiveRecord(target,archive,0)==TerrainPublication::AlreadyExists,
          "Verify identical archive import without duplicates");
    {
      auto dir=std::make_shared<FileTerrainDirectory>(target);
      CopernicusCatalog catalog(dir,0);
      Check(catalog.ContentIdentity()==populatedIdentity &&
          std::abs(catalog.Sample(key,10,10).heightMeters-123.4)<1e-8,
          "Archive import preserves identity and height");
    }
    Reject([&]{(void)ImportTerrainArchiveRecord(target,archive,1);},"Metadata cannot import as tile");
    auto const wrongTarget=parent/"archive-wrong";
    fs::create_directory(wrongTarget);
    auto const wrongManifest=CopernicusManifest::Create(CopernicusProduct::Glo90,
        CopernicusLayout::ClosedDged,u"other release",u"synthetic test",32*1024*1024);
    Check(InitializeTerrainDataset(wrongTarget,wrongManifest)==TerrainPublication::Published,
          "Initialize incompatible archive target");
    Reject([&]{(void)ImportTerrainArchiveRecord(wrongTarget,archive,0);},"Incompatible archive binding");
    Check(!fs::exists(wrongTarget/key.RecordName()),"No incompatible record published");
    // Same elevation model with a different device quota. The source
    // envelope is verified and only its manifest binding changes.
    auto const quotaTarget=parent/"different-quota";
    fs::create_directory(quotaTarget);
    auto const quotaManifest=CopernicusManifest::Create(CopernicusProduct::Glo90,
        CopernicusLayout::ClosedDged,u"fixture",u"synthetic test",64*1024*1024);
    Check(quotaManifest.Binding()!=manifest.Binding() &&
          SameCopernicusModel(quotaManifest,manifest),"Quota does not change DEM model");
    Check(InitializeTerrainDataset(quotaTarget,quotaManifest)==TerrainPublication::Published,
        "Initialize different local quota");
    auto const quotaBatch=ImportSelectedDemArchive(quotaTarget,multiArchive,multiIndices);
    Check(quotaBatch.state==DemBatchState::Complete && quotaBatch.published.size()==2,
        "Import batch across different quotas");
    {
      auto dir=std::make_shared<FileTerrainDirectory>(quotaTarget);
      CopernicusCatalog catalog(dir,0);
      catalog.VerifyAll();
      Check(catalog.Manifest().Budget()==quotaManifest.Budget() &&
          catalog.Coverage().tiles.size()==2 &&
          std::abs(catalog.Sample(key,10,10).heightMeters-123.4)<1e-8,
          "Destination retains local quota and native heights");
    }
    auto const quotaRepeat=ImportSelectedDemArchive(quotaTarget,multiArchive,multiIndices);
    Check(quotaRepeat.state==DemBatchState::Complete && quotaRepeat.verifiedExisting.size()==2 &&
        quotaRepeat.published.empty(),"Cross-quota repeat verifies original bytes");
    Check(ImportTerrainArchiveRecord(quotaTarget,archive,0)==TerrainPublication::AlreadyExists,
        "Single cross-quota repeat verifies original bytes");
    // Invalid source binding cannot be repaired merely by rebinding.
    auto invalidBinding=selection;
    record[12]^=1;
    invalidBinding.resources[0].digest=portable_hash::Sha256(record);
    auto const invalidBindingPath=parent/"wrong-binding.espack";
    Check(ExportResourceArchiveFile(invalidBindingPath,invalidBinding,source)==
        TerrainPublication::Published,"Valid ZIP with false source binding");
    record[12]^=1;
    auto const invalidBindingArchive=OpenResourceArchiveFile(invalidBindingPath);
    auto const freshQuota=parent/"fresh-quota";
    fs::create_directory(freshQuota);
    Check(InitializeTerrainDataset(freshQuota,quotaManifest)==TerrainPublication::Published,
        "Initialize fresh quota target");
    Reject([&]{(void)ImportTerrainArchiveRecord(freshQuota,invalidBindingArchive,0);},
        "Wrong source binding is never repaired");
    Check(!fs::exists(freshQuota/key.RecordName()),"Invalid binding leaves no tile");
    auto const failurePath=parent/"failed.espack";
    record[0]^=1;
    Reject([&]{(void)ExportResourceArchiveFile(failurePath,selection,source);},"Changed export input");
    Check(!fs::exists(failurePath),"Failed export not published");
    record[0]^=1;
    std::stop_source archiveStop;archiveStop.request_stop();
    Reject([&]{(void)ExportResourceArchiveFile(failurePath,selection,source,archiveStop.get_token());},
          "Cancelled export");
    for(auto const & entry:fs::directory_iterator(parent))
      Check(!entry.path().filename().string().starts_with(".espack-stage-"),"No orphan archive stage");
    auto const conflictingTarget=parent/"archive-conflict";
    fs::create_directory(conflictingTarget);
    Check(InitializeTerrainDataset(conflictingTarget,manifest)==TerrainPublication::Published &&
          PublishTerrainTile(conflictingTarget,key,FlatGrid(key,888))==TerrainPublication::Published,
          "Initialize archive conflict");
    Reject([&]{(void)ImportTerrainArchiveRecord(conflictingTarget,archive,0);},"Archive conflict not replaced");
    {
      auto dir=std::make_shared<FileTerrainDirectory>(conflictingTarget);
      CopernicusCatalog catalog(dir,0);
      Check(catalog.Sample(key,10,10).heightMeters==888,"Conflicting installed data preserved");
    }
  }
  {
    // A second trusted filesystem workspace simulates offline transfer.
    auto const parent=temp.path/"other-device";
    fs::create_directory(parent);
    auto const layout=WorkspaceLayout::Initialize(fs::canonical(parent));
    auto const destination=layout.Directory(WorkspaceSection::Dem)/"fixture";
    fs::create_directory(destination);
    Check(InitializeTerrainDataset(destination,manifest)==TerrainPublication::Published,
          "Prepare same manifest on offline destination");
    Check(CopyTerrainRecord(root,destination,key)==TerrainPublication::Published,
          "Offline encoded DEM transfer");
    {
      auto dir=std::make_shared<FileTerrainDirectory>(destination);
      CopernicusCatalog catalog(dir,0);
      Check(catalog.ContentIdentity()==populatedIdentity,"Transfer preserves catalog content identity");
      Check(std::abs(catalog.Sample(key,10,10).heightMeters-123.4)<1e-8,
            "Transferred data immediately usable");
    }
    Check(CopyTerrainRecord(root,destination,key)==TerrainPublication::AlreadyExists,
          "Verified repeat transfer is idempotent");
    Check(identity()==populatedIdentity,"Transfer preserves source");
    Reject([&]{(void)CopyTerrainRecord(root,root,key);},"Reject same dataset transfer");
    Reject([&]{(void)CopyTerrainRecord(root,destination,other);},"Missing source tile");
    std::stop_source copyStop;copyStop.request_stop();
    Reject([&]{(void)CopyTerrainRecord(root,destination,key,copyStop.get_token());},
          "Cancelled transfer");
    auto const mismatch=layout.Directory(WorkspaceSection::Dem)/"mismatch";
    fs::create_directory(mismatch);
    auto const another=CopernicusManifest::Create(CopernicusProduct::Glo90,
        CopernicusLayout::ClosedDged,u"other release",u"synthetic test",32*1024*1024);
    Check(InitializeTerrainDataset(mismatch,another)==TerrainPublication::Published,
          "Prepare different manifest");
    Reject([&]{(void)CopyTerrainRecord(root,mismatch,key);},"Reject differing manifest");
    Check(!fs::exists(mismatch/key.RecordName()),"Manifest conflict leaves destination untouched");
    auto const conflictRoot=layout.Directory(WorkspaceSection::Dem)/"conflict";
    fs::create_directory(conflictRoot);
    Check(InitializeTerrainDataset(conflictRoot,manifest)==TerrainPublication::Published &&
          PublishTerrainTile(conflictRoot,key,FlatGrid(key,888))==TerrainPublication::Published,
          "Prepare conflicting record");
    Reject([&]{(void)CopyTerrainRecord(root,conflictRoot,key);},"Reject differing record");
    {
      auto dir=std::make_shared<FileTerrainDirectory>(conflictRoot);
      CopernicusCatalog catalog(dir,0);
      Check(catalog.Sample(key,10,10).heightMeters==888,"Conflict preserves destination data");
    }
    { std::ofstream stage(mismatch/".tile-test.tmp");stage<<"interrupted"; }
    { std::ofstream stage(destination/".tile-test.tmp");stage<<"interrupted"; }
    Reject([&]{(void)CopyTerrainRecord(root,destination,key);},"Review interrupted stage before copy");
    fs::remove(destination/".tile-test.tmp");
    // A corrupted copied payload is not accepted as an existing match.
    {
      std::fstream file(destination/key.RecordName(),std::ios::in|std::ios::out|std::ios::binary);
      file.seekg(-1,std::ios::end);
      auto const byte=file.get();
      file.seekp(-1,std::ios::end);file.put(static_cast<char>(byte^1));
    }
    Reject([&]{(void)CopyTerrainRecord(root,destination,key);},"Damaged destination not accepted");
    auto const emptyTarget=layout.Directory(WorkspaceSection::Dem)/"empty";
    fs::create_directory(emptyTarget);
    Check(InitializeTerrainDataset(emptyTarget,manifest)==TerrainPublication::Published,"Empty target");
    Reject([&]{(void)CopyTerrainRecord(destination,emptyTarget,key);},"Damaged source rejected");
    Check(!fs::exists(emptyTarget/key.RecordName()),"Corrupt staged copy never published");
    Check(identity()==populatedIdentity,"Rejected copies leave original dataset unchanged");
  }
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
  // Trusted logical provider catalog and real streamed file import.
  using namespace exploresense::api;
  using namespace exploresense::test;
  auto const aws=temp.path/"aws";
  fs::create_directory(aws);
  auto const awsManifest=CopernicusManifest::Create(CopernicusProduct::Glo90,
      CopernicusLayout::CroppedCog,u"2021 AWS",
      u"produced using Copernicus WorldDEM-90 \u00a9 DLR e.V. 2010-2014 and \u00a9 Airbus Defence and Space GmbH 2014-2018 "
      u"provided under COPERNICUS by the European Union and ESA; all rights reserved. "
      u"Source: https://registry.opendata.aws/copernicus-dem/",32*1024*1024);
  TileKey const polar(85,30),absent(85,31);
  auto const resource=CopernicusAwsResource(CopernicusProduct::Glo90,polar);
  Check(resource.provider=="copernicus-aws-90" &&
      resource.key=="2021-Copernicus_DSM_COG_30_N85_00_E030_00_DEM","Exact resource identity");
  auto fixture=ImportFixture(true,false,false,false,true,false);
  auto const pin=portable_hash::Sha256(fixture);
  auto const size=static_cast<std::uint64_t>(fixture.size());
  Check(size>256u*1024u,"Multi-chunk fixture");
  VirtualReferenceServer server;
  Check(server.Add(resource,std::move(fixture)),"Provider fixture");
  VirtualReferenceLink link(server);
  ReferenceDescriptor const descriptor{resource,size};
  ReferenceGate gate(link,std::span(&descriptor,1));
  Check(InitializeTerrainDataset(aws,awsManifest)==TerrainPublication::Published,"AWS manifest");
  Check(DownloadCopernicusTile(aws,absent,gate).fetch==FetchStatus::Denied &&
      link.Attempts()==0,"No unreviewed download");
  link.InjectNext(VirtualReferenceLink::Fault::Interrupted);
  Check(DownloadCopernicusTile(aws,polar,gate,pin).fetch==FetchStatus::Interrupted &&
      !fs::exists(aws/polar.RecordName()),"Interrupted transfer not published");
  link.InjectNext(VirtualReferenceLink::Fault::ShortResponse);
  Check(DownloadCopernicusTile(aws,polar,gate,pin).fetch==FetchStatus::InvalidResponse,
      "Short response");
  link.InjectNext(VirtualReferenceLink::Fault::Corrupt);
  Check(DownloadCopernicusTile(aws,polar,gate,pin).fetch==FetchStatus::InvalidResponse &&
      !fs::exists(aws/polar.RecordName()),"Pinned checksum");
  {
    FileTerrainDirectory dir(aws);
    Check(dir.List(10).size()==1u,"Failed download scratch cleaned");
  }
  auto const downloaded=DownloadCopernicusTile(aws,polar,gate,pin);
  Check(downloaded.fetch==FetchStatus::Ok && downloaded.publication==TerrainPublication::Published &&
      downloaded.sourceDigest==pin,"Streamed TIFF to verified EST4");
  auto const attempts=link.Attempts();
  Check(DownloadCopernicusTile(aws,polar,gate,pin).publication==TerrainPublication::AlreadyExists &&
      link.Attempts()==attempts,"Installed resource requires no network");
  {
    auto dir=std::make_shared<FileTerrainDirectory>(aws);
    CopernicusCatalog catalog(dir,32768);
    auto sample=catalog.Sample(polar,20,10);
    Check(sample.IsAvailable() && std::abs(sample.heightMeters-ImportSample(20,10))<=0.100001,
      "Downloaded samples correct");
    Check(!catalog.Sample(polar,1200,120).IsAvailable(),"Cropped edge retained");
    Check(dir->List(10).size()==2u,"Successful scratch cleaned");
  }
  // Existing ESG1 envelope installed by Java; native read and checksum.
  std::string const pgmHeader="P5\n# Offset -108\n# Scale 0.003\n4320 2161\n65535\n";
  std::vector<std::uint8_t> pgm(pgmHeader.begin(),pgmHeader.end());
  pgm.resize(pgmHeader.size()+Egm2008Grid::kSampleBytes);
  for(std::size_t i=pgmHeader.size();i<pgm.size();i+=2)
  { pgm[i]=0x9c; pgm[i+1]=0x40; } // 40000 => 12 m
  auto const geoidPath=temp.path/"egm2008-5.esg";
  {
    auto digest=portable_hash::Sha256(pgm);
    std::ofstream out(geoidPath,std::ios::binary);
    out.write("ESG1",4);
    out.write(reinterpret_cast<char const *>(digest.data()),static_cast<std::streamsize>(digest.size()));
    out.write(reinterpret_cast<char const *>(pgm.data()),static_cast<std::streamsize>(pgm.size()));
  }
  auto geoid=OpenInstalledGeoid(geoidPath);
  Check(std::abs(geoid.OrthometricHeight(Point(60,24),100)-88)<1e-8,"Native installed geoid");
  {
    // Simulated APK: prefix and suffix are not part of the resource.
    auto const package=temp.path/"geoid-package.bin";
    auto const geoidPin=portable_hash::Sha256(pgm);
    auto const length=36+pgm.size();
    {
      std::ifstream in(geoidPath,std::ios::binary);
      std::ofstream out(package,std::ios::binary);
      out.write("prefix",6);out<<in.rdbuf();out.write("suffix",6);
      Check(static_cast<bool>(out),"Create geoid range fixture");
    }
    auto const bundled=OpenGeoidRange(package,6,length,geoidPin);
    Check(std::abs(bundled.OrthometricHeight(Point(60,24),100)-88)<1e-8,
          "Read embedded geoid without extracting file");
    auto wrong=geoidPin;wrong[0]^=1;
    Reject([&]{(void)OpenGeoidRange(package,6,length,wrong);},"Wrong bundled geoid geoidPin");
    Reject([&]{(void)OpenGeoidRange(package,5,length,geoidPin);},"Wrong geoid start offset");
    Reject([&]{(void)OpenGeoidRange(package,6,length-1,geoidPin);},"Truncated resource range");
    Reject([&]{(void)OpenGeoidRange(package,999999999,length,geoidPin);},"Range outside package");
    std::stop_source geoidStop;geoidStop.request_stop();
    Reject([&]{(void)OpenGeoidRange(package,6,length,geoidPin,geoidStop.get_token());},
          "Bundled geoid cancellation");
  }
  { std::fstream file(geoidPath,std::ios::in|std::ios::out|std::ios::binary); file.seekg(4); auto const c=file.get(); file.seekp(4); file.put(static_cast<char>(c^1)); }
  Reject([&]{(void)OpenInstalledGeoid(geoidPath);},"Damaged geoid refused");
  // Incremental SHA-256 independent known vector and chunk boundaries.
  std::vector<std::uint8_t> abc{'a','b','c'};
  portable_hash::Sha256Stream stream;
  stream.Update(std::span(abc).first(1)); stream.Update(std::span(abc).subspan(1));
  auto const known=stream.Digest();
  Check(known==portable_hash::Sha256Digest{0xba,0x78,0x16,0xbf,0x8f,0x01,0xcf,0xea,
      0x41,0x41,0x40,0xde,0x5d,0xae,0x22,0x23,0xb0,0x03,0x61,0xa3,0x96,0x17,0x7a,0x9c,
      0xb4,0x10,0xff,0x61,0xf2,0x00,0x15,0xad},"Independent SHA vector");
  std::vector<std::uint8_t> pattern(257,42);
  for(std::size_t split=0;split<=pattern.size();++split)
  {
    portable_hash::Sha256Stream incremental;
    incremental.Update(std::span(pattern).first(split));
    (void)incremental.Digest();
    incremental.Update(std::span(pattern).subspan(split));
    Check(incremental.Digest()==portable_hash::Sha256(pattern),"Incremental split");
  }
  std::cout<<checks<<" ExploreSense real DEM file checks passed\n";
}
