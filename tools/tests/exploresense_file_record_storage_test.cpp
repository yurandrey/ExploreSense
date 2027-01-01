// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_platform/file_record_storage.hpp"
#include "exploresense_api/capture_journal.hpp"
#include "exploresense_api/capture_codec.hpp"
#include "exploresense_api/map_storage_journal.hpp"

#include <chrono>
#include <cstdlib>
#include <fstream>
#include <iostream>

namespace
{
namespace fs=std::filesystem;
using namespace exploresense::api;
using namespace exploresense::platform;
unsigned checks=0;
void Check(bool ok,char const * message)
{
  ++checks;
  if(!ok) { std::cerr<<message<<'\n'; std::exit(1); }
}
struct Temp
{
  fs::path path;
  Temp()
  {
    auto const stamp=std::chrono::steady_clock::now().time_since_epoch().count();
    for(unsigned i=0;i<100;++i)
    {
      path=fs::temp_directory_path()/("exploresense-record-"+std::to_string(stamp)+"-"+std::to_string(i));
      if(fs::create_directory(path)) return;
    }
    throw std::runtime_error("Cannot create temp directory");
  }
  ~Temp() { std::error_code ec; fs::remove_all(path,ec); }
};
}
int main()
{
  Temp temp;
  auto root=temp.path/"records";
  fs::create_directory(root);
  std::vector<std::uint8_t> const a{1,2,3},b{4,5};
  RecordVersion v1=0,v2=0,v3=0;
  {
    FileRecordStorage store(root);
    Check(store.OpenStatus()==RecordStatus::Ok,"Open real directory");
    FileRecordStorage locked(root);
    Check(locked.OpenStatus()==RecordStatus::Conflict,"Exclusive owner");
    Check(store.ReadRecord("missing").status==RecordStatus::Missing,"Missing");
    Check(store.ReplaceRecord("../escape",0,a).status==RecordStatus::Invalid &&
          store.ReadRecord("..").status==RecordStatus::Invalid,"Logical keys");
    auto first=store.ReplaceRecord("Note",0,a);
    Check(first.status==RecordStatus::Ok && first.version,"Create");
    v1=*first.version;
    auto second=store.ReplaceRecord("note",0,b);
    Check(second.status==RecordStatus::Ok && second.version && *second.version>v1,"Case-safe unique keys");
    v2=*second.version;
    Check(store.ReadRecord("Note").record->bytes==a && store.ReadRecord("note").record->bytes==b,
          "Independent files");
    Check(store.ReplaceRecord("Note",0,b).status==RecordStatus::Conflict,"Stale create");
    auto replacement=store.ReplaceRecord("Note",v1,b);
    Check(replacement.status==RecordStatus::Ok && replacement.version && *replacement.version>v2,
          "Atomic replace");
    v3=*replacement.version;
    Check(store.ReplaceRecord("empty",0,{}).status==RecordStatus::Ok,"Zero length");
  }
  // Simulate process death before rename. No uncommitted stage becomes data.
  { std::ofstream stage(root/".stage",std::ios::binary); stage<<"interrupted"; }
  {
    FileRecordStorage store(root);
    Check(store.OpenStatus()==RecordStatus::Ok && !fs::exists(root/".stage"),"Recover abandoned stage");
    auto record=store.ReadRecord("Note");
    Check(record.status==RecordStatus::Ok && record.record->version==v3 &&
          record.record->bytes==b,"Reopened committed bytes and version");
    Check(store.ReadRecord("empty").record->bytes.empty(),"Empty roundtrip");
    Check(store.ReplaceRecord("Note",v1,a).status==RecordStatus::Conflict,"Old version after restart");
    auto next=store.ReplaceRecord("new",0,a);
    Check(next.status==RecordStatus::Ok && next.version && *next.version>v3,"Persistent global versions");
    CaptureJournal journal(store,"real-file");
    CaptureLog log{1,1,0,CaptureState::Stopped,{
        {{1},{"barometer",SourceKind::BuiltIn},1,0,
          MeasurementSample{1,1,Pressure{101325,{}}}}}};
    Check(journal.Append(0,log)==RecordStatus::Ok && journal.Seal(1,false)==RecordStatus::Ok,
          "Actual journal through real adapter");
  }
  {
    FileRecordStorage store(root);
    CaptureJournal journal(store,"real-file");
    Check(journal.Inspect().complete && journal.Read(0).log->events.size()==1u,"Real journal reopen");
  }
  auto migration=temp.path/"migration";
  fs::create_directory(migration);
  RecordVersion pending=0;
  {
    FileRecordStorage store(migration);
    MapStorageJournal journal(store);
    auto const initial=journal.Initialize("internal");
    Check(initial.status==RecordStatus::Ok && initial.version,"Initialize map authority");
    auto const begin=journal.Begin(*initial.version,"removable");
    Check(begin.status==RecordStatus::Ok && begin.version,"Durable move intent");
    pending=*begin.version;
  }
  { std::ofstream stage(migration/".stage",std::ios::binary); stage<<"interrupted commit"; }
  {
    FileRecordStorage store(migration);
    MapStorageJournal journal(store);
    auto const s=journal.Read();
    Check(s.status==RecordStatus::Ok && s.selection && s.selection->version==pending &&
        s.selection->active=="internal" && s.selection->pending=="removable","Interrupted move keeps source");
    Check(!fs::exists(migration/".stage"),"Abandoned stage discarded");
    Check(journal.CommitVerified(pending,"internal","removable").status==RecordStatus::Ok,
          "Verified move commits destination");
  }
  {
    FileRecordStorage store(migration);
    MapStorageJournal journal(store);
    auto const s=journal.Read();
    Check(s.status==RecordStatus::Ok && s.selection && s.selection->active=="removable" &&
        s.selection->pending.empty(),"Committed authority survives reopen");
    Check(journal.Abort(pending).status==RecordStatus::Conflict,"Stale abort cannot revert committed root");
  }
  auto limited=temp.path/"limited";
  fs::create_directory(limited);
  {
    FileRecordStorage store(limited,{2,4,5});
    Check(store.OpenStatus()==RecordStatus::Ok && store.ReplaceRecord("a",0,a).status==RecordStatus::Ok,
          "Quota fixture");
    auto old=store.ReadRecord("a");
    Check(store.ReplaceRecord("a",old.record->version,a).status==RecordStatus::NoSpace,"Peak stage quota");
    Check(store.ReplaceRecord("b",0,b).status==RecordStatus::Ok &&
          store.ReplaceRecord("c",0,{}).status==RecordStatus::NoSpace,"Count quota");
    Check(store.ReadRecord("a").record->bytes==a,"Quota preserves data");
  }
  auto damaged=temp.path/"damaged";
  fs::create_directory(damaged);
  {
    FileRecordStorage store(damaged);
    Check(store.ReplaceRecord("a",0,a).status==RecordStatus::Ok,"Damage fixture");
  }
  fs::path file;
  for(auto const & entry:fs::directory_iterator(damaged))
    if(entry.path().extension()==".esr") file=entry.path();
  Check(!file.empty(),"Record exists");
  { std::fstream out(file,std::ios::in|std::ios::out|std::ios::binary); out.put('X'); }
  {
    FileRecordStorage store(damaged);
    Check(store.OpenStatus()==RecordStatus::Invalid &&
          store.ReplaceRecord("a",0,a).status==RecordStatus::Invalid && fs::exists(file),
          "Corrupt committed record preserved");
  }
  FileRecordStorage invalid(temp.path/"missing");
  Check(invalid.OpenStatus()!=RecordStatus::Ok,"No implicit directory creation");
  std::cout<<checks<<" ExploreSense real file record storage checks passed\n";
}
