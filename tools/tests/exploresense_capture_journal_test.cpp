// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/capture_journal.hpp"
#include "exploresense_api/pressure_runtime.hpp"
#include "../portable-core/test_clock.hpp"
#include "../portable-core/virtual_record_storage.hpp"

#include <cstdlib>
#include <iostream>
#include <stdexcept>

int main()
{
  using namespace exploresense::api;
  using namespace exploresense::test;
  unsigned checks=0;
  auto check=[&](bool ok,char const * message) {
    ++checks;
    if(!ok) { std::cerr<<message<<'\n'; std::exit(1); }
  };
  TestClock clock;
  PressureRuntime runtime(clock);
  ICaptureCore & capture=runtime;
  auto token=runtime.Attach({"pressure",SourceKind::BuiltIn});
  check(token.has_value() && capture.StartCapture(2),"Capture start");
  check(!capture.RotateCapture(),"No empty segment");
  auto put=[&](double value) {
    ++clock.now.monotonicNs;
    check(runtime.Offer(*token,{clock.now.epoch,clock.now.monotonicNs,value,{}})==IngressResult::Accepted,
          "Input");
  };
  put(101325);
  auto a=capture.RotateCapture();
  check(a && a->state==CaptureState::Stopped && a->events.size()==1u &&
        capture.CaptureStatus().state==CaptureState::Recording,"Rotate without stopping");
  put(101320); put(101315);
  auto b=capture.RotateCapture();
  check(b && b->state==CaptureState::Limit && b->events.size()==2u,"Bound reached marked");
  put(101310);
  auto c=capture.TakeCapture();
  check(c && c->events.size()==1u && capture.CaptureStatus().state==CaptureState::Off,"Final segment");
  VirtualRecordStorage storage;
  CaptureJournal journal(storage,"session-1");
  auto recovered=journal.Recover();
  check(recovered.status==RecordStatus::Ok && recovered.nextIndex==0u,"Empty prefix");
  check(journal.Append(1,*b)==RecordStatus::Conflict,"No skipped slots");
  check(journal.Append(0,*a)==RecordStatus::Ok,"Append first");
  check(journal.Append(0,*a)==RecordStatus::Ok && storage.Count()==1u,"Exact retry idempotent");
  check(journal.Append(0,*b)==RecordStatus::Conflict,"Different payload cannot overwrite");
  for(auto fault:{VirtualRecordStorage::Fault::BeforeStage,VirtualRecordStorage::Fault::AfterStage})
  {
    storage.InjectNext(fault);
    check(journal.Append(1,*b)==RecordStatus::Io && journal.Recover().nextIndex==1u,"Failed stage");
  }
  storage.InjectNext(VirtualRecordStorage::Fault::BeforePublishUnknown);
  check(journal.Append(1,*b)==RecordStatus::UnknownOutcome,"Unknown before publish");
  check(journal.Recover().status==RecordStatus::Io,"Unavailable store");
  storage.Restart();
  check(journal.Recover().nextIndex==1u,"Missing segment after restart");
  check(journal.Append(1,*b)==RecordStatus::Ok,"Exact retry after missing");
  storage.InjectNext(VirtualRecordStorage::Fault::AfterPublishUnknown);
  check(journal.Append(2,*c)==RecordStatus::UnknownOutcome,"Unknown after publish");
  storage.Restart();
  CaptureJournal reopened(storage,"session-1");
  recovered=reopened.Recover();
  check(recovered.status==RecordStatus::Ok && recovered.nextIndex==3u,"Recover committed prefix");
  check(reopened.Append(2,*c)==RecordStatus::Ok && storage.Count()==3u,"No duplicate publication");
  auto loaded=reopened.Read(1);
  check(loaded.status==RecordStatus::Ok && loaded.log && EncodeCapture(*loaded.log)==EncodeCapture(*b),
        "Read one segment");
  auto wrong=*c; ++wrong.epoch; wrong.events.front().sample->epoch=wrong.epoch;
  check(reopened.Append(3,wrong)==RecordStatus::Invalid,"Epoch separation");
  check(reopened.Append(3,*a)==RecordStatus::Invalid,"Chronology");
  check(reopened.Append(kMaxJournalSegments,*c)==RecordStatus::Invalid,"Index bound");
  CaptureJournal other(storage,"session-2");
  check(other.Recover().nextIndex==0u && other.Append(0,*a)==RecordStatus::Ok,"Isolated journal");
  auto damaged=storage.ReadRecord("capture-session-1.1");
  check(damaged.record.has_value(),"Fixture record");
  damaged.record->bytes.front()^=1u;
  check(storage.ReplaceRecord("capture-session-1.1",damaged.record->version,damaged.record->bytes).status==
        RecordStatus::Ok,"Fault injection");
  recovered=reopened.Recover();
  check(recovered.status==RecordStatus::Invalid && recovered.nextIndex==1u &&
        reopened.Read(2).status==RecordStatus::Ok,"Corrupt segment stops scan; no deletion");
  check(reopened.Append(2,*c)==RecordStatus::Invalid,"Do not bypass corruption");
  VirtualRecordStorage tiny({1,512,512});
  CaptureJournal limited(tiny,"limited");
  check(limited.Append(0,*a)==RecordStatus::Ok &&
        limited.Append(1,*b)==RecordStatus::NoSpace,"Capacity failure");
  check(limited.Recover().nextIndex==1u,"Existing data intact");
  bool rejected=false;
  try { CaptureJournal invalid(storage,"../escape"); }
  catch(std::invalid_argument const &) { rejected=true; }
  check(rejected,"Logical identifier only");
  check(capture.StartCapture(2),"Start next capture");
  put(101305);
  ++clock.now.epoch;
  check(!capture.RotateCapture() && capture.TakeCapture()->state==CaptureState::ClockReset,
        "Clock reset ends capture");
  std::cout<<checks<<" ExploreSense capture journal checks passed\n";
}
