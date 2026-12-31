// SPDX-License-Identifier: GPL-3.0-or-later
#include "terrain/terrain_map_contours.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <map>
#include <set>
#include <tuple>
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
              Datum datum,std::stop_token stop,SampledGrid const * fine=nullptr)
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
    for(std::size_t row=0;row<m_side;++row)
      for(std::size_t col=0;col<m_side;++col)
      {
        CheckCancelled(stop);
        // Only sample coarse nodes belonging to at least one incomplete
        // fine cell. Each necessary coarse node is read once.
        bool needed=fine==nullptr;
        if(fine)
          for(std::size_t r=row==0?0:row-1;r<=row && r+1<m_side;++r)
            for(std::size_t c=col==0?0:col-1;c<=col && c+1<m_side;++c)
              needed=needed || !fine->CompleteCell(r,c);
        if(!needed)
        {
          m_heights.push_back(std::numeric_limits<double>::quiet_NaN());
          continue;
        }
        auto const h=surface.GetElevation(Point(m_latitudes[row],m_longitudes[col]));
        m_heights.push_back(h.IsAvailable()?h.heightMeters:
            std::numeric_limits<double>::quiet_NaN());
      }
  }
  bool CompleteCell(std::size_t row,std::size_t col) const
  {
    return std::isfinite(HeightAt(row,col)) && std::isfinite(HeightAt(row+1,col)) &&
           std::isfinite(HeightAt(row,col+1)) && std::isfinite(HeightAt(row+1,col+1));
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

namespace
{
bool AllowedInterval(int interval)
{
  return interval==5 || interval==10 || interval==20 || interval==25 ||
      interval==50 || interval==100 || interval==200;
}
}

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
  if(key.zoom<10 || (cells!=32 && cells!=64 && cells!=128 && cells!=256) ||
      (intervalMeters!=0 && !AllowedInterval(intervalMeters)))
    throw std::invalid_argument("Invalid map contour request");
}
ContourPoint MapContourRequest::NodeAt(int row,int column) const
{
  Validate();
  if(row<0 || row>cells || column<0 || column>cells)
    throw std::out_of_range("Map contour node");
  return Node(*this,row,column);
}
namespace
{
ContourMarks MakeMapMarks(MapContourRequest const & request,std::span<ContourPath const> paths,
    int interval,std::stop_token stop)
{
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
  return marks;
}
}  // namespace

MapContourTile CalculateMapContours(IElevationSurface const & surface,
    MapContourRequest const & request,std::stop_token stop)
{
  request.Validate();
  CheckCancelled(stop);
  auto const info=surface.GetInfo();
  if(info.datum!=Datum::Egm2008)
    throw std::invalid_argument("Map contours require EGM2008 heights");
  int const interval=request.intervalMeters==0?MapContourInterval(request.key.zoom,info):request.intervalMeters;
  SampledGrid grid(surface,request,info.datum,stop);
  auto const cells=static_cast<std::size_t>(request.cells);
  auto extracted=ExtractContours(grid,0,cells,0,cells,interval,kMaxContourSegments,stop);
  auto paths=StitchContours(extracted.segments,stop);
  auto marks=MakeMapMarks(request,paths,interval,stop);
  CheckCancelled(stop);
  if(!(info==surface.GetInfo())) throw std::runtime_error("Contour surface changed");
  return {request.key,info,interval,interval*5,extracted.validCells,extracted.missingCells,
          std::move(paths),std::move(marks)};
}
MapContourTile CalculatePreferredMapContours(IElevationSurface const & fine,
    IElevationSurface const & coarse,MapContourRequest const & request,std::stop_token stop)
{
  request.Validate();
  CheckCancelled(stop);
  auto const a=fine.GetInfo(),b=coarse.GetInfo();
  if(a.datum!=Datum::Egm2008 || b.datum!=Datum::Egm2008 ||
     !(a.latitudeSpacingDegrees<b.latitudeSpacingDegrees))
    throw std::invalid_argument("Invalid preferred contour sources");
  int const interval=request.intervalMeters==0?MapContourInterval(request.key.zoom,b):request.intervalMeters;
  auto const cells=static_cast<std::size_t>(request.cells);
  SampledGrid primary(fine,request,a.datum,stop);
  auto first=ExtractContours(primary,0,cells,0,cells,interval,kMaxContourSegments,stop);
  auto paths=StitchContours(first.segments,stop);
  std::size_t coarseCells=0,missing=first.missingCells;
  if(missing!=0)
  {
    SampledGrid secondary(coarse,request,b.datum,stop,&primary);
    auto second=ExtractContours(secondary,0,cells,0,cells,interval,kMaxContourSegments,stop,
        [&](std::size_t row,std::size_t col){return !primary.CompleteCell(row,col);});
    if(second.segments.size()>kMaxContourSegments-first.segments.size())
      throw std::invalid_argument("Preferred contour segment budget");
    coarseCells=second.validCells;
    missing=second.missingCells;
    auto extra=StitchContours(second.segments,stop);
    for(auto & path:extra) paths.push_back(std::move(path));
  }
  // At a mixed or incomplete tile, a downhill mark can extend into a
  // cell from another product or into a void. Conservatively omit marks
  // until source-aware mark clipping is implemented.
  auto markRequest=request;
  if((first.validCells!=0 && coarseCells!=0) || missing!=0)
    markRequest.hachures=false;
  auto marks=MakeMapMarks(markRequest,paths,interval,stop);
  CheckCancelled(stop);
  if(!(a==fine.GetInfo()) || !(b==coarse.GetInfo()))
    throw std::runtime_error("Preferred contour source changed");
  return {request.key,a,interval,interval*5,first.validCells+coarseCells,missing,
          std::move(paths),std::move(marks),b,coarseCells};
}

