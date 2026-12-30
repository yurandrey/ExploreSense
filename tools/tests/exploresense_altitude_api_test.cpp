// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/pressure_runtime.hpp"
#include "../portable-core/test_clock.hpp"

#include <cmath>
#include <cstdlib>
#include <iostream>

int main()
{
  using namespace exploresense::api;
  exploresense::test::TestClock clock;
  PressureRuntime core(clock);
  IPressureCore & api=core;
  constexpr std::int64_t second=1000000000;
  unsigned checks=0;
  auto check=[&](bool ok,char const * message) {
    ++checks;
    if(!ok) { std::cerr<<message<<'\n'; std::exit(1); }
  };
  auto baro=core.Attach({"barometer",SourceKind::BuiltIn});
  auto gps=core.Attach({"gps",SourceKind::BuiltIn,{MeasurementKind::Position}});
  auto fake=core.Attach({"replay",SourceKind::Replay,{MeasurementKind::Position}});
  check(baro && gps && fake && api.Select(baro),"Sources");
  check(!api.SetIndependentPosition(fake) && !api.SetIndependentPosition(baro),"Not a trusted GNSS stream");
  double const pressure=100000*std::pow(1.0-200.0/44330.769,1.0/0.190263);
  auto putPressure=[&] {
    check(core.Offer(*baro,{clock.now.epoch,clock.now.monotonicNs,pressure,{}})==
          IngressResult::Accepted,"Pressure input");
  };
  auto putFix=[&](HeightDatum datum,bool derived) {
    check(core.OfferMeasurement(*gps,{clock.now.epoch,clock.now.monotonicNs,
        Position{0,0,1.0,Altitude{200,datum,5.0,0}},SampleQuality::Good,
        CalibrationState::Unspecified,derived})==IngressResult::Accepted,"Position input");
  };
  putPressure(); putFix(HeightDatum::Egm2008,false);
  auto s=api.AltitudeStatus();
  check(s.standardPressureHeightM && !s.automaticAltitude && !s.referencePressurePa,
        "No implicit attestation or geodetic ISA height");
  check(api.SetIndependentPosition(gps),"Explicit adapter attestation");
  for(int i=0;i<5;++i)
  {
    clock.now.monotonicNs+=5*second;
    putPressure(); putFix(HeightDatum::Egm2008,false);
  }
  s=api.AltitudeStatus();
  check(s.quality==AltitudeReferenceQuality::Tracking && s.referenceSamples>=5u &&
        s.referencePressurePa && std::abs(*s.referencePressurePa-100000)<0.001 &&
        s.automaticAltitude && s.automaticAltitude->datum==HeightDatum::Egm2008 &&
        std::abs(s.automaticAltitude->meters-200)<0.001 && !s.automaticAltitude->uncertaintyM,
        "Existing automatic reference algorithm");
  clock.now.monotonicNs+=31*second;
  putPressure();
  check(api.AltitudeStatus().quality==AltitudeReferenceQuality::Held,"Hold with fresh pressure");
  clock.now.monotonicNs+=601*second;
  putPressure();
  check(!api.AltitudeStatus().automaticAltitude,"Expired reference");
  for(int i=0;i<5;++i)
  {
    clock.now.monotonicNs+=5*second;
    putPressure(); putFix(HeightDatum::Egm2008,false);
  }
  check(api.AltitudeStatus().automaticAltitude.has_value(),"Reacquire");
  ++clock.now.monotonicNs; putFix(HeightDatum::Wgs84Ellipsoid,false);
  check(!api.AltitudeStatus().automaticAltitude,"No datum confusion");
  for(int i=0;i<5;++i)
  {
    clock.now.monotonicNs+=5*second;
    putPressure(); putFix(HeightDatum::Egm2008,true);
  }
  check(!api.AltitudeStatus().automaticAltitude,"No derived fix feedback");
  for(int i=0;i<5;++i)
  {
    clock.now.monotonicNs+=5*second;
    putPressure(); putFix(HeightDatum::Egm2008,false);
  }
  check(api.AltitudeStatus().automaticAltitude.has_value(),"Reference restored");
  auto other=core.Attach({"other",SourceKind::External});
  check(other && api.Select(other) && !api.AltitudeStatus().automaticAltitude,"Pressure switch resets");
  check(api.Select(baro) && !api.AltitudeStatus().automaticAltitude,"No old filter state");
  check(core.Detach(*gps) && !api.AltitudeStatus().independentPositionSource,"Disconnect revokes");
  gps=core.Attach({"gps",SourceKind::BuiltIn,{MeasurementKind::Position}});
  check(gps && api.SetIndependentPosition(gps),"New session attestation");
  ++clock.now.epoch;
  check(!api.AltitudeStatus().independentPositionSource && !api.AltitudeStatus().pressureSource,
        "Clock reset revokes");
  std::cout<<checks<<" ExploreSense altitude API checks passed\n";
}
