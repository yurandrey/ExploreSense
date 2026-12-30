// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/measurement_replay.hpp"
#include "../portable-core/test_clock.hpp"

#include <cmath>
#include <cstdlib>
#include <iostream>

int main()
{
  using namespace exploresense::api;
  using exploresense::test::TestClock;
  constexpr std::int64_t second=1000000000;
  unsigned checks=0;
  auto check=[&](bool ok,char const * message) {
    ++checks;
    if (!ok) { std::cerr << message << '\n'; std::exit(1); }
  };
  TestClock clock;
  PressureRuntime live(clock);
  IMeasurementCore & core=live;
  auto token=live.Attach({"barometer",SourceKind::BuiltIn,
      {MeasurementKind::Pressure,MeasurementKind::Temperature}});
  check(token.has_value() && core.CaptureStatus().state==CaptureState::Off && !core.TakeCapture(),
        "Recording off by default");
  check(!core.StartCapture(0) && !core.StartCapture(kMaxCaptureEvents+1),"Bounds");
  check(core.StartCapture(16) && !core.StartCapture(),"Explicit start");
  for (int i=0;i<5;++i)
  {
    clock.now.monotonicNs=second*(i+1);
    clock.now.utcMs=1000*i;
    double const p=101325.0*std::pow(1.0-2.0*i/44330.0,5.255);
    auto sample=MeasurementSample{clock.now.epoch,clock.now.monotonicNs-100000000,
        Pressure{p,0.2},SampleQuality::Good,CalibrationState::Calibrated,false};
    check(live.OfferMeasurement(*token,sample)==IngressResult::Accepted,"Record pressure");
    check(live.OfferMeasurement(*token,sample)==IngressResult::Stale,"Rejected duplicate");
  }
  check(core.CaptureStatus().events==5u,"Only accepted inputs");
  check(live.OfferMeasurement(*token,{clock.now.epoch,clock.now.monotonicNs,
        Temperature{293.15,0.3},SampleQuality::Degraded,CalibrationState::Raw,false})==
        IngressResult::Accepted,"Record other stream");
  auto trace=core.TakeCapture();
  check(trace && trace->state==CaptureState::Stopped && trace->events.size()==6u,"Take trace");
  check(core.CaptureStatus().state==CaptureState::Off,"Capture cleared");
  check(trace->events.front().source.id=="barometer" && trace->events.front().session==*token &&
        trace->events.front().sample->monotonicNs==900000000 &&
        trace->events.back().receiptUtcMs==4000 &&
        trace->events.back().sample->calibration==CalibrationState::Raw,"Metadata preserved");
  TestClock replayClock;
  replayClock.now={9,100*second,0};
  MeasurementReplay replay(replayClock,*trace);
  SelectionPolicy policy;
  policy.allowTestSources=true;
  policy.recoveryNs=0;
  check(replay.Core().ConfigureSelection(MeasurementKind::Pressure,policy),"Replay policy");
  for (std::size_t i=0;i<trace->events.size();++i)
  {
    auto due=replay.NextDeadline();
    check(due.has_value(),"Deadline");
    if (i==1) check(replay.Step()==ReplayStep::Waiting,"No early delivery");
    replayClock.now.monotonicNs=*due;
    check(replay.Step()==ReplayStep::Applied,"Replay through production ingress");
  }
  check(replay.Step()==ReplayStep::Complete && replay.Completed()==6u,"Replay complete");
  auto status=replay.PressureCore().Status();
  check(status.selected && status.selected->info.kind==SourceKind::Replay &&
        status.verticalSpeedMps && std::abs(*status.verticalSpeedMps-2.0)<0.03,"Same estimator");
  auto selected=replay.Core().Selected(MeasurementKind::Pressure);
  check(selected && selected->sample.epoch==9 &&
        replayClock.now.monotonicNs-selected->sample.monotonicNs==100000000,"Age and epoch remap");
  auto temp=replay.Core().Latest(selected->token,MeasurementKind::Temperature);
  check(temp && temp->quality==SampleQuality::Degraded && temp->calibration==CalibrationState::Raw &&
        std::get<Temperature>(temp->value).value==293.15,"Other stream preserved");
  check(!live.Status().selected,"Live runtime untouched");

  check(core.StartCapture(2),"Second capture");
  ++clock.now.monotonicNs;
  check(live.OfferMeasurement(*token,{clock.now.epoch,clock.now.monotonicNs,
        Unavailable{MeasurementKind::Pressure}})==IngressResult::Accepted,"Explicit unavailable");
  check(live.Detach(*token),"Record disconnect");
  check(core.CaptureStatus().state==CaptureState::Limit && !core.StartCapture(),"Full log retained");
  auto limited=core.TakeCapture();
  check(limited && limited->events.size()==2u && !limited->events.back().sample,"Detach preserved");
  MeasurementReplay disconnect(replayClock,*limited);
  for (int i=0;i<2;++i)
  {
    replayClock.now.monotonicNs=*disconnect.NextDeadline();
    check(disconnect.Step()==ReplayStep::Applied,"Replay unavailable and detach");
  }
  check(disconnect.Core().MeasurementSources().empty(),"Detached replay source");
  check(core.StartCapture(),"Start before reset");
  ++clock.now.epoch;
  check(core.CaptureStatus().state==CaptureState::ClockReset,"Epoch stops capture");
  check(core.TakeCapture()->state==CaptureState::ClockReset,"Reset trace retained");

  MeasurementReplay late(replayClock,*trace);
  ++replayClock.now.monotonicNs;
  check(late.Step()==ReplayStep::Failed && late.Failed() && !late.NextDeadline(),"Late clock fails closed");
  MeasurementReplay reset(replayClock,*trace);
  ++replayClock.now.epoch;
  check(reset.Step()==ReplayStep::Failed,"Replay epoch change");
  trace->events.front().receiptNs=0;
  MeasurementReplay invalid(replayClock,*trace);
  check(invalid.Failed(),"Invalid chronology");
  std::cout << checks << " ExploreSense capture and replay checks passed\n";
}
