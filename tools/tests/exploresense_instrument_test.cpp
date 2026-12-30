// SPDX-License-Identifier: GPL-3.0-or-later
#include "instruments/instrument_math.hpp"
#include "instruments/instrument_session.hpp"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <iostream>
#include <limits>
#include <numbers>
#include <stdexcept>
#include <string_view>

namespace
{
int checks=0;
void Check(bool ok,std::string_view message)
{
  if(!ok){std::cerr<<"FAIL: "<<message<<'\n';std::exit(1);}
  ++checks;
}
void Near(double value,double expected,double tolerance,std::string_view message)
{
  Check(std::isfinite(value)&&std::abs(value-expected)<=tolerance,message);
}
template<typename F> void Throws(F f,std::string_view message)
{
  bool thrown=false;
  try{f();}catch(std::invalid_argument const &){thrown=true;}
  Check(thrown,message);
}
constexpr std::int64_t sec=1000000000LL;
constexpr double kUnknown=std::numeric_limits<double>::quiet_NaN();
using namespace instruments;
ReferenceFix Fix(std::int64_t t,double altitude=500,double accuracy=5)
{
  return {HeightKind::IndependentEgm2008,altitude,accuracy,t};
}
double PressureAt(double height)
{
  // Independent inverse of the ISA altitude formula.
  return 101325.0*std::pow(1-height/44330.769,1/0.190263);
}
}