namespace
{
MapContourPoint Project(ContourPoint p)
{
  if(!(p.longitude>=-180 && p.longitude<=180 &&
       p.latitude>=-85.051128779807 && p.latitude<=85.051128779807))
    throw std::invalid_argument("Invalid projected contour point");
  // Same spherical projection as mercator::LatToY; do not canonicalize
  // longitude +180 to -180, or a seam segment would span the world.
  double const sine=std::sin(p.latitude*kPi/180);
  return {p.longitude,std::clamp(0.5*std::log((1+sine)/(1-sine))*180/kPi,-180.0,180.0)};
}
using StrokeKey=std::tuple<int,MapContourStroke::Kind,MapContourPoint,MapContourPoint>;

void CheckInTile(MapContourPoint p,MapTileBounds const & b)
{
  // Tolerance only for round-off of forward/inverse projection.
  constexpr double epsilon=1e-10;
  if(p.x<b.west-epsilon || p.x>b.east+epsilon ||
     p.y<b.south-epsilon || p.y>b.north+epsilon)
    throw std::invalid_argument("Contour point outside tile");
}
}  // namespace

MapContourFrame BuildMapContourFrame(std::span<MapContourTile const> tiles,
    double spacing,std::stop_token stop)
{
  if(tiles.empty() || tiles.size()>MapTileCache::kMaxVisible ||
      !(spacing>=1e-8 && spacing<=360))
    throw std::invalid_argument("Invalid contour frame request");
  CheckCancelled(stop);
  auto const & first=tiles.front();
  first.key.Validate();
  if(first.source.datum!=Datum::Egm2008 || first.key.zoom<10 ||
      !AllowedInterval(first.intervalMeters) ||
      first.majorIntervalMeters!=first.intervalMeters*5)
    throw std::invalid_argument("Invalid contour frame source or interval");
  MapContourFrame result{first.key.zoom,first.intervalMeters,first.majorIntervalMeters,{},{}};
  std::map<MapTileKey,MapContourTile const *> ordered;
  for(auto const & tile:tiles)
  {
    tile.key.Validate();
    if(tile.key.zoom!=first.key.zoom || !(tile.source==first.source) ||
        tile.fallbackSource!=first.fallbackSource ||
        tile.intervalMeters!=first.intervalMeters ||
        tile.majorIntervalMeters!=first.majorIntervalMeters ||
        !ordered.emplace(tile.key,&tile).second)
      throw std::invalid_argument("Mixed or duplicate contour tiles");
  }

  std::set<StrokeKey> seen;
  std::vector<MapContourLabel> candidates;
  std::size_t strokeInputs=0,labelInputs=0;
  auto emit=[&](ContourPoint from,ContourPoint to,int level,MapContourStroke::Kind kind,
                MapTileBounds const & bounds) {
    CheckCancelled(stop);
    if(++strokeInputs>kMaxContourSegments)
      throw std::invalid_argument("Contour frame stroke budget exceeded");
    auto a=Project(from),b=Project(to);
    CheckInTile(a,bounds);CheckInTile(b,bounds);
    if(a==b) return;
    if(b<a) std::swap(a,b);
    if(seen.emplace(level,kind,a,b).second)
      result.strokes.push_back({a,b,level,kind});
  };
  for(auto const & [key,tile]:ordered)
  {
    CheckCancelled(stop);
    auto const bounds=ProjectedTileBounds(key);
    for(auto const & path:tile->paths)
    {
      CheckCancelled(stop);
      if(path.steps.empty() || path.elevationMeters%result.intervalMeters!=0)
        throw std::invalid_argument("Invalid contour frame path");
      auto const kind=path.elevationMeters%result.majorIntervalMeters==0?
          MapContourStroke::Kind::Major:MapContourStroke::Kind::Minor;
      for(auto const & step:path.steps)
      {
        if(step.segment.elevationMeters!=path.elevationMeters)
          throw std::invalid_argument("Mixed contour path levels");
        emit(step.From(),step.To(),path.elevationMeters,kind,bounds);
      }
    }
    for(auto const & mark:tile->marks.hachures)
      emit(mark.from,mark.to,0,MapContourStroke::Kind::Hachure,bounds);
    for(auto const & label:tile->marks.labels)
    {
      CheckCancelled(stop);
      if(++labelInputs>kMaxContourCandidates)
        throw std::invalid_argument("Contour frame label budget exceeded");
      if(label.elevationMeters%result.majorIntervalMeters!=0 ||
          !(label.tangentDegrees>=0 && label.tangentDegrees<180))
        throw std::invalid_argument("Invalid contour frame label");
      auto p=Project(label.point);
      CheckInTile(p,bounds);
      candidates.push_back({p,label.elevationMeters,label.tangentDegrees});
    }
  }

  // Deterministic placement independent of tile arrival order. The
  // spatial hash tests neighboring cells only, with bounded candidates.
  std::sort(candidates.begin(),candidates.end(),[](auto const & a,auto const & b) {
    return std::tie(a.position.x,a.position.y,a.elevationMeters,a.tangentDegrees)<
           std::tie(b.position.x,b.position.y,b.elevationMeters,b.tangentDegrees);
  });
  using Cell=std::pair<std::int64_t,std::int64_t>;
  std::map<Cell,std::vector<MapContourPoint>> occupied;
  for(auto const & label:candidates)
  {
    CheckCancelled(stop);
    auto const p=label.position;
    auto const x=static_cast<std::int64_t>(std::floor(p.x/spacing));
    auto const y=static_cast<std::int64_t>(std::floor(p.y/spacing));
    bool conflict=false;
    for(int dy=-1;dy<=1 && !conflict;++dy)
      for(int dx=-1;dx<=1 && !conflict;++dx)
      {
        auto const it=occupied.find({x+dx,y+dy});
        if(it==occupied.end()) continue;
        for(auto const q:it->second)
          if(std::hypot(p.x-q.x,p.y-q.y)<spacing)
          { conflict=true;break; }
      }
    if(!conflict)
    {
      occupied[{x,y}].push_back(p);
      result.labels.push_back(label);
    }
  }
  CheckCancelled(stop);
  result.Validate();
  return result;
}

