// SPDX-License-Identifier: GPL-3.0-or-later
#include "kml/exploresense_height_provenance.hpp"

#include <cassert>
#include <iostream>
#include <limits>

int main()
{
  using kml::ValidExploreSenseHeightProvenance;
  int checks=0;
  auto check=[&](bool result) { assert(result); ++checks; };
  check(kml::kExploreSenseMeasurementFields==14);
  check(kml::ParseExploreSenseGeometryHeightReference("WGS84_ELLIPSOID")==
      kml::ExploreSenseHeightReference::Wgs84Ellipsoid);
  check(kml::ParseExploreSenseGeometryHeightReference("EGM2008")==
      kml::ExploreSenseHeightReference::Egm2008);
  check(kml::ParseExploreSenseGeometryHeightReference("EGM96")==
      kml::ExploreSenseHeightReference::Egm96);
  check(kml::ParseExploreSenseGeometryHeightReference("unknown")==
      kml::ExploreSenseHeightReference::Unknown);
  check(kml::ExploreSenseHeightReferenceName(kml::ExploreSenseHeightReference::Wgs84Ellipsoid)==
      "WGS84_ELLIPSOID");
  check(kml::ExploreSenseHeightReferenceName(kml::ExploreSenseHeightReference::Egm2008)=="EGM2008");
  check(kml::ExploreSenseHeightReferenceName(kml::ExploreSenseHeightReference::Egm96)=="EGM96");
  check(kml::ExploreSenseHeightReferenceName(kml::ExploreSenseHeightReference::Unknown).empty());
  check(ValidExploreSenseHeightProvenance(13,0,-1,0,2,true));
  check(ValidExploreSenseHeightProvenance(13,-10,-1,0,2,true));
  check(!ValidExploreSenseHeightProvenance(13,0,1,0,2,true));
  check(!ValidExploreSenseHeightProvenance(13,0,-1,1,2,true));
  check(!ValidExploreSenseHeightProvenance(13,0,-1,0,4,true));
  check(!ValidExploreSenseHeightProvenance(13,0,-1,0,2,false));
  check(!ValidExploreSenseHeightProvenance(13,-32768,-1,0,2,true));
  check(!ValidExploreSenseHeightProvenance(13,std::numeric_limits<double>::quiet_NaN(),-1,0,2,true));
  check(ValidExploreSenseHeightProvenance(14,0,-1,5000,1,true));
  check(ValidExploreSenseHeightProvenance(14,-500,-1,-5000,1,true));
  check(!ValidExploreSenseHeightProvenance(14,-501,-1,0,1,true));
  check(!ValidExploreSenseHeightProvenance(14,11001,-1,0,1,true));
  check(!ValidExploreSenseHeightProvenance(14,1,-1,5001,1,true));
  check(!ValidExploreSenseHeightProvenance(14,1,-1,0,2,true));
  check(!ValidExploreSenseHeightProvenance(14,1,-1,0,1,false));
  check(ValidExploreSenseHeightProvenance(8,1,-1,6000,1,true));
  std::cout << "Track height provenance: " << checks << " checks passed\n";
}