int main()
{
  using namespace instruments;
  Near(PressureAltitude(101325,101325),0,.001,"standard sea-level height");
  Near(PressureAltitude(89875,101325),1000,1,"standard 1000 m reference");
  Check(PressureAltitude(103000,101325)<0,"negative pressure altitude");
  Near(PressureAltitude(95000,ReferencePressure(95000,500)),500,1e-8,"manual calibration inverse");
  Near(PressureAltitude(102000,ReferencePressure(102000,-100)),-100,1e-8,"negative calibration");
  for(double invalid:{0.0,-1.0,kUnknown,std::numeric_limits<double>::infinity()})
  {
    Check(std::isnan(PressureAltitude(invalid,101325)),"invalid measured pressure");
    Check(std::isnan(PressureAltitude(101325,invalid)),"invalid reference pressure");
    Check(std::isnan(ReferencePressure(invalid,100)),"invalid calibration pressure");
  }
  Check(std::isnan(ReferencePressure(100000,12000)),"outside calibration height range");
  Check(std::isnan(ReferencePressure(100000,kUnknown)),"unknown calibration height");
  Check(!ValidReferencePressure(kUnknown)&&!ValidReferencePressure(79999)&&!ValidReferencePressure(115001),
      "reference range");
  Check(ValidReferencePressure(80000)&&ValidReferencePressure(115000),"reference inclusive bounds");
  Near(NormalizeHeading(-1),359,0,"negative heading");
  Near(NormalizeHeading(720),0,0,"heading wraps");
  Near(TrueHeading(350,20),10,0,"east declination");
  Near(TrueHeading(5,-10),355,0,"west declination");
  Check(std::isnan(TrueHeading(0,kUnknown)),"missing declination");
  Check(NormalizeHeading(-std::numeric_limits<double>::denorm_min())<360,"heading near seam");
  Measurement p("barometer-A",Quantity::PressurePa,100000,kUnknown,sec,false);
  Check(p.Source()=="barometer-A"&&p.Kind()==Quantity::PressurePa&&!p.Derived()&&
      std::isnan(p.Uncertainty()),"measurement provenance and unknown uncertainty");
  Check(!p.IsFresh(sec-1)&&p.AgeNs(sec-1)==-1,"future reading");
  Check(p.IsFresh(31*sec)&&!p.IsFresh(31*sec+1),"pressure freshness boundary");
  Check(FreshnessNs(Quantity::TrueHeadingDeg)==5*sec&&FreshnessNs(Quantity::VerticalSpeedMps)==3*sec&&
      FreshnessNs(Quantity::LightLx)==60*sec,"quantity-dependent freshness");
  Throws([]{Measurement m("",Quantity::PressurePa,100000,kUnknown,sec,false);},"missing source");
  Throws([]{Measurement m("x",Quantity::HumidityPercent,101,kUnknown,sec,false);},"humidity not clamped");
  Throws([]{Measurement m("x",Quantity::TrueHeadingDeg,360,kUnknown,sec,false);},"heading range");
  Throws([]{Measurement m("x",Quantity::TemperatureC,-274,kUnknown,sec,false);},"temperature range");
  Throws([]{Measurement m("x",Quantity::LightLx,-1,kUnknown,sec,false);},"light range");
  Throws([]{Measurement m("x",Quantity::PressurePa,100000,-1,sec,false);},"negative uncertainty");
  Throws([]{Measurement m("x",Quantity::PressurePa,100000,kUnknown,0,false);},"invalid timestamp");
  Throws([]{Measurement m("x",static_cast<Quantity>(99),1,kUnknown,sec,false);},"invalid quantity");

  AltitudeReferenceFilter filter;
  for(auto kind:{HeightKind::Ellipsoid,HeightKind::Unknown,HeightKind::Barometric,HeightKind::Terrain})
  {
    auto fix=Fix(sec);fix.kind=kind;
    Check(!filter.Offer(95000,sec,fix,sec),"non-independent EGM2008 reference rejected");
  }
  Check(!filter.Offer(95000,sec,Fix(sec,500,kUnknown),sec),"unknown GNSS accuracy");
  Check(!filter.Offer(95000,sec,Fix(sec,500,31),sec),"poor GNSS accuracy");
  Check(!filter.Offer(95000,sec,Fix(7*sec),7*sec),"unsynchronized observations");
  Check(!filter.Offer(95000,sec,Fix(sec),22*sec),"stale observations");
  Check(!filter.Offer(95000,2*sec,Fix(sec),sec),"future pressure");
  for(int i=0;i<5;++i)
  {
    auto const t=sec+i*10*sec;
    Check(filter.Offer(95000,t,Fix(t,i==2?600:500),t),"independent fresh GNSS fix");
    Check(!filter.Offer(95000,t,Fix(t),t),"duplicate GNSS fix");
  }
  auto const estimate=filter.Estimate(41*sec);
  Check(estimate&&estimate->samples==5&&!estimate->provisional,"robust reference tracking");
  Near(estimate->referencePa,ReferencePressure(95000,500),1e-9,"median rejects outlier");
  Near(estimate->medianAbsoluteDeviationPa,0,1e-9,"observed consistency");
  Check(!filter.Estimate(40*sec),"clock rollback rejected");
  Check(!filter.Estimate(72*sec),"expired estimate");
  filter.Clear();
  for(int i=0;i<3;++i)
  {
    auto const t=sec+i*5*sec;
    Check(filter.Offer(95000,t,Fix(t,500,25),t),"provisional GNSS observation");
  }
  auto const provisional=filter.Estimate(11*sec);
  Check(provisional&&provisional->provisional&&provisional->medianInputAccuracyM==25,
      "lower accuracy provisional");
  filter.Clear();
  for(int i=0;i<40;++i)
  {
    auto const t=sec+i*sec;
    Check(filter.Offer(95000,t,Fix(t),t),"bounded reference samples accepted");
  }
  auto const bounded=filter.Estimate(40*sec);
  Check(bounded&&bounded->samples==32,"reference memory bounded");
  filter.Clear();
  for(int i=0;i<5;++i)
  {
    auto const t=sec+i*5*sec;
    Check(filter.Offer(95000,t,Fix(t,300+100*i),t),"inconsistent window inputs");
  }
  Check(!filter.Estimate(21*sec),"inconsistent reference rejected");

  AutomaticAltitudeReference automatic;
  Check(automatic.Status(sec).quality==ReferenceQuality::Unavailable,"initially unavailable");
  for(int i=0;i<3;++i)
  {
    auto const t=sec+i*5*sec;
    Check(automatic.Offer(95000,t,Fix(t,500,25),t),"automatic provisional input");
  }
  auto const autoStatus=automatic.Status(11*sec);
  Check(autoStatus.quality==ReferenceQuality::Provisional&&autoStatus.referencePa,
      "automatic provisional output");
  Near(PressureAltitude(95000,*autoStatus.referencePa),500,1e-8,"automatic height");
  Check(automatic.Status(42*sec).quality==ReferenceQuality::Held,"held reference");
  Check(automatic.Status(612*sec).quality==ReferenceQuality::Unavailable,"held reference expires");
  Check(!automatic.Status(612*sec).referencePa,"expired pressure unavailable");
  Check(!automatic.Status(10*sec).referencePa,"future reference unavailable");
  automatic.Clear();
  for(int i=0;i<5;++i)
  {
    auto const t=sec+i*5*sec;
    Check(automatic.Offer(95000,t,Fix(t),t),"automatic fresh input");
  }
  Check(automatic.Status(21*sec).quality==ReferenceQuality::Tracking,"automatic tracking");
  double const initial=*automatic.Status(21*sec).referencePa;
  for(int i=5;i<25;++i)
  {
    auto const t=sec+i*5*sec;
    auto const old=*automatic.Status(t).referencePa;
    Check(automatic.Offer(95000,t,Fix(t,530),t),"automatic correction input");
    Near(std::max(0.0,std::abs(*automatic.Status(t).referencePa-old)-25),0,1e-8,"correction rate limited");
  }
  Check(*automatic.Status(121*sec).referencePa>initial,"reference converges gradually");
  Check(!automatic.Offer(95000,120*sec,Fix(120*sec),120*sec),"automatic time rollback rejected");
  automatic.Clear();
  Check(!automatic.Status(121*sec).referencePa,"source reset clears calibration");

  VerticalSpeedEstimator speed("test-pressure");
  for(double t:{0.0,.4,1.1,2.2,4.0})
    Check(speed.Offer(PressureAt(100+2*t),sec+static_cast<std::int64_t>(t*1e9)),
        "irregular timed samples");
  auto const climb=speed.Latest(5*sec);
  Check(climb&&climb->Source()=="test-pressure"&&climb->Derived(),"vertical speed provenance");
  Near(climb->Value(),2,1e-8,"vertical speed actual time");
  Check(!speed.Latest(9*sec),"vertical speed stale");
  Check(!speed.Offer(100000,5*sec),"duplicate pressure rejected");
  Check(!speed.Offer(kUnknown,6*sec),"invalid pressure ignored");
  Check(speed.Offer(100000,9*sec)&&!speed.Latest(9*sec),"long gap clears regression");
  speed.Clear();
  for(int i=0;i<5;++i)
    Check(speed.Offer(PressureAt(100-i*1.5),(i+1)*sec),"descending sample");
  Near(speed.Latest(5*sec)->Value(),-1.5,1e-8,"descent speed");
  speed.Clear();
  for(int i=0;i<5;++i)Check(speed.Offer(100000,(i+1)*sec),"stationary sample");
  Near(speed.Latest(5*sec)->Value(),0,1e-8,"stationary speed");
  Check(!speed.Latest(4*sec),"future vertical speed rejected");

  auto const flat=FromGravity(0,0,9.81,0);
  Check(flat.has_value(),"flat gravity");
  Near(flat->slopeDeg,0,0,"level surface");
  Near(flat->normalDeg,90,1e-10,"normal upward");
  auto const tilted=FromGravity(9.81/std::sqrt(2.0),0,9.81/std::sqrt(2.0),0);
  auto const turned=FromGravity(9.81/std::sqrt(2.0),0,9.81/std::sqrt(2.0),1);
  Check(tilted&&turned,"inclination available");
  Near(tilted->rightDeg,45,1e-10,"right axis tilt");
  Near(turned->topDeg,-45,1e-10,"quarter-turn remapping");
  Near(turned->slopeDeg,tilted->slopeDeg,1e-10,"slope rotation invariant");
  Check(!FromGravity(0,0,0,0)&&!FromGravity(0,0,20,0)&&!FromGravity(kUnknown,0,9.81,0)&&
      !FromGravity(0,0,9.81,4),"invalid gravity rejected");
  // Stopwatch and countdown cases match Java InstrumentMathTest and
  // additionally exercise invalid timestamps and saturating arithmetic.
  MonotonicTimer watch;
  Check(watch.Start(1000),"stopwatch starts");
  Check(watch.Value(999)==0&&watch.Value(4000)==3000,"stopwatch monotonic elapsed");
  Check(!watch.Start(4000),"stopwatch repeated start ignored");
  watch.Pause(4500);
  Check(watch.Value(5000)==3500&&!watch.Running(5000),"stopwatch paused");
  Check(watch.Start(10000)&&watch.Value(10250)==3750,"stopwatch resume");
  watch.Pause(9999);
  Check(watch.Running(10250),"invalid pause cannot stop stopwatch");
  watch.Reset();
  Check(watch.Value(20000)==0&&!watch.Running(20000),"stopwatch reset");
  Check(!watch.Start(-1),"negative clock rejected");
  constexpr auto maxClock=std::numeric_limits<std::int64_t>::max();
  Check(watch.Start(0),"zero monotonic origin");
  watch.Pause(maxClock-1);
  Check(watch.Start(0)&&watch.Value(100)==maxClock,"stopwatch saturates without overflow");
  Throws([]{MonotonicTimer invalid(false,1000);},"stopwatch has no countdown duration");
  Throws([&]{watch.SetDuration(1000);},"stopwatch duration not mutable");

  MonotonicTimer timer(true,5000);
  Check(timer.Start(1000)&&timer.Value(3000)==3000,"countdown elapsed");
  timer.Pause(3000);
  Check(timer.Value(10000)==3000&&!timer.Running(10000),"countdown pause");
  Check(timer.Start(20000)&&timer.Value(22999)==1,"countdown resume");
  Check(timer.Value(23000)==0&&timer.Finished(100000)&&!timer.Running(100000),
      "countdown stops at zero");
  Check(!timer.Start(100000),"elapsed countdown requires reset");
  timer.Reset();
  Check(timer.Value(100001)==5000,"countdown reset");
  timer.SetDuration(kMaxCountdownMs);
  Check(kMaxCountdownMs==359999000&&timer.Value(100001)==kMaxCountdownMs,"99:59:59 maximum");
  for(auto invalid:{std::int64_t{-1},std::int64_t{0},std::int64_t{999},std::int64_t{1001},
      kMaxCountdownMs+1000,maxClock})
    Throws([&]{timer.SetDuration(invalid);},"invalid countdown duration");
  Check(timer.Duration()==kMaxCountdownMs,"invalid edit preserves duration");

  auto deadline=DeadlineCountdown::Reset(5000).Start(1000);
  Check(deadline.Duration()==5000&&deadline.Remaining()==5000&&deadline.Deadline()==6000,
      "deadline state");
  Check(deadline.Value(2500)==3500,"deadline elapsed");
  Check(deadline.Start(2500).Deadline()==6000,"duplicate start does not move deadline");
  Check(deadline.Pause(999).Deadline()==6000,"invalid pause preserves deadline");
  auto restored=DeadlineCountdown::Restore(deadline.Duration(),deadline.Remaining(),deadline.Deadline(),true);
  Check(restored.Running(5999)&&restored.Value(5999)==1,"same epoch restore");
  Check(!restored.Due(5999)&&!restored.CompleteIfDue(5999),"no early completion");
  Check(restored.Due(6000)&&!restored.Running(6000)&&restored.Value(100000)==0,"deadline reached");
  auto completed=restored.CompleteIfDue(6000);
  Check(completed&&completed->Deadline()==0&&completed->Remaining()==0,"completion state");
  Check(!completed->Due(100000)&&!completed->CompleteIfDue(100000),"persisted completion not repeated");
  auto paused=deadline.Pause(2500);
  Check(paused.Value(100000)==3500&&!paused.Due(100000),"paused deadline stable");
  Check(paused.Start(100000).Deadline()==103500,"resume paused deadline");
  Check(restored.Start(100000).Deadline()==105000,"restart completed alarm");
  Check(restored.Pause(6000).Deadline()==0,"pause due state");
  auto reboot=DeadlineCountdown::Restore(5000,3500,10000,false);
  Check(reboot.Deadline()==0&&reboot.Remaining()==5000&&!reboot.Due(maxClock),
      "different or unknown clock epoch resets active countdown");
  Check(DeadlineCountdown::Restore(5000,3500,0,false).Remaining()==3500,"paused state independent of epoch");
  Check(DeadlineCountdown::Restore(5000,0,0,false).Remaining()==0,"completed state independent of epoch");
  Check(DeadlineCountdown::Reset(5000).Start(-1).Deadline()==0,"invalid deadline start");
  Throws([]{DeadlineCountdown invalid(1000,1001,0);},"remaining exceeds duration");
  Throws([]{DeadlineCountdown invalid(1000,1000,999);},"deadline cannot precede elapsed origin");
  Throws([]{DeadlineCountdown invalid(1000,0,5000);},"finished state cannot be armed");
  Throws([]{DeadlineCountdown invalid(1000,1000,-1);},"negative deadline");
  Throws([&]{(void)DeadlineCountdown::Reset(5000).Start(maxClock-4999);},"deadline overflow");
  Check(DeadlineCountdown::Reset(5000).Start(maxClock-5000).Deadline()==maxClock,
      "maximum representable deadline");
  Check(deadline.Value(std::numeric_limits<std::int64_t>::min())==5000,"negative clock clamped safely");

  StepSession steps;
  Check(!steps.AcceptCounter(1000,sec,sec),"inactive counter rejected");
  Check(steps.Start(StepMode::Cumulative,sec),"step counter started");
  Check(!steps.Start(StepMode::Detector,sec),"mode locked until pause");
  Check(!steps.AcceptCounter(999,sec-1,sec),"old event rejected at session start");
  Check(!steps.AcceptCounter(1000,2*sec,sec),"future event rejected");
  Check(steps.AcceptCounter(1000,sec,sec)&&steps.HasBaseline()&&steps.Count()==0,
      "first sample establishes baseline without counting lifetime steps");
  Check(steps.AcceptCounter(1012,2*sec,2*sec)&&steps.Count()==12,"cumulative step delta");
  Check(!steps.AcceptCounter(1013,2*sec,2*sec)&&steps.Count()==12,"duplicate timestamp ignored");
  Check(!steps.AcceptCounter(1013,sec,3*sec),"out-of-order event ignored");
  Check(!steps.AcceptStep(3*sec,3*sec),"mixed detector event rejected");
  for(double invalid:{kUnknown,-1.0,1012.5,9007199254740992.0,std::numeric_limits<double>::infinity()})
    Check(!steps.AcceptCounter(invalid,3*sec,3*sec),"invalid cumulative sample");
  Check(steps.AcceptCounter(2,3*sec,3*sec)&&steps.Count()==12,"hardware reset rebases");
  Check(steps.AcceptCounter(4,4*sec,4*sec)&&steps.Count()==14,"delta after hardware reset");
  steps.Pause();
  Check(!steps.Active()&&!steps.HasBaseline()&&!steps.AcceptCounter(9,5*sec,5*sec),
      "paused counter does not accumulate");
  Check(steps.Start(StepMode::Cumulative,6*sec),"resume session");
  Check(steps.AcceptCounter(30,6*sec,6*sec)&&steps.Count()==14,"paused steps not included");
  Check(steps.AcceptCounter(33,7*sec,7*sec)&&steps.Count()==17,"resumed delta");
  steps.Reset();
  Check(!steps.Active()&&!steps.HasBaseline()&&steps.Count()==0,"reset pauses counting");
  Check(!steps.AcceptCounter(34,8*sec,8*sec)&&!steps.AcceptStep(8*sec,8*sec),"late events after reset");
  Check(!steps.Start(static_cast<StepMode>(9),8*sec)&&!steps.Start(StepMode::Detector,-1),
      "invalid start mode and time");
  StepSession detector(20);
  Check(detector.Start(StepMode::Detector,sec),"restored count detector");
  Check(detector.AcceptStep(sec,sec)&&!detector.AcceptStep(sec,sec),"detector duplicate rejected");
  Check(!detector.AcceptCounter(20,2*sec,2*sec)&&detector.AcceptStep(2*sec,2*sec)&&detector.Count()==22,
      "detector mode only");
  detector.Pause();
  Check(!detector.AcceptStep(3*sec,3*sec),"paused detector ignored");
  StepSession saturated(maxClock-1);
  Check(saturated.Start(StepMode::Cumulative,sec)&&saturated.AcceptCounter(0,sec,sec)&&
      saturated.AcceptCounter(10,2*sec,2*sec)&&saturated.Count()==maxClock,"step count saturates");
  Throws([]{StepSession invalid(-1);},"negative restored count");

  HeadingAnimation animation;
  Check(std::isnan(animation.Value(0))&&!animation.Running(0),"missing compass heading");
  Check(animation.Retarget(359,0)&&animation.Retarget(1,100),"compass target across north");
  Near(animation.Value(225),0,1e-10,"compass shortest clockwise arc");
  Check(animation.Retarget(350,225),"compass retarget mid-transition");
  Near(animation.Value(225),0,1e-10,"compass retarget continuous");
  Near(animation.Value(350),355,1e-10,"compass smooth easing midpoint");
  Check(animation.Retarget(350,350),"duplicate compass target");
  Near(animation.Value(475),350,1e-10,"duplicate target does not delay completion");
  Check(!animation.Running(475),"compass animation complete");
  Check(!animation.Retarget(90,349),"stale compass update ignored");
  Check(animation.Retarget(kUnknown,500)&&std::isnan(animation.Value(500)),"invalid heading removes arrow");
  Check(!animation.Retarget(90,499),"stale update cannot restore missing arrow");
  animation.Clear();
  Check(animation.Retarget(1,600)&&animation.Retarget(359,700),"compass reverse seam");
  Near(animation.Value(825),0,1e-10,"compass shortest counterclockwise arc");
  Near(animation.Value(maxClock),359,1e-10,"compass elapsed overflow safe");
  Check(!animation.Running(maxClock)&&!animation.Retarget(0,-1),"invalid animation clock");
  animation.Clear();
  Check(animation.Retarget(0,maxClock-100)&&animation.Retarget(90,maxClock-50),"compass high clock");
  Near(animation.Value(maxClock),9.36,1e-10,"compass at int64 clock boundary");

  std::cout<<"ExploreSense portable instruments: "<<checks<<" checks passed\n";
}