void MapContourFrame::Validate() const
{
  MapTileKey{zoom,0,0}.Validate();
  if(zoom<10 || !AllowedInterval(intervalMeters) || majorIntervalMeters!=intervalMeters*5 ||
      strokes.size()>kMaxContourSegments || labels.size()>kMaxContourCandidates)
    throw std::invalid_argument("Invalid contour render frame");
  auto const point=[](MapContourPoint p) {
    return p.x>=-180 && p.x<=180 && p.y>=-180 && p.y<=180;
  };
  double const tileWidth=360.0/(1<<zoom);
  for(auto const & stroke:strokes)
  {
    if(!point(stroke.from) || !point(stroke.to) || stroke.from==stroke.to ||
       std::abs(stroke.from.x-stroke.to.x)>tileWidth+1e-10 ||
       std::abs(stroke.from.y-stroke.to.y)>tileWidth+1e-10)
      throw std::invalid_argument("Invalid contour render segment");
    switch(stroke.kind)
    {
    case MapContourStroke::Kind::Minor:
      if(stroke.elevationMeters%intervalMeters!=0 || stroke.elevationMeters%majorIntervalMeters==0)
        throw std::invalid_argument("Invalid minor contour");
      break;
    case MapContourStroke::Kind::Major:
      if(stroke.elevationMeters%majorIntervalMeters!=0)
        throw std::invalid_argument("Invalid major contour");
      break;
    case MapContourStroke::Kind::Hachure:
      if(stroke.elevationMeters!=0) throw std::invalid_argument("Invalid hachure");
      break;
    default: throw std::invalid_argument("Unknown contour stroke kind");
    }
  }
  for(auto const & label:labels)
    if(!point(label.position) || label.elevationMeters%majorIntervalMeters!=0 ||
       !(label.tangentDegrees>=0 && label.tangentDegrees<180))
      throw std::invalid_argument("Invalid contour render label");
}

