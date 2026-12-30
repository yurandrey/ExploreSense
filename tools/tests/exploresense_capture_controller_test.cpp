// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/capture_controller.hpp"
#include "exploresense_api/pressure_runtime.hpp"
#include "../portable-core/test_clock.hpp"
#include "../portable-core/virtual_record_storage.hpp"

#include <cstdlib>
#include <iostream>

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
  PressureRuntime core(clock);
  auto token=core.Attach({"pressure",SourceKind::BuiltIn});
  check(token.has_value(),"Source");
  auto put=[&] {
    ++clock.now.monotonicNs;
    check(core.Offer(*token,{clock.now.epoch,clock.now.monotonicNs,101325,{}})==IngressResult::Accepted,
          "Input");
  };
  VirtualRecordStorage storage;
  CaptureJournal journal(storage,"normal");
  CaptureController writer(core,journal);
  check(!writer.Start(0) && !writer.Start(kMaxSegmentEvents),"Threshold bounds");
  check(writer.Start(2) && !writer.Start(),"Start explicitly");
  put();
  check(writer.Pump()==RecordStatus::Ok && writer.Status().committedSegments==0u,"Below threshold");
  put();
  storage.InjectNext(VirtualRecordStorage::Fault::AfterPublishUnknown);
  check(writer.Pump()==RecordStatus::UnknownOutcome && writer.Status().pendingSegments==1u,
        "Unknown write retains pending");
  put();
  check(writer.Stop() && !writer.Stop() && core.CaptureStatus().state==CaptureState::Off &&
        writer.Status().pendingSegments==2u,"Stop records final tail while blocked");
  put();
  check(writer.Pump()==RecordStatus::Io && writer.Status().pendingSegments==2u,"Retain both");
  storage.Restart();
  check(writer.Pump()==RecordStatus::Ok && writer.Status().committedSegments==1u &&
        writer.Status().pendingSegments==1u,"Reconcile without duplication");
  check(writer.Pump()==RecordStatus::Ok && writer.Status().committedSegments==2u,"Final tail");
  auto open=journal.Inspect();
  check(open.status==RecordStatus::Ok && !open.sealed && !open.complete && open.nextIndex==2u,"Unsealed prefix");
  storage.InjectNext(VirtualRecordStorage::Fault::AfterPublishUnknown);
  check(writer.Pump()==RecordStatus::UnknownOutcome &&
        writer.Status().state==CaptureRunState::Stopping,"Uncertain seal");
  storage.Restart();
  check(writer.Pump()==RecordStatus::Ok && writer.Status().state==CaptureRunState::Sealed,"Seal retry");
  auto sealed=journal.Inspect();
  check(sealed.status==RecordStatus::Ok && sealed.sealed && sealed.complete &&
        sealed.nextIndex==2u && storage.Count()==3u,"Complete journal");
  auto first=journal.Read(0),last=journal.Read(1);
  check(first.log && last.log && first.log->events.size()==2u && last.log->events.size()==1u,"Exact input count");
  check(journal.Append(0,*first.log)==RecordStatus::Ok,"Identical retry allowed");
  auto later=*last.log;
  ++later.startNs;
  ++later.events.front().receiptNs;
  ++later.events.front().sample->monotonicNs;
  check(journal.Append(2,later)==RecordStatus::Conflict,"No append after seal");
  check(journal.Seal(2,true)==RecordStatus::Conflict,"No seal mutation");
  CaptureController reopened(core,journal);
  check(!reopened.Start(),"No reuse recording ID");

  // A syntactically valid replacement with a different value and valid ESC1
  // digest is still detected by the immutable final manifest.
  auto changed=*last.log;
  std::get<Pressure>(changed.events.front().sample->value).value=100000;
  auto bytes=EncodeCapture(changed);
  check(storage.ReplaceRecord("capture-normal.1",*last.version,bytes).status==RecordStatus::Ok,"Tamper fixture");
  check(journal.Inspect().status==RecordStatus::Invalid,"Manifest binds content");

  CaptureJournal full(storage,"full");
  CaptureController slow(core,full);
  check(slow.Start(2),"Slow writer");
  put(); put();
  storage.InjectNext(VirtualRecordStorage::Fault::BeforeStage);
  check(slow.Pump()==RecordStatus::Io,"Blocked writer");
  for(std::size_t i=0;i<kMaxSegmentEvents;++i) put();
  check(core.CaptureStatus().state==CaptureState::Limit,"Bounded active buffer");
  check(slow.Pump()==RecordStatus::Ok && slow.Status().incomplete &&
        slow.Status().state==CaptureRunState::Stopping,"Overflow stops capture");
  check(slow.Pump()==RecordStatus::Ok && slow.Pump()==RecordStatus::Ok,"Drain and seal incomplete");
  sealed=full.Inspect();
  check(sealed.status==RecordStatus::Ok && sealed.sealed && !sealed.complete,"Loss explicitly marked");

  CaptureJournal resetJournal(storage,"reset");
  CaptureController reset(core,resetJournal);
  check(reset.Start(2),"Capture before clock reset");
  put();
  ++clock.now.epoch;
  check(reset.Pump()==RecordStatus::Ok && reset.Pump()==RecordStatus::Ok,"Reset drains");
  check(resetJournal.Inspect().sealed && !resetJournal.Inspect().complete,"Reset marked incomplete");

  CaptureJournal empty(storage,"empty");
  CaptureController emptyWriter(core,empty);
  check(emptyWriter.Start() && emptyWriter.Stop() && emptyWriter.Pump()==RecordStatus::Ok,
        "Empty capture sealed");
  check(empty.Inspect().complete && empty.Inspect().nextIndex==0u,"Empty distinct from unsealed");
  std::cout<<checks<<" ExploreSense capture controller checks passed\n";
}
