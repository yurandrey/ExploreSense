// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/replay_controller.hpp"
#include "exploresense_api/capture_journal.hpp"
#include "../portable-core/test_clock.hpp"
#include "../portable-core/virtual_record_storage.hpp"

#include <cmath>
#include <cstdlib>
#include <iostream>
#include <limits>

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
  TestClock source;
  PressureRuntime live(source);
  auto token=live.Attach({"pressure",SourceKind::BuiltIn});
  check(token.has_value() && live.StartCapture(16),"Capture");
  VirtualRecordStorage storage;
  CaptureJournal journal(storage,"playback");
  for(int i=0;i<5;++i)
  {
    source.now.monotonicNs=(i+1)*second;
    double const p=101325.0*std::pow(1.0-2.0*i/44330.0,5.255);
    check(live.Offer(*token,{source.now.epoch,source.now.monotonicNs-100000000,p,{}})==
          IngressResult::Accepted,"Input");
    if(i==1)
    {
      auto a=live.RotateCapture();
      check(a && journal.Append(0,*a)==RecordStatus::Ok,"First segment");
    }
  }
  auto b=live.TakeCapture();
  check(b && journal.Append(1,*b)==RecordStatus::Ok && journal.Seal(2,false)==RecordStatus::Ok,
        "Sealed journal");
  TestClock host;
  ReplayController player(host,journal);
  check(player.Status().state==PlaybackState::Paused && !player.PressureAtEvent(),"Initially paused");
  check(!player.SetSpeed(249) && !player.SetSpeed(8001) && !player.Pump(0),"Invalid controls");
  check(player.SetSpeed(4000) && player.Resume() && player.Pump(),"Start at 4x");
  check(player.Status().completedEvents==1u,"Initial event");
  host.now.monotonicNs+=second/2;
  check(player.Pump() && player.Status().positionNs==2*second &&
        player.Status().completedEvents==3u,"4x event timing");
  auto snapshot=player.PressureAtEvent();
  check(snapshot && snapshot->pressure.verticalSpeedMps &&
        std::abs(*snapshot->pressure.verticalSpeedMps-2.0)<0.03,"Physical speed not scaled");
  check(player.Pause(),"Pause");
  host.now.monotonicNs+=100*second;
  check(player.Pump() && player.Status().positionNs==2*second &&
        player.PressureAtEvent()->pressure.verticalSpeedMps==snapshot->pressure.verticalSpeedMps,
        "Paused logical time");
  check(player.SetSpeed(250) && player.Resume(),"Quarter speed");
  host.now.monotonicNs+=4*second;
  check(player.Pump() && player.Status().completedEvents==4u && player.Status().positionNs==3*second,
        "Quarter speed");
  host.now.monotonicNs+=4*second;
  check(player.Pump() && player.Status().state==PlaybackState::Complete,"End");
  check(player.PressureAtEvent()->eventOffsetNs==4*second,"Last event");
  auto const generation=player.Status().generation;
  check(player.BeginSeek(2*second+123) && !player.PressureAtEvent(),"Seek hides old state");
  check(player.Pump(1) && player.Status().state==PlaybackState::Seeking &&
        player.Status().completedEvents==1u,"Bounded seek");
  check(player.Pump(1) && player.Pump(1) && player.Status().state==PlaybackState::Paused &&
        player.Status().positionNs==2*second+123 && player.Status().generation==generation+1,
        "Reconstructed exact target");
  auto seek=player.PressureAtEvent();
  check(seek && seek->eventOffsetNs==2*second &&
        seek->pressure.verticalSpeedMps==snapshot->pressure.verticalSpeedMps,"Identical filter history");
  check(!player.BeginSeek(-1) && player.BeginSeek(100*second) && player.Pump() &&
        player.Status().state==PlaybackState::Complete && player.Status().positionNs==4*second,
        "Seek beyond end clamps");
  check(player.BeginSeek(0) && player.Pump() && player.Status().completedEvents==1u &&
        player.Status().state==PlaybackState::Paused,"Rewind");
  check(player.SetSpeed(250) && player.Resume(),"Fractional timing");
  for(int i=0;i<4;++i) { ++host.now.monotonicNs; check(player.Pump(),"Sub-ns pacing"); }
  check(player.Status().positionNs==1,"Fraction carried");
  check(player.SetSpeed(8000),"Rate change");
  host.now.monotonicNs+=second;
  check(player.Pump(1) && player.Status().state==PlaybackState::Playing &&
        player.Status().completedEvents==2u,"Bounded playback backlog");
  check(player.Pump() && player.Status().state==PlaybackState::Complete,"Catch up backlog");
  ++host.now.epoch;
  check(!player.Pump() && player.Status().state==PlaybackState::Failed &&
        !player.PressureAtEvent(),"Host reset fails closed");
  TestClock huge;
  ReplayController overflow(huge,journal);
  check(overflow.SetSpeed(8000) && overflow.Resume(),"Overflow fixture");
  huge.now.monotonicNs=std::numeric_limits<std::int64_t>::max();
  check(!overflow.Pump() && overflow.Status().state==PlaybackState::Failed,"Scale overflow");
  CaptureJournal empty(storage,"empty-player");
  check(empty.Seal(0,false)==RecordStatus::Ok,"Empty seal");
  ReplayController blank(source,empty);
  check(blank.Status().state==PlaybackState::Complete && blank.BeginSeek(100) &&
        blank.Status().positionNs==0,"Empty controller");
  std::vector<RecordVersion> versions;
  check(journal.Inspect(&versions).complete && versions.size()==2u,"Version fixture");
  ReplayController changed(source,journal);
  check(storage.ReplaceRecord("capture-playback.1",versions[1],EncodeCapture(*b)).status==RecordStatus::Ok,
        "Same bytes new version");
  check(!changed.BeginSeek(0) && changed.Status().state==PlaybackState::Failed,
        "Seek refuses changed snapshot");
  check(!live.Status().selected,"Live runtime untouched");
  std::cout<<checks<<" ExploreSense replay controller checks passed\n";
}