std::vector<MapContourDrawBatch> BatchMapContourStrokes(MapContourFrame const & frame,
    std::stop_token stop)
{
  CheckCancelled(stop);
  frame.Validate();
  int const n=1<<frame.zoom;
  double const step=360.0/n;
  std::map<MapTileKey,std::vector<std::size_t>> groups;
  for(std::size_t i=0;i<frame.strokes.size();++i)
  {
    CheckCancelled(stop);
    auto const & s=frame.strokes[i];
    double const x=(s.from.x+s.to.x)*0.5,y=(s.from.y+s.to.y)*0.5;
    MapTileKey const key{frame.zoom,
        std::clamp(static_cast<int>(std::floor((x+180)/step)),0,n-1),
        std::clamp(static_cast<int>(std::floor((180-y)/step)),0,n-1)};
    groups[key].push_back(i);
    // 32 input tiles, with midpoint on a boundary possibly assigned
    // to an adjacent tile. Reject arbitrary unbounded scatter.
    if(groups.size()>128) throw std::invalid_argument("Contour draw group limit");
  }
  std::vector<MapContourDrawBatch> result;
  for(auto const & [key,indices]:groups)
    for(std::size_t start=0;start<indices.size();start+=512)
    {
      CheckCancelled(stop);
      auto const count=std::min<std::size_t>(512,indices.size()-start);
      auto const first=indices.begin()+static_cast<std::ptrdiff_t>(start);
      result.push_back({key,std::vector<std::size_t>(first,first+static_cast<std::ptrdiff_t>(count))});
    }
  return result;
}
MapContourFrame CalculateMapContourViewport(IElevationSurface const & surface,
    std::span<MapTileKey const> keys,int cells,int interval,bool hachures,
    std::function<void()> const & checkpoint)
{
  if(keys.empty() || keys.size()>MapTileCache::kMaxVisible)
    throw std::invalid_argument("Invalid contour viewport size");
  std::set<MapTileKey> unique;
  for(auto key:keys)
  {
    MapContourRequest{key,cells,hachures,interval}.Validate();
    if(key.zoom!=keys.front().zoom || !unique.insert(key).second)
      throw std::invalid_argument("Invalid contour viewport keys");
  }
  auto const info=surface.GetInfo();
  std::vector<MapContourTile> tiles;
  tiles.reserve(keys.size());
  std::size_t strokes=0,labels=0;
  auto const check=[&]{if(checkpoint) checkpoint();};
  for(auto key:keys)
  {
    check();
    auto tile=CalculateMapContours(surface,{key,cells,hachures,interval});
    for(auto const & path:tile.paths) strokes+=path.steps.size();
    strokes+=tile.marks.hachures.size();
    labels+=tile.marks.labels.size();
    if(strokes>kMaxContourSegments || labels>kMaxContourCandidates)
      throw std::invalid_argument("Contour viewport geometry budget");
    tiles.push_back(std::move(tile));
  }
  check();
  if(!(info==surface.GetInfo())) throw std::runtime_error("Contour viewport source changed");
  auto const result=BuildMapContourFrame(tiles,360.0/(1<<keys.front().zoom)*0.4);
  check();
  return result;
}

MapContourFrame CalculatePreferredMapContourViewport(IElevationSurface const & fine,
    IElevationSurface const & coarse,std::span<MapTileKey const> keys,int cells,int interval,bool hachures,
    std::function<void()> const & checkpoint)
{
  if(keys.empty() || keys.size()>MapTileCache::kMaxVisible)
    throw std::invalid_argument("Invalid preferred contour viewport size");
  std::set<MapTileKey> unique;
  for(auto key:keys)
  {
    MapContourRequest{key,cells,hachures,interval}.Validate();
    if(key.zoom!=keys.front().zoom || !unique.insert(key).second)
      throw std::invalid_argument("Invalid preferred contour keys");
  }
  auto const a=fine.GetInfo(),b=coarse.GetInfo();
  std::vector<MapContourTile> tiles;
  tiles.reserve(keys.size());
  std::size_t strokes=0,labels=0;
  auto const check=[&]{if(checkpoint) checkpoint();};
  for(auto key:keys)
  {
    check();
    auto tile=CalculatePreferredMapContours(fine,coarse,{key,cells,hachures,interval});
    for(auto const & path:tile.paths) strokes+=path.steps.size();
    strokes+=tile.marks.hachures.size();
    labels+=tile.marks.labels.size();
    if(strokes>kMaxContourSegments || labels>kMaxContourCandidates)
      throw std::invalid_argument("Preferred contour viewport budget");
    tiles.push_back(std::move(tile));
  }
  check();
  if(!(a==fine.GetInfo()) || !(b==coarse.GetInfo()))
    throw std::runtime_error("Preferred contour viewport source changed");
  auto result=BuildMapContourFrame(tiles,360.0/(1<<keys.front().zoom)*0.4);
  check();
  return result;
}

