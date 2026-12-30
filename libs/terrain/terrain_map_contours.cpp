// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_map_contours.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numbers>
#include <utility>

namespace terrain
{
namespace
{
constexpr double kPi=std::numbers::pi_v<double>;

// Inputs are integer global node coordinates on a power-of-two lattice.
// Neighbors therefore call precisely the same arithmetic for shared nodes.
ContourPoint Node(MapContourRequest const & request,int row,int column)
{
  auto const cells=static_cast<std::int64_t>(request.cells);
  auto const count=(std::int64_t{1}<<request.key.zoom)*cells;
  auto const x=static_cast<std::int64_t>(request.key.x)*cells+column;
  auto const y=static_cast<std::int64_t>(request.key.y)*cells+row;
  double const u=static_cast<double>(x)/static_cast<double>(count);
  double const v=static_cast<double>(y)/static_cast<double>(count);
  return {2*std::atan(std::tanh(0.5*kPi*(1-2*v)))*180/kPi,360*u-180};
}

class SampledGrid final : public IRegularNodeGrid
{
public:
  SampledGrid(IElevationSurface const & surface,MapContourRequest const & request,
              Datum datum,std::stop_token stop)
    : m_request(request),m_datum(datum),m_side(static_cast<std::size_t>(request.cells+1))
  {
    m_latitudes.reserve(m_side);
    m_longitudes.reserve(m_side);
    m_heights.reserve(m_side*m_side);
    for(int i=0;i<=request.cells;++i)
    {
      m_latitudes.push_back(Node(m_request,i,0).latitude);
      m_longitudes.push_back(Node(m_request,0,i).longitude);
    }
    for(double lat:m_latitudes)
      for(double lon:m_longitudes)
      {
        CheckCancelled(stop);
        auto const h=surface.GetElevation(Point(lat,lon));
        m_heights.push_back(h.IsAvailable()?h.heightMeters:
            std::numeric_limits<double>::quiet_NaN());
      }
  }
  Datum GetDatum() const override { return m_datum; }
  std::size_t Rows() const override { return m_side; }
  std::size_t Columns() const override { return m_side; }
  double LatitudeAt(std::size_t row) const override { return m_latitudes.at(row); }
  double LongitudeAt(std::size_t col) const override { return m_longitudes.at(col); }
  double HeightAt(std::size_t row,std::size_t col) const override
  {
    if(row>=m_side || col>=m_side) throw std::out_of_range("Contour grid node");
    return m_heights.at(row*m_side+col);
  }
private:
  MapContourRequest m_request;
  Datum m_datum;
  std::size_t m_side;
  std::vector<double> m_latitudes,m_longitudes,m_heights;
};
}  // namespace

int MapContourInterval(int zoom,SurfaceInfo const & info)
{
  MapTileKey{zoom,0,0}.Validate();
  int const overview=zoom<=11?200:zoom==12?100:zoom==13?50:
      zoom==14?25:zoom==15?20:10;
  // A deliberately conservative floor for coarse data (e.g. GLO90).
  // This is a cartographic display rule, not a vertical accuracy estimate.
  int const floor=info.latitudeSpacingDegrees>=1.0/2400.0?20:10;
  return std::max(overview,floor);
}
void MapContourRequest::Validate() const
{
  key.Validate();
  if(key.zoom<10 || (cells!=32 && cells!=64 && cells!=128 && cells!=256))
    throw std::invalid_argument("Invalid map contour request");
}
ContourPoint MapContourRequest::NodeAt(int row,int column) const
{
  Validate();
  if(row<0 || row>cells || column<0 || column>cells)
    throw std::out_of_range("Map contour node");
  return Node(*this,row,column);
}
MapContourTile CalculateMapContours(IElevationSurface const & surface,
    MapContourRequest const & request,std::stop_token stop)
{
  request.Validate();
  CheckCancelled(stop);
  auto const info=surface.GetInfo();
  if(info.datum!=Datum::Egm2008)
    throw std::invalid_argument("Map contours require EGM2008 heights");
  int const interval=MapContourInterval(request.key.zoom,info);
  SampledGrid grid(surface,request,info.datum,stop);
  auto const cells=static_cast<std::size_t>(request.cells);
  auto extracted=ExtractContours(grid,0,cells,0,cells,interval,kMaxContourSegments,stop);
  auto paths=StitchContours(extracted.segments,stop);
  auto const nw=request.NodeAt(0,0),se=request.NodeAt(request.cells,request.cells);
  auto const center=request.NodeAt(request.cells/2,request.cells/2);
  // Display-scale candidate lengths: derive a local metric tile width,
  // not screen DPI. Candidate collision and true pixel sizes are later
  // renderer policy. Suppress marks at overview zoom.
  double const width=Distance(Point(center.latitude,nw.longitude),Point(center.latitude,se.longitude));
  double const markSpacing=std::max(1.0,width*24/256);
  double const labelSpacing=std::max(1.0,width*100/256);
  double const length=std::clamp(width*4/256,0.01,1000.0);
  bool const marksEnabled=request.hachures && request.key.zoom>=15;
  auto marks=PlaceContourMarks(paths,interval*5,labelSpacing,
      marksEnabled?markSpacing:1.0e9,length,kMaxContourCandidates,stop);
  if(!marksEnabled) marks.hachures.clear();
  // Do not paint marks into a neighbor whose data may be absent.
  // Candidates near the boundary are intentionally omitted for now.
  auto const inside=[&](ContourPoint p) {
    return p.latitude>=se.latitude && p.latitude<=nw.latitude &&
        p.longitude>=nw.longitude && p.longitude<=se.longitude;
  };
  std::erase_if(marks.hachures,[&](Hachure const & h){return !inside(h.from)||!inside(h.to);});
  CheckCancelled(stop);
  if(!(info==surface.GetInfo())) throw std::runtime_error("Contour surface changed");
  return {request.key,info,interval,interval*5,extracted.validCells,extracted.missingCells,
          std::move(paths),std::move(marks)};
}
}  // namespace terrain
