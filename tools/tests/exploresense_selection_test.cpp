// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/pressure_runtime.hpp"
#include "../portable-core/test_clock.hpp"

#include <cstdlib>
#include <iostream>

int main()
{
  using namespace exploresense::api;
  exploresense::test::TestClock clock;
  PressureRuntime runtime(clock);
  IMeasurementCore & core=runtime;
  IMeasurementIngress & ingress=runtime;
  unsigned checks=0;
  auto check=[&](bool ok,char const * message) {
    ++checks;
    if (!ok) { std::cerr << message << '\n'; std::exit(1); }
  };
  auto a=ingress.Attach({"phone",SourceKind::BuiltIn});
  auto b=ingress.Attach({"external",SourceKind::External});
  auto sim=ingress.Attach({"sim",SourceKind::Simulated});
  auto derived=ingress.Attach({"derived",SourceKind::Derived});
  check(a && b && sim && derived,"Sources");
  auto put=[&](SourceToken token,MeasurementValue value,SampleQuality quality=SampleQuality::Good,bool calc=false) {
    check(ingress.OfferMeasurement(token,{clock.now.epoch,clock.now.monotonicNs,value,quality,
          CalibrationState::Unspecified,calc})==IngressResult::Accepted,"Input");
  };
  auto const kind=MeasurementKind::Pressure;
  auto chosen=[&](SourceToken token) {
    auto s=core.Selected(kind);
    return s && s->token==token;
  };
  SelectionPolicy policy;
  policy.preferred={"external","phone","sim","derived"};
  check(core.ConfigureSelection(kind,policy) && !core.Selected(kind),"Initially missing");
  put(*a,Pressure{101325,{}});
  put(*sim,Pressure{100000,{}});
  put(*derived,Pressure{100001,{}});
  check(chosen(*a),"Exclude simulated and derived");
  ++clock.now.monotonicNs;
  put(*b,Pressure{100500,{}});
  check(chosen(*a),"Recovery hold");
  clock.now.monotonicNs+=1999999999;
  check(chosen(*a),"Before exact threshold");
  ++clock.now.monotonicNs;
  check(chosen(*b) && runtime.Status().pressure->pascals==100500 &&
        !runtime.Status().verticalSpeedMps,"Switch after hold; reset estimator");
  ++clock.now.monotonicNs;
  put(*b,Unavailable{kind});
  check(chosen(*a),"Immediate failover");
  ++clock.now.monotonicNs;
  put(*b,Pressure{100600,{}},SampleQuality::Degraded);
  check(chosen(*a),"Quality before priority");
  ++clock.now.monotonicNs;
  put(*b,Pressure{100600,{}});
  check(chosen(*a),"Recovery restarts");
  ++clock.now.monotonicNs;
  put(*b,Unavailable{kind});
  clock.now.monotonicNs+=2000000000;
  check(chosen(*a),"Flapping does not switch");
  ++clock.now.monotonicNs;
  put(*b,Pressure{100600,{}});
  policy.mode=SelectionMode::Manual;
  check(core.ConfigureSelection(kind,policy) && chosen(*b),"Manual primary");
  check(ingress.Detach(*b) && !core.Selected(kind) && !runtime.Status().pressure,"Strict manual no fallback");
  policy.fallback=true;
  check(core.ConfigureSelection(kind,policy) && chosen(*a),"Explicit fallback");
  b=ingress.Attach({"external",SourceKind::External});
  check(b.has_value(),"Reconnect");
  ++clock.now.monotonicNs;
  put(*b,Pressure{100700,{}},SampleQuality::Degraded);
  check(chosen(*a),"Manual recovery hold");
  clock.now.monotonicNs+=2000000000;
  check(chosen(*b),"Manual stable identity recovered");
  auto invalid=policy;
  invalid.preferred={"external","external"};
  check(!core.ConfigureSelection(kind,invalid) && chosen(*b),"Invalid policy unchanged");
  clock.now.monotonicNs+=31000000000LL;
  check(!core.Selected(kind) && !runtime.Status().pressure,"All stale");
  clock.now.epoch++;
  clock.now.monotonicNs=1;
  check(!core.Selected(kind),"Reset choice");
  b=ingress.Attach({"external",SourceKind::External});
  check(b.has_value(),"New epoch connection");
  put(*b,Pressure{100800,{}});
  check(chosen(*b),"Policy persists");
  check(runtime.Select(std::nullopt) && !core.Selected(kind) && !runtime.Status().selected,"Legacy clear");
  policy.allowTestSources=true;
  policy.mode=SelectionMode::Automatic;
  policy.fallback=false;
  policy.preferred={"sim"};
  policy.recoveryNs=0;
  sim=ingress.Attach({"sim",SourceKind::Replay});
  check(sim.has_value(),"Replay attached");
  put(*sim,Pressure{100900,{}});
  check(core.ConfigureSelection(kind,policy) && chosen(*sim),"Explicit replay opt-in");
  check(core.ClearSelection(kind) && !core.Selected(kind),"Clear policy");
  std::cout << checks << " ExploreSense source selection checks passed\n";
}
