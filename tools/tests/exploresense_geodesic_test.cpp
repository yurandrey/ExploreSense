// SPDX-License-Identifier: GPL-3.0-or-later
#include "geometry/oblate_spheroid.hpp"

#include <array>
#include <cmath>
#include <cstdlib>
#include <iostream>
#include <limits>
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
  if(!std::isfinite(value)||std::abs(value-expected)>tolerance)
    std::cerr.precision(17),std::cerr<<"actual="<<value<<" expected="<<expected<<" tolerance="<<tolerance<<'\n';
  Check(std::isfinite(value)&&std::abs(value-expected)<=tolerance,message);
}
void Angle(double a,double b,double tolerance,std::string_view message)
{
  Near(std::remainder(a-b,360.0),0,tolerance,message);
}
template<typename F> void Throws(F f,std::string_view message)
{
  bool thrown=false;
  try{f();}catch(std::invalid_argument const &){thrown=true;}
  Check(thrown,message);
}
}
int main()
{
  using namespace oblate_spheroid;
  // Independent GeographicLib WGS84 reference values (Karney algorithm).
  struct Fixture {double lat1,lon1,lat2,lon2,distance,initial,final;};
  std::array<Fixture,9> const fixtures{{
    {0,0,0,45,5009377.085697311,90,90},
    {30,30,30,70,3839145.440340260,79.684289950142,100.315710049858},
    {10,40,21,40,1217222.035868370,0,0},
    {-24.02861,123.53353,58.25020,-6.54459,14556482.656822689,327.757278073162,247.559316211508},
    {52.02247,168.18196,31.22321,-171.07584,2863337.631841502,135.696621838651,149.788610931450},
    {54.15820,36.95131,54.15814,36.95143,10.29833087055,130.428622849732,130.428720126117},
    {-34.39292,-71.16413,-34.39294,-71.16410,3.540149985576,128.806624903729,128.806607957773},
    {-37.95103341666667,144.42486788888888,-37.65282113888889,143.92649552777777,
      54972.271139201,306.868159202881,307.173630629022},
    {60.17,24.94,-33.87,151.21,15189206.217348408,77.251160016644,144.183572332483}
  }};
  for(auto const & f:fixtures)
  {
    auto const g=GetInverse(f.lat1,f.lon1,f.lat2,f.lon2);
    Check(!g.approximate,"ordinary inverse converges");
    Near(g.distanceM,f.distance,.02,"GeographicLib distance");
    Angle(g.initialDeg,f.initial,1e-4,"GeographicLib initial bearing");
    Angle(g.finalDeg,f.final,1e-4,"GeographicLib forward final bearing");
    Check(g.initialDeg>=0&&g.initialDeg<360&&g.finalDeg>=0&&g.finalDeg<360,"bearing interval");
    auto const p=GetDestination(f.lat1,f.lon1,g.initialDeg,g.distanceM);
    Near(p.lat,f.lat2,1e-7,"direct round-trip latitude");
    Angle(p.lon,f.lon2,1e-7,"direct round-trip longitude");
    auto const reverse=GetInverse(f.lat2,f.lon2,f.lat1,f.lon1);
    Near(reverse.distanceM,g.distanceM,1e-5,"inverse distance symmetry");
    Angle(reverse.initialDeg,g.finalDeg+180,1e-4,"reverse initial is forward final plus 180");
    Angle(reverse.finalDeg,g.initialDeg+180,1e-4,"reverse final is initial plus 180");
  }
  std::array<double,7> const oldDistances{5009377.085,3839145.440,1217222.035,
      14556482.656,2863337.631,10.29832,3.54013};
  for(std::size_t i=0;i<oldDistances.size();++i)
  {
    auto const & f=fixtures[i];
    Near(detail::LegacyDistance(f.lat1,f.lon1,f.lat2,f.lon2),oldDistances[i],.001,
        "inherited distance regression");
  }
  Near(detail::LegacyDistance(0,0,.5,179.5),19958365.368,.001,"inherited sphere fallback radius");
  auto const slow=GetInverse(0,0,.5,179.5);
  Check(!slow.approximate,"slow inverse converges with increased iteration budget");
  Near(slow.distanceM,19936288.578965314,.02,"slow inverse GeographicLib distance");
  Angle(slow.initialDeg,25.671872868292,1e-5,"slow inverse bearing");
  auto const nearAntipode=GetInverse(0,0,.1,179.9);
  Check(nearAntipode.approximate&&std::isfinite(nearAntipode.distanceM)&&
      std::isfinite(nearAntipode.initialDeg)&&std::isfinite(nearAntipode.finalDeg),
      "near antipode explicit approximate result");

  auto const seam=GetInverse(0,179,0,-179);
  Near(seam.distanceM,222638.981586,.001,"date line shortest path");
  Angle(seam.initialDeg,90,1e-8,"date line initial bearing");
  auto const across=GetDestination(0,179,90,seam.distanceM);
  Near(across.lat,0,1e-8,"date line direct latitude");
  Near(across.lon,-179,1e-8,"date line direct canonical longitude");
  auto const shortPolar=GetInverse(89.999,179.99,89.999,-179.99);
  Near(shortPolar.distanceM,.0389885537594,1e-5,"centimeter-scale polar seam");
  Angle(shortPolar.initialDeg,89.99,.001,"polar short bearing");
  auto const pole=GetInverse(90,17,60,-10);
  Near(pole.distanceM,3347892.90982221,.02,"pole to point distance");
  Check(std::isnan(pole.initialDeg),"pole initial undefined");
  Angle(pole.finalDeg,180,1e-8,"pole destination forward bearing");
  auto const toPole=GetInverse(60,-10,90,17);
  Check(std::isnan(toPole.finalDeg),"destination pole bearing undefined");
  Angle(toPole.initialDeg,0,1e-8,"bearing to north pole");
  for(auto const & f:std::array<std::array<double,4>,4>{{
      {60,180,60,-180},{0,0,0,0},{90,17,90,-70},{-90,0,-90,180}}})
  {
    auto const g=GetInverse(f[0],f[1],f[2],f[3]);
    Check(g.distanceM==0&&!g.approximate&&std::isnan(g.initialDeg)&&std::isnan(g.finalDeg),
        "coincident coordinates exactly zero");
    Check(detail::LegacyDistance(f[0],f[1],f[2],f[3])==0,"legacy coincident distance zero");
  }
  for(auto const & f:std::array<std::array<double,4>,3>{{
      {0,0,0,180},{45,20,-45,-160},{90,17,-90,42}}})
  {
    auto const g=GetInverse(f[0],f[1],f[2],f[3]);
    Near(g.distanceM,20015114.4420359,.001,"antipodal fallback distance");
    Check(g.approximate&&std::isnan(g.initialDeg)&&std::isnan(g.finalDeg),"antipodal ambiguity");
  }
  auto const zero=GetDestination(90,180,0,0);
  Check(zero.lat==90&&zero.lon==180,"zero direct preserves endpoint");
  auto const fullTurn=GetDestination(40,20,360,1000);
  auto const north=GetDestination(40,20,0,1000);
  Check(fullTurn.lat==north.lat&&fullTurn.lon==north.lon,"equivalent full-turn bearing");
  for(double invalid:{std::numeric_limits<double>::quiet_NaN(),std::numeric_limits<double>::infinity(),91.0})
    Throws([&]{(void)GetInverse(invalid,0,0,0);},"invalid inverse latitude");
  Throws([]{(void)GetInverse(0,181,0,0);},"invalid inverse longitude");
  Throws([]{(void)GetDestination(0,0,361,100);},"invalid direct bearing");
  Throws([]{(void)GetDestination(0,0,0,-1);},"negative direct distance");
  Throws([]{(void)GetDestination(0,0,0,20000001);},"maximum direct distance");
  Throws([]{(void)GetDestination(90,0,0,1);},"pole direct ambiguity");
  Check(std::isnan(detail::LegacyDistance(91,0,0,0)),"invalid legacy input unavailable");

  for(int i=0;i<180;++i)
  {
    double const lat=-85.0+static_cast<double>((i*71)%171);
    double const lon=-180.0+static_cast<double>((i*113)%360);
    double const az=static_cast<double>((i*127)%360);
    double const distance=10.0+static_cast<double>((i*83711)%4000000);
    auto const p=GetDestination(lat,lon,az,distance);
    auto const g=GetInverse(lat,lon,p.lat,p.lon);
    Check(!g.approximate,"global round-trip converges");
    Near(g.distanceM,distance,.002,"global round-trip distance");
    Angle(g.initialDeg,az,1e-4,"global round-trip bearing");
  }
  std::cout<<"ExploreSense portable geodesy: "<<checks<<" checks passed\n";
}
