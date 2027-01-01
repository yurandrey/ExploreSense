// SPDX-License-Identifier: GPL-3.0-or-later
#include "testing/testing.hpp"
#include "storage/storage.hpp"
#include "storage/resource_regions.hpp"
#include "storage/resource_import_task.hpp"
#include "storage/country_info_getter.hpp"
#include "storage/storage_tests/test_map_files_downloader.hpp"
#include "platform/platform.hpp"
#include "platform/platform_tests_support/writable_dir_changer.hpp"
#include "coding/sha1.hpp"
#include "portable_hash/sha256.hpp"
#include "base/string_utils.hpp"

#include <algorithm>
#include <array>
#include <chrono>
#include <filesystem>
#include <fstream>
#include <future>
#include <thread>
#include <stdexcept>
#ifndef _WIN32
#include <fcntl.h>
#include <unistd.h>
#endif

namespace storage
{
using namespace platform;
using std::make_unique, std::string;

UNIT_TEST(StorageTest_NonDestructiveMapStorageCopy)
{
  namespace fs=std::filesystem;
  namespace es=exploresense::platform;
  WritableDirChanger writableDirChanger("map-storage-copy",
      WritableDirChanger::SettingsDirPolicy::UseWritableDir);
  auto const root=fs::canonical(fs::u8path(GetPlatform().WritableDir()));
  auto const from=root/"source",to=root/"destination";
  fs::create_directories(from/"261105");
  fs::create_directories(to/"261105");
  auto write=[](fs::path const & path,std::string const & bytes) {
    std::ofstream out(path,std::ios::binary);
    out<<bytes;
    if(!out) throw std::runtime_error("fixture write");
  };
  auto read=[](fs::path const & path) {
    std::ifstream in(path,std::ios::binary);
    return std::string(std::istreambuf_iterator<char>(in),{});
  };
  auto const a=fs::path("261105")/"A.mwm",b=fs::path("261105")/"B.mwm";
  write(from/a,"first");
  write(from/b,"second");
  write(from/"unrelated.txt","not a map");
  write(from/"countries.txt","catalog");
  write(to/b,"conflict");
  auto reject=[&](auto action) {
    bool rejected=false;
    try {action();} catch(std::exception const &) {rejected=true;}
    TEST(rejected,());
  };
  reject([&]{es::CopyMapStorage(from,to);});
  TEST(!fs::exists(to/a),());
  TEST_EQUAL(read(to/b),"conflict",());
  TEST_EQUAL(read(from/a),"first",());
  TEST_EQUAL(read(from/b),"second",());
  fs::remove(to/b);
  write(to/"261105"/"Deleted.mwm","stale retained map");
  reject([&]{es::CopyMapStorage(from,to);});
  TEST(!fs::exists(to/a),());
  TEST_EQUAL(read(to/"261105"/"Deleted.mwm"),"stale retained map",());
  fs::remove(to/"261105"/"Deleted.mwm");
  write(to/"countries.txt","different catalog");
  reject([&]{es::CopyMapStorage(from,to);});
  TEST(!fs::exists(to/a),());
  TEST_EQUAL(read(to/"countries.txt"),"different catalog",());
  fs::remove(to/"countries.txt");
  std::stop_source cancelled;
  cancelled.request_stop();
  reject([&]{es::CopyMapStorage(from,to,cancelled.get_token());});
  TEST(!fs::exists(to/a),());
  auto const copied=es::CopyMapStorage(from,to);
  TEST_EQUAL(copied.copied,3,());
  TEST_EQUAL(copied.identical,0,());
  TEST_EQUAL(copied.copiedBytes,18,());
  TEST_EQUAL(read(to/a),"first",());
  TEST_EQUAL(read(to/b),"second",());
  TEST_EQUAL(read(from/a),"first",());
  TEST_EQUAL(read(from/b),"second",());
  TEST(!fs::exists(to/"unrelated.txt"),());
  TEST_EQUAL(read(to/"countries.txt"),"catalog",());
  TEST_EQUAL(read(from/"countries.txt"),"catalog",());
  auto const retry=es::CopyMapStorage(from,to);
  TEST_EQUAL(retry.copied,0,());
  TEST_EQUAL(retry.identical,3,());
  reject([&]{es::CopyMapStorage(from,from);});
  fs::create_directory(from/"nested");
  reject([&]{es::CopyMapStorage(from,from/"nested");});
  // A changed source never overwrites the previously verified destination.
  write(from/a,"changed");
  reject([&]{es::CopyMapStorage(from,to);});
  TEST_EQUAL(read(to/a),"first",());
  TEST_EQUAL(read(from/a),"changed",());
}

UNIT_TEST(StorageTest_RegionalArchiveRegistration)
{
  namespace fs = std::filesystem;
  namespace api = exploresense::api;
  namespace es = exploresense::platform;
  WritableDirChanger writableDirChanger("regional-archive-registration",
      WritableDirChanger::SettingsDirPolicy::UseWritableDir);
  auto const parent = fs::canonical(fs::u8path(GetPlatform().WritableDir()));
  auto const source = parent / "source.mwm";
  string const payload = "independent synthetic MWM fixture";
  { std::ofstream out(source, std::ios::binary); out << payload; }
  auto const sha = coding::SHA1::CalculateBase64(source.string());
  string const json = "{\"id\":\"Countries\",\"v\":261105,\"g\":[{\"id\":\"ArchiveRegion\",\"s\":" +
      strings::to_string(payload.size()) + ",\"sha1_base64\":\"" + sha + "\"}]}";
  Storage storage(json, make_unique<TestMapFilesDownloader>());
  size_t callbacks = 0;
  storage.Init([&](CountryId const & id, LocalFilePtr const & file)
  {
    TEST(storage.GetThreadChecker().CalledOnOriginalThread(), ());
    TEST_EQUAL(id, "ArchiveRegion", ());
    TEST(file && file->OnDisk(MapFileType::Map), ());
    TEST(storage.GetLatestLocalFile(id) == file, ());
    ++callbacks;
  }, [](CountryId const &, LocalFilePtr const &) { return false; });

  auto const descriptor = DescribeMapArchiveDestination(storage, "ArchiveRegion", source);
  std::array<es::MapArchiveFile, 1> const maps{descriptor};
  std::array<api::PackageRegion, 1> const regions{api::PackageRegion{"ArchiveRegion", "ArchiveRegion"}};
  auto const path = parent / "region.espack";
  TEST(es::ExportSelectedMapArchive(path, regions, maps, {}, 261105).publication ==
      es::TerrainPublication::Published, ());
  auto const archive = es::OpenResourceArchiveFile(path);
  using Result = Storage::MapArchiveInstallResult;
  TEST(!storage.GetLatestLocalFile("ArchiveRegion"), ());
  TEST(storage.TryBeginMapStorageMove(), ());
  TEST(!storage.TryBeginMapStorageMove(), ());
  storage.DownloadNode("ArchiveRegion");
  TEST(!storage.IsDownloadInProgress(), ());
  bool moveRejectedImport=false;
  try { (void)storage.DescribeNewRegionalMapImport("ArchiveRegion"); }
  catch(std::runtime_error const &) { moveRejectedImport=true; }
  TEST(moveRejectedImport, ());
  storage.EndMapStorageMove();
  auto const target = storage.DescribeNewRegionalMapImport("ArchiveRegion");
  auto const owner = std::this_thread::get_id();
  auto prepare = [&] {
    return std::async(std::launch::async, [&] {
      if (std::this_thread::get_id() == owner)
        throw std::runtime_error("Map preparation did not run on worker");
      return es::StageMapArchiveFile(target, archive, 0);
    }).get();
  };
  {
    auto cancelledStage = prepare();
    TEST(!fs::exists(target.path), ());
    TEST(!storage.GetLatestLocalFile("ArchiveRegion"), ());
    std::stop_source cancelled;
    cancelled.request_stop();
    bool rejected = false;
    try
    {
      (void)storage.CommitNewRegionalMapImport("ArchiveRegion", std::move(cancelledStage),
                                               cancelled.get_token());
    }
    catch (std::exception const &) { rejected = true; }
    TEST(rejected, ());
    TEST(!fs::exists(target.path), ());
    TEST_EQUAL(callbacks, 0, ());
  }
  // Drive the real nonblocking owner-poll executor. Cancellation must
  // retain its reservation until the worker has exited and stage is gone.
  RegionalMapImportTask executor(storage, target.bytes);
  auto sharedArchive = std::make_shared<api::ResourceZip const>(archive);
  auto const waitFor = [&](api::TaskId id) {
    auto const deadline = std::chrono::steady_clock::now() + std::chrono::seconds(10);
    for (;;)
    {
      executor.Poll();
      auto const task = executor.Find(id);
      TEST(task.has_value(), ());
      if (task->state == api::TaskState::Cancelled || task->state == api::TaskState::Succeeded ||
          task->state == api::TaskState::Failed)
        return *task;
      if (std::chrono::steady_clock::now() >= deadline)
        throw std::runtime_error("Map task timeout");
      std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
  };
  auto const cancelId = executor.Start("ArchiveRegion", sharedArchive, 0);
  TEST(cancelId.has_value(), ());
  TEST(!executor.Start("ArchiveRegion", sharedArchive, 0), ());
  TEST_EQUAL(executor.ReservedBytes(), target.bytes, ());
  TEST(executor.Cancel(*cancelId), ());
  TEST_EQUAL(executor.ReservedBytes(), target.bytes, ());
  TEST(waitFor(*cancelId).state == api::TaskState::Cancelled, ());
  TEST_EQUAL(executor.ReservedBytes(), 0, ());
  TEST(!fs::exists(target.path), ());
  TEST_EQUAL(callbacks, 0, ());
  TEST(executor.Forget(*cancelId), ());
#ifndef _WIN32
  // Android SAF uses the same descriptor path. Verify that a stale pin
  // fails on the worker, not by reading the document on the owner.
  auto const pin=portable_hash::Sha256(api::EncodeResourcePackage(archive.Manifest()));
  auto wrongPin=pin;
  wrongPin[0]^=1;
  int fd=open(path.c_str(),O_RDONLY|O_CLOEXEC);
  TEST(fd>=0, ());
  auto const staleId=executor.StartDescriptor("ArchiveRegion",fd,wrongPin,0);
  TEST(staleId.has_value(), ());
  TEST_EQUAL(close(fd),0, ());
  TEST(waitFor(*staleId).state==api::TaskState::Failed, ());
  TEST_EQUAL(executor.ReservedBytes(),0, ());
  TEST(!fs::exists(target.path), ());
  TEST_EQUAL(callbacks,0, ());
  TEST(executor.Forget(*staleId), ());

  fd=open(path.c_str(),O_RDONLY|O_CLOEXEC);
  TEST(fd>=0, ());
  auto const descriptorCancel=executor.StartDescriptor("ArchiveRegion",fd,pin,0);
  TEST(descriptorCancel.has_value(), ());
  TEST_EQUAL(close(fd),0, ());
  TEST(executor.Cancel(*descriptorCancel), ());
  TEST_EQUAL(executor.ReservedBytes(),target.bytes, ());
  TEST(waitFor(*descriptorCancel).state==api::TaskState::Cancelled, ());
  TEST(!fs::exists(target.path), ());
  TEST_EQUAL(callbacks,0, ());
  TEST(executor.Forget(*descriptorCancel), ());

  fd=open(path.c_str(),O_RDONLY|O_CLOEXEC);
  TEST(fd>=0, ());
  TEST_EQUAL(lseek(fd,7,SEEK_SET),7, ());
  auto const installId=executor.StartDescriptor("ArchiveRegion",fd,pin,0);
  TEST(installId.has_value(), ());
  TEST_EQUAL(lseek(fd,0,SEEK_CUR),7, ());
  TEST_EQUAL(close(fd),0, ());
#else
  auto const installId = executor.Start("ArchiveRegion", sharedArchive, 0);
#endif
  TEST(installId && *installId != *cancelId, ());
  TEST(!fs::exists(target.path), ());
  TEST(waitFor(*installId).state == api::TaskState::Succeeded, ());
  TEST_EQUAL(executor.ReservedBytes(), 0, ());
  TEST_EQUAL(callbacks, 1, ());
  TEST_EQUAL(storage.CountryStatusEx("ArchiveRegion"), Status::OnDisk, ());
  auto const imported = storage.GetLatestLocalFile("ArchiveRegion");
  TEST(imported && imported->ValidateIntegrity(), ());
  TEST(storage.ImportRegionalMapArchive("ArchiveRegion", archive, 0) == Result::AlreadyInstalled, ());
  TEST_EQUAL(callbacks, 1, ());
  TEST(storage.GetWorkspaceMapOwner("ArchiveRegion").empty(), ());
  TEST(storage.TryBeginMapStorageMove(), ());
  storage.DeleteNode("ArchiveRegion");
  TEST(!storage.DeleteWorkspaceMap("ArchiveRegion"), ());
  TEST(fs::exists(target.path), ());
  TEST(storage.GetLatestLocalFile("ArchiveRegion")==imported, ());
  storage.EndMapStorageMove();
  TEST(!storage.IsDownloadInProgress(), ());
  auto reject = [&](CountryId const & id, size_t index)
  {
    try { (void)storage.ImportRegionalMapArchive(id, archive, index); }
    catch (std::invalid_argument const &) { return true; }
    return false;
  };
  TEST(reject("Unknown", 0), ());
  TEST(reject("ArchiveRegion", 1), ());
  TEST_EQUAL(callbacks, 1, ());
}

UNIT_TEST(CountryInfoGetter_ResourceRegionSelection)
{
  Storage storage;
  auto reader = CountryInfoReader::CreateCountryInfoReader(GetPlatform());
  TEST(reader != nullptr, ());
  std::array<CountryId, 2> const selection{"Latvia", "Latvia"};
  auto const result = ResolveResourceRegions(storage, *reader, selection);
  TEST_EQUAL(result.mapVersion, storage.GetCurrentDataVersion(), ());
  TEST_EQUAL(result.leafIds, (CountriesVec{"Latvia"}), ());
  TEST_EQUAL(result.demRegions.size(), 1, ());
  auto const & tiles = result.demRegions.front().tiles;
  TEST(std::find(tiles.begin(), tiles.end(), terrain::TileKey(56,24)) != tiles.end(), ());
  TEST(std::find(tiles.begin(), tiles.end(), terrain::TileKey(0,0)) == tiles.end(), ());
  TEST(std::is_sorted(tiles.begin(), tiles.end(), terrain::TileKeyLess{}), ());
  TEST(std::adjacent_find(tiles.begin(), tiles.end()) == tiles.end(), ());
}

} // namespace storage
