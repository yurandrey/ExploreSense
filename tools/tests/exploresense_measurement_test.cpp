// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/pressure_runtime.hpp"
#include "../portable-core/test_clock.hpp"

#include <cmath>
#include <cstdlib>
#include <iostream>
#include <limits>
#include <numbers>
#include <vector>

namespace
{
using namespace exploresense::api;
using exploresense::test::TestClock;
constexpr double pi = std::numbers::pi_v<double>;
constexpr std::int64_t second = 1000000000;
unsigned checks = 0;
void Check(bool ok, char const * message)
{
  ++checks;
  if (!ok) { std::cerr << "Measurement failure: " << message << '\n'; std::exit(1); }
}
MeasurementSample Sample(TestClock const & clock, MeasurementValue value)
{
  return {clock.now.epoch,clock.now.monotonicNs,std::move(value),SampleQuality::Good,
      CalibrationState::Calibrated,false};
}
void Validation()
{
  TestClock clock;
  double const nan = std::numeric_limits<double>::quiet_NaN();
  double const inf = std::numeric_limits<double>::infinity();
  std::vector<MeasurementValue> const valid{
    Pressure{101325,0.1},Temperature{273.15,0.2},Humidity{0.5,std::nullopt},
    Illuminance{0,std::nullopt},MagneticHeading{0,std::nullopt},TrueHeading{pi,std::nullopt},
    Position{pi/2,-pi,1.0,Altitude{0,HeightDatum::Wgs84Ellipsoid,2.0,0}},
    Altitude{-20,HeightDatum::Egm2008,std::nullopt,0},
    Gravity{0,0,9.81,VectorFrame::Device,std::nullopt},
    Acceleration{0,0,0,VectorFrame::Device,std::nullopt},
    AngularVelocity{0,0,0,VectorFrame::TrueEnu,std::nullopt},
    MagneticField{0,0,0.00005,VectorFrame::Device,std::nullopt},
    Orientation{1,0,0,0,OrientationFrame::DeviceToTrueEnu,std::nullopt},
    Speed{0,std::nullopt},StepCount{0,1},VerticalSpeed{-3,std::nullopt}};
  for (std::size_t i=0;i<valid.size();++i)
  {
    auto const kind = static_cast<MeasurementKind>(i);
    Check(KindOf(valid[i]) == kind && ValidMeasurement(Sample(clock,valid[i])), "Typed value");
    Check(MeasurementFreshnessNs(kind)>0 && ValidMeasurement(Sample(clock,Unavailable{kind})),
          "Freshness and explicit absence");
  }
  std::vector<MeasurementValue> const invalid{
    Pressure{0,std::nullopt},Pressure{nan,std::nullopt},Pressure{101325,-1},
    Temperature{-0.1,std::nullopt},Humidity{1.1,std::nullopt},Illuminance{-1,std::nullopt},
    TrueHeading{2*pi,std::nullopt},MagneticHeading{-0.1,std::nullopt},
    Position{pi,0,std::nullopt,std::nullopt},Position{0,pi,std::nullopt,std::nullopt},
    Position{0,0,-1,std::nullopt},Altitude{1,HeightDatum::Relative,std::nullopt,0},
    Altitude{1,HeightDatum::Egm2008,std::nullopt,1},Altitude{inf,HeightDatum::Unknown,std::nullopt,0},
    Altitude{1,static_cast<HeightDatum>(99),std::nullopt,0},
    Gravity{nan,0,0,VectorFrame::Device,std::nullopt},
    AngularVelocity{0,0,0,static_cast<VectorFrame>(99),std::nullopt},
    Orientation{2,0,0,0,OrientationFrame::DeviceToTrueEnu,std::nullopt},
    Orientation{1,0,0,0,static_cast<OrientationFrame>(99),std::nullopt},
    Speed{-1,std::nullopt},StepCount{5,0},VerticalSpeed{0,inf},Unavailable{MeasurementKind::Count}};
  for (auto const & value : invalid) Check(!ValidMeasurement(Sample(clock,value)),"Reject invalid typed value");
  auto event = Sample(clock,Pressure{101325,std::nullopt});
  event.quality = static_cast<SampleQuality>(99);
  Check(!ValidMeasurement(event),"Invalid quality");
  event.quality = SampleQuality::Good;
  event.calibration = static_cast<CalibrationState>(99);
  Check(!ValidMeasurement(event),"Invalid calibration");
  Check(ValidMeasurement(Sample(clock,Altitude{0,HeightDatum::Relative,0.0,42})),"Relative reference");
  Check(MeasurementFreshnessNs(MeasurementKind::Pressure)==30*second &&
        MeasurementFreshnessNs(MeasurementKind::VerticalSpeed)==3*second,"Shared policy");
}
void Runtime()
{
  TestClock clock;
  PressureRuntime runtime(clock);
  IMeasurementIngress & ingress = runtime;
  IMeasurementCore & core = runtime;
  IPressureCore & pressureCore = runtime;
  IPressureIngress & legacy = runtime;
  auto multi = ingress.Attach({"phone",SourceKind::BuiltIn,
      {MeasurementKind::Pressure,MeasurementKind::Gravity,MeasurementKind::Temperature}});
  auto gps = ingress.Attach({"gps",SourceKind::External,{MeasurementKind::Position}});
  Check(multi && gps && core.MeasurementSources().size()==2u,"Source registry");
  Check(pressureCore.Sources().size()==1u && !pressureCore.Select(gps) &&
        pressureCore.Select(multi),"Pressure projection");
  Check(!ingress.Attach({"empty",SourceKind::External,{}}) &&
        !ingress.Attach({"duplicate",SourceKind::External,{MeasurementKind::Speed,MeasurementKind::Speed}}),
        "Capabilities validated");
  Check(legacy.Offer(*multi,{clock.now.epoch,clock.now.monotonicNs,101325,0.1}) ==
        IngressResult::Accepted,"Legacy pressure enters shared registry");
  Check(core.Latest(*multi,MeasurementKind::Pressure).has_value(),"Shared event");
  Check(ingress.OfferMeasurement(*multi,Sample(clock,Pressure{101000,std::nullopt})) ==
        IngressResult::Stale,"Same-stream duplicate");
  Check(ingress.OfferMeasurement(*multi,Sample(clock,Temperature{293.15,0.2})) ==
        IngressResult::Accepted,"Different stream same timestamp");
  Check(ingress.OfferMeasurement(*multi,Sample(clock,Gravity{0,0,9.81,VectorFrame::Device,0.1})) ==
        IngressResult::Accepted,"Gravity stream");
  auto const tilt = core.Tilt(*multi,0);
  Check(tilt && std::abs(tilt->slopeRad)<1e-6,"Existing inclinometer algorithm");
  Check(ingress.OfferMeasurement(*gps,Sample(clock,Position{0,0,0.0,std::nullopt})) ==
        IngressResult::Accepted,"Valid zero coordinate");
  Check(ingress.OfferMeasurement(*gps,Sample(clock,Pressure{101325,std::nullopt})) ==
        IngressResult::Unsupported,"Undeclared stream");
  clock.now.monotonicNs += second;
  Check(core.Latest(*multi,MeasurementKind::Gravity).has_value(),"Exact vector freshness");
  auto absent = Sample(clock,Unavailable{MeasurementKind::Pressure});
  Check(ingress.OfferMeasurement(*multi,absent)==IngressResult::Accepted &&
        !pressureCore.Status().pressure,"Explicit unavailable clears pressure");
  auto last = core.Latest(*multi,MeasurementKind::Pressure);
  Check(last && std::holds_alternative<Unavailable>(last->value),"Unavailable retained");
  Check(legacy.Offer(*multi,{clock.now.epoch,clock.now.monotonicNs,101325,std::nullopt}) ==
        IngressResult::Stale,"Late reading cannot revive unavailable");
  ++clock.now.monotonicNs;
  Check(!core.Tilt(*multi,0) && core.Latest(*multi,MeasurementKind::Temperature),"Quantity-specific expiry");
  Check(ingress.OfferMeasurement(*multi,Sample(clock,Gravity{0,0,9.81,VectorFrame::TrueEnu,std::nullopt})) ==
        IngressResult::Accepted && !core.Tilt(*multi,0),"No frame confusion");
  Check(ingress.Detach(*gps) && !core.Latest(*gps,MeasurementKind::Position),"Detach invalidates data");
  clock.now.epoch++;
  Check(core.MeasurementSources().empty() && !pressureCore.Status().selected,"Epoch invalidates all streams");
}
}
int main()
{
  Validation();
  Runtime();
  std::cout << checks << " ExploreSense typed measurement checks passed\n";
}
