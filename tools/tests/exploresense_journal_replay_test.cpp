// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/measurement_replay.hpp"
#include "exploresense_api/capture_journal.hpp"
#include "../portable-core/virtual_record_storage.hpp"
#include "../portable-core/test_clock.hpp"

#include <cmath>
#include <cstdlib>
#include <iostream>

int main()
{
  using namespace exploresense::api;
  using namespace exploresense::test;
  constexpr std::int64_t second=1000000000;
  unsigned checks=0;
  auto check=[&](bool ok,char const * message) {
    ++checks;
    if(!ok) { std::cerr<<message<<'\n'; std::exit(1); }
  };
  TestClock clock;
  PressureRuntime live(clock);
  auto token=live.Attach({"pressure",SourceKind::BuiltIn});
  check(token.has_value() && live.StartCapture(16),"Capture");
  VirtualRecordStorage storage;
  CaptureJournal journal(storage,"continuous");
  auto put=[&](int i) {
    clock.now.monotonicNs=(i+1)*second;
    double const p=101325.0*std::pow(1.0-2.0*i/44330.0,5.255);
    check(live.Offer(*token,{clock.now.epoch,clock.now.monotonicNs-100000000,p,{}})==
          IngressResult::Accepted,"Pressure input");
  };
  put(0); put(1);
  auto a=live.RotateCapture();
  put(2); put(3);
  auto b=live.RotateCapture();
  put(4);
  auto c=live.TakeCapture();
  check(a && b && c && journal.Append(0,*a)==RecordStatus::Ok &&
        journal.Append(1,*b)==RecordStatus::Ok && journal.Append(2,*c)==RecordStatus::Ok,
        "Three segments");
  TestClock replayClock;
  replayClock.now={8,100*second,0};
  MeasurementReplay unsealed(replayClock,journal,true);
  check(unsealed.Failed(),"Unsealed refused even with incomplete opt-in");
  check(journal.Seal(3,false)==RecordStatus::Ok,"Seal");
  std::vector<RecordVersion> versions;
  check(journal.Inspect(&versions).complete && versions.size()==3u,"Verified snapshot");
  MeasurementReplay replay(replayClock,journal);
  SelectionPolicy policy;
  policy.allowTestSources=true;
  policy.recoveryNs=0;
  check(!replay.Failed() && !replay.Incomplete() &&
        replay.Core().ConfigureSelection(MeasurementKind::Pressure,policy),"Replay setup");
  std::optional<SourceToken> selected;
  for(int i=0;i<5;++i)
  {
    auto due=replay.NextDeadline();
    check(due && *due==100*second+i*second,"Absolute timeline across segments");
    replayClock.now.monotonicNs=*due;
    check(replay.Step()==ReplayStep::Applied,"Replay event");
    auto status=replay.PressureCore().Status();
    check(status.selected && status.pressure,"Source available");
    if(i==0) selected=status.selected->token;
    check(status.selected->token==selected,"Session unchanged across segments");
    if(i>=2) check(status.verticalSpeedMps && std::abs(*status.verticalSpeedMps-2.0)<0.03,
                   "Estimator continuous");
  }
  check(replay.Completed()==5u && replay.Step()==ReplayStep::Complete &&
        !replay.NextDeadline(),"Complete");
  auto status=replay.PressureCore().Status();
  check(replayClock.now.monotonicNs-status.pressure->monotonicNs==100000000,"Original sample age");
  check(!live.Status().selected,"Live runtime unchanged");

  // A later segment changed after manifest verification is not consumed,
  // even when its replacement has a valid independent ESC1 digest.
  MeasurementReplay changed(replayClock,journal);
  auto altered=*b;
  std::get<Pressure>(altered.events[0].sample->value).value=100000;
  check(storage.ReplaceRecord("capture-continuous.1",versions[1],EncodeCapture(altered)).status==
        RecordStatus::Ok,"Replace fixture");
  replayClock.now.monotonicNs=*changed.NextDeadline();
  check(changed.Step()==ReplayStep::Applied,"First event");
  replayClock.now.monotonicNs=*changed.NextDeadline();
  check(changed.Step()==ReplayStep::Failed && changed.Completed()==2u &&
        changed.Core().MeasurementSources().empty(),"Changed segment rejected");
  MeasurementReplay badSeal(replayClock,journal);
  check(badSeal.Failed(),"Manifest mismatch refused");

  CaptureJournal incomplete(storage,"incomplete");
  auto limited=*a;
  limited.state=CaptureState::Limit;
  check(incomplete.Append(0,limited)==RecordStatus::Ok &&
        incomplete.Append(1,*b)==RecordStatus::Ok &&
        incomplete.Seal(2,true)==RecordStatus::Ok,"Known gap journal");
  MeasurementReplay denied(replayClock,incomplete);
  check(denied.Failed() && denied.Incomplete(),"Incomplete opt-in required");
  MeasurementReplay gap(replayClock,incomplete,true);
  check(!gap.Failed() && gap.Incomplete(),"Explicit incomplete replay");
  replayClock.now.monotonicNs=*gap.NextDeadline();
  check(gap.Step()==ReplayStep::Applied,"Before gap");
  replayClock.now.monotonicNs=*gap.NextDeadline();
  check(gap.Step()==ReplayStep::Failed && gap.Completed()==2u,"No silent bridge across gap");

  CaptureJournal tail(storage,"tail");
  check(tail.Append(0,limited)==RecordStatus::Ok && tail.Seal(1,true)==RecordStatus::Ok,"Incomplete tail");
  MeasurementReplay allowed(replayClock,tail,true);
  while(auto due=allowed.NextDeadline())
  {
    replayClock.now.monotonicNs=*due;
    check(allowed.Step()==ReplayStep::Applied,"Replay known prefix");
  }
  check(allowed.Step()==ReplayStep::Complete && allowed.Incomplete(),"Prefix not claimed complete");
  CaptureJournal empty(storage,"empty");
  check(empty.Seal(0,false)==RecordStatus::Ok,"Empty seal");
  MeasurementReplay blank(replayClock,empty);
  check(blank.Step()==ReplayStep::Complete && blank.Completed()==0u,"Empty replay");
  MeasurementReplay backwards(replayClock,tail,true);
  auto const first=*backwards.NextDeadline();
  replayClock.now.monotonicNs=first;
  check(backwards.Step()==ReplayStep::Applied,"Before rollback");
  --replayClock.now.monotonicNs;
  check(backwards.Step()==ReplayStep::Failed,"Backwards clock");
  std::cout<<checks<<" ExploreSense journal replay checks passed\n";
}