std::vector<std::size_t> PlaceContourScreenLabels(ContourScreenRect viewport,
    std::span<ContourScreenRect const> candidates,std::span<ContourScreenRect const> obstacles)
{
  auto const valid=[](ContourScreenRect const & r) {
    return std::isfinite(r.left) && std::isfinite(r.top) &&
        std::isfinite(r.right) && std::isfinite(r.bottom) &&
        r.left<r.right && r.top<r.bottom;
  };
  auto const intersects=[](ContourScreenRect const & a,ContourScreenRect const & b) {
    return a.left<=b.right && a.right>=b.left && a.top<=b.bottom && a.bottom>=b.top;
  };
  std::vector<std::size_t> chosen;
  if(!valid(viewport) || candidates.size()>kMaxDisplayedContourLabels ||
      obstacles.size()>kMaxContourLabelObstacles ||
      !std::all_of(obstacles.begin(),obstacles.end(),valid))
    return chosen;
  for(std::size_t i=0;i<candidates.size();++i)
  {
    auto const & r=candidates[i];
    if(!valid(r) || r.left<viewport.left || r.top<viewport.top ||
       r.right>viewport.right || r.bottom>viewport.bottom)
      continue;
    if(std::any_of(obstacles.begin(),obstacles.end(),[&](auto const & o){return intersects(r,o);}))
      continue;
    if(std::any_of(chosen.begin(),chosen.end(),[&](auto j){return intersects(r,candidates[j]);}))
      continue;
    chosen.push_back(i);
  }
  return chosen;
}

std::vector<double> EncodeMapContourFrame(MapContourFrame const & frame)
{
  frame.Validate();
  std::vector<double> packet;
  packet.reserve(6+frame.strokes.size()*6+frame.labels.size()*4);
  packet.insert(packet.end(),{1.0,static_cast<double>(frame.zoom),static_cast<double>(frame.intervalMeters),
      static_cast<double>(frame.majorIntervalMeters),static_cast<double>(frame.strokes.size()),
      static_cast<double>(frame.labels.size())});
  for(auto const & s:frame.strokes)
    packet.insert(packet.end(),{s.from.x,s.from.y,s.to.x,s.to.y,
        static_cast<double>(s.elevationMeters),static_cast<double>(s.kind)});
  for(auto const & l:frame.labels)
    packet.insert(packet.end(),{l.position.x,l.position.y,static_cast<double>(l.elevationMeters),l.tangentDegrees});
  return packet;
}

MapContourFrame DecodeMapContourFrame(std::span<double const> packet)
{
  auto integer=[](double value,int lo,int hi) {
    if(!(value>=lo && value<=hi) || std::trunc(value)!=value)
      throw std::invalid_argument("Invalid contour packet integer");
    return static_cast<int>(value);
  };
  if(packet.size()<6 || packet.size()>kMaxContourPacket || packet[0]!=1)
    throw std::invalid_argument("Invalid contour packet");
  MapContourFrame frame{integer(packet[1],10,22),integer(packet[2],5,200),
      integer(packet[3],25,1000),{},{}};
  auto const strokes=static_cast<std::size_t>(integer(packet[4],0,static_cast<int>(kMaxContourSegments)));
  auto const labels=static_cast<std::size_t>(integer(packet[5],0,static_cast<int>(kMaxContourCandidates)));
  if(packet.size()!=6+6*strokes+4*labels)
    throw std::invalid_argument("Contour packet length");
  frame.strokes.reserve(strokes);frame.labels.reserve(labels);
  std::size_t p=6;
  for(std::size_t i=0;i<strokes;++i,p+=6)
    frame.strokes.push_back({{packet[p],packet[p+1]},{packet[p+2],packet[p+3]},
        integer(packet[p+4],std::numeric_limits<int>::min(),std::numeric_limits<int>::max()),
        static_cast<MapContourStroke::Kind>(integer(packet[p+5],0,2))});
  for(std::size_t i=0;i<labels;++i,p+=4)
    frame.labels.push_back({{packet[p],packet[p+1]},
        integer(packet[p+2],std::numeric_limits<int>::min(),std::numeric_limits<int>::max()),packet[p+3]});
  frame.Validate();
  return frame;
}
}  // namespace terrain
