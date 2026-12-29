// SPDX-License-Identifier: GPL-3.0-or-later
#include "map/stored_route_edge.hpp"
#include <cstdlib>
#include <iostream>
#include <limits>
#include <stdexcept>

int main()
{
  try
  {
    auto metric=[](double x,double y,double u,double v){return std::hypot(x-u,y-v);};
    double z0=0,z1=0;
    auto require=[](bool ok,char const * message){if(!ok) throw std::runtime_error(message);};
    using stored_route_edge::Interpolate;
    require(Interpolate(0,0,100,0,-20,80,0,0,100,0,metric,z0,z1) && z0==-20 && z1==80,"full edge");
    require(Interpolate(0,0,100,0,-20,80,20,0,60,0,metric,z0,z1) &&
        std::abs(z0)<1e-9 && std::abs(z1-40)<1e-9,"clipped edge");
    require(Interpolate(100,0,0,0,80,-20,60,0,20,0,metric,z0,z1) &&
        std::abs(z0-40)<1e-9 && std::abs(z1)<1e-9,"reverse edge");
    require(!Interpolate(0,0,100,0,0,1,60,0,20,0,metric,z0,z1),"wrong direction");
    require(!Interpolate(0,0,100,0,0,1,20,2,60,0,metric,z0,z1),"unmatched geometry");
    require(!Interpolate(0,0,100,0,0,1,-2,0,60,0,metric,z0,z1),"outside segment");
    require(!Interpolate(0,0,0,0,0,1,0,0,0,0,metric,z0,z1),"degenerate");
    require(!Interpolate(179,0,-179,0,0,1,179,0,-179,0,metric,z0,z1),"date line");
    require(!Interpolate(0,0,100,0,-32768,0,0,0,100,0,metric,z0,z1),"invalid altitude");
    require(!Interpolate(0,0,100,0,0,1,std::numeric_limits<double>::quiet_NaN(),0,100,0,metric,z0,z1),"invalid point");
    require(Interpolate(0,0,100,0,0,1,0,0.5,100,0.5,metric,z0,z1),"quantization tolerance");
    std::cout << "MWM route edge projection: 11 checks passed\n";
    return EXIT_SUCCESS;
  }
  catch(std::exception const & e){std::cerr << e.what() << '\n';return EXIT_FAILURE;}
}
