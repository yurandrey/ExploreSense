// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/capture_codec.hpp"
#include "exploresense_api/measurement_replay.hpp"
#include "portable_hash/sha256.hpp"
#include "../portable-core/virtual_record_storage.hpp"
#include "../portable-core/test_clock.hpp"

#include <algorithm>
#include <cstdlib>
#include <iostream>
#include <limits>
#include <numbers>
#include <stdexcept>
#include <string>

namespace
{
using namespace exploresense::api;
unsigned checks=0;
void Check(bool ok,char const * message)
{
  ++checks;
  if(!ok) { std::cerr<<message<<'\n'; std::exit(1); }
}
template<class F> void Reject(F action)
{
  bool rejected=false;
  try { action(); } catch(std::invalid_argument const &) { rejected=true; }
  Check(rejected,"Invalid input must be rejected");
}
std::string Hex(std::vector<std::uint8_t> const & bytes)
{
  std::string s;
  for(auto b:bytes) { s+="0123456789abcdef"[b>>4]; s+="0123456789abcdef"[b&15]; }
  return s;
}
void Rehash(std::vector<std::uint8_t> & bytes)
{
  auto digest=portable_hash::Sha256(std::span<std::uint8_t const>(bytes).first(bytes.size()-32));
  std::copy(digest.begin(),digest.end(),bytes.end()-32);
}
}
int main()
{
  using namespace exploresense::test;
  auto const empty=EncodeCapture({1,1,-1,CaptureState::Stopped,{}});
  Check(Hex(empty)=="4553433100000000000000010000000000000001ffffffffffffffff0200000000"
      "51ced1c47bd19912b37238982d8391b580543e9060daf8aa2598da5a35188d55","Independent fixture");
  Check(DecodeCapture(empty).events.empty(),"Empty log");
  auto const pi=std::numbers::pi_v<double>;
  std::vector<MeasurementValue> values{
    Pressure{101325,0.2},Temperature{293.15,{}},Humidity{0.5,{}},Illuminance{0,{}},
    MagneticHeading{1,{}},TrueHeading{pi,{}},
    Position{0,-pi,1.0,Altitude{12,HeightDatum::Egm2008,2.0,0}},
    Altitude{-12,HeightDatum::Relative,{},42},
    Gravity{0,0,9.81,VectorFrame::Device,0.1},
    Acceleration{1,2,3,VectorFrame::TrueEnu,{}},
    AngularVelocity{0,0,1,VectorFrame::Device,{}},
    MagneticField{0,0,0.00005,VectorFrame::MagneticEnu,{}},
    Orientation{1,0,0,0,OrientationFrame::DeviceToMagneticEnu,0.1},
    Speed{0,{}},StepCount{9007199254740993ULL,4},VerticalSpeed{-2,{}}};
  TestClock clock;
  PressureRuntime live(clock);
  SourceInfo info{"fixture",SourceKind::BuiltIn,{}};
  for(auto const & value:values) info.streams.push_back(KindOf(value));
  auto token=live.Attach(info);
  Check(token && live.StartCapture(64),"Capture setup");
  for(auto const & value:values)
    Check(live.OfferMeasurement(*token,{clock.now.epoch,clock.now.monotonicNs,value,
          SampleQuality::Good,CalibrationState::Calibrated,false})==IngressResult::Accepted,"All types");
  ++clock.now.monotonicNs;
  for(auto const & value:values)
    Check(live.OfferMeasurement(*token,{clock.now.epoch,clock.now.monotonicNs,Unavailable{KindOf(value)}})==
          IngressResult::Accepted,"All absent types");
  Check(live.Detach(*token),"Detach");
  auto log=live.TakeCapture();
  Check(log && log->events.size()==33u,"All events");
  auto const bytes=EncodeCapture(*log);
  auto decoded=DecodeCapture(bytes);
  Check(EncodeCapture(decoded)==bytes,"Exact canonical roundtrip");
  Check(std::get<StepCount>(decoded.events[14].sample->value).count==9007199254740993ULL,"64-bit steps");
  Check(std::get<Position>(decoded.events[6].sample->value).altitude->datum==HeightDatum::Egm2008,"Datum");
  Check(decoded.events.back().sample==std::nullopt,"Detach roundtrip");
  for(std::size_t i=0;i<empty.size();++i)
  {
    auto corrupt=empty; corrupt[i]^=1u;
    Reject([&]{(void)DecodeCapture(corrupt);});
    Reject([&]{(void)DecodeCapture(std::span<std::uint8_t const>(empty).first(i));});
  }
  auto malformed=empty;
  malformed[28]=255;
  Rehash(malformed);
  Reject([&]{(void)DecodeCapture(malformed);});
  malformed=empty; malformed[29]=255; Rehash(malformed);
  Reject([&]{(void)DecodeCapture(malformed);});
  auto invalid=decoded; invalid.events[0].source.id="bad/path";
  Reject([&]{(void)EncodeCapture(invalid);});
  invalid=decoded; invalid.events[1].receiptNs=0;
  Reject([&]{(void)EncodeCapture(invalid);});
  invalid=decoded; invalid.events.push_back(invalid.events.front());
  Reject([&]{(void)EncodeCapture(invalid);});
  invalid=decoded; invalid.events[0].sample->value=Pressure{std::numeric_limits<double>::infinity(),{}};
  Reject([&]{(void)EncodeCapture(invalid);});
  TestClock playback;
  MeasurementReplay replay(playback,decoded);
  while(auto deadline=replay.NextDeadline())
  {
    playback.now.monotonicNs=*deadline;
    Check(replay.Step()==ReplayStep::Applied,"Decoded replay");
  }
  Check(replay.Step()==ReplayStep::Complete && replay.Core().MeasurementSources().empty(),"Replay complete");
  VirtualRecordStorage storage;
  auto saved=SaveCapture(storage,"sensor-log",0,*log);
  Check(saved.status==RecordStatus::Ok && saved.version,"Explicit save");
  auto loaded=LoadCapture(storage,"sensor-log");
  Check(loaded.status==RecordStatus::Ok && loaded.log && EncodeCapture(*loaded.log)==bytes,"Load");
  Check(SaveCapture(storage,"sensor-log",0,*log).status==RecordStatus::Conflict,"No overwrite");
  storage.InjectNext(VirtualRecordStorage::Fault::AfterPublishUnknown);
  Check(SaveCapture(storage,"sensor-log",*saved.version,*log).status==RecordStatus::UnknownOutcome,
        "Uncertain write");
  storage.Restart();
  loaded=LoadCapture(storage,"sensor-log");
  Check(loaded.status==RecordStatus::Ok && loaded.version && *loaded.version>*saved.version &&
        loaded.log && EncodeCapture(*loaded.log)==bytes,"Reconcile after restart");
  auto corrupt=bytes; corrupt[0]^=1u;
  Check(storage.ReplaceRecord("sensor-log",*loaded.version,corrupt).status==RecordStatus::Ok,"Inject bad file");
  loaded=LoadCapture(storage,"sensor-log");
  Check(loaded.status==RecordStatus::Invalid && loaded.version && !loaded.log,"Corruption reported, not deleted");
  Check(LoadCapture(storage,"missing").status==RecordStatus::Missing,"Missing");
  VirtualRecordStorage small({1,32,64});
  Check(SaveCapture(small,"sensor-log",0,*log).status==RecordStatus::Invalid,"Provider limit");
  std::cout<<checks<<" ExploreSense capture codec checks passed\n";
}
