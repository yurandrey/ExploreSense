// SPDX-License-Identifier: GPL-3.0-or-later
/*
 * Cubic interpolation coefficients and algorithm adapted from
 * GeographicLib src/Geoid.cpp (Charles Karney, 2009-2020).
 * https://github.com/geographiclib/geographiclib/blob/main/src/Geoid.cpp
 * MIT/X11 license:
 * The MIT License (MIT).
 * 
 * Copyright (c) 2008-2026, Charles Karney
 * 
 * Permission is hereby granted, free of charge, to any person
 * obtaining a copy of this software and associated documentation
 * files (the "Software"), to deal in the Software without
 * restriction, including without limitation the rights to use, copy,
 * modify, merge, publish, distribute, sublicense, and/or sell copies
 * of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 * 
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 * 
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 * EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
 * MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT.  IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
 * HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER
 * DEALINGS IN THE SOFTWARE.
 * 
 */
#include "terrain/terrain_geoid.hpp"
#include "terrain/terrain_surface.hpp"
#include "terrain/terrain_decimal.hpp"

#include <algorithm>
#include <array>
#include <charconv>
#include <cmath>
#include <limits>
#include <stdexcept>
#include <string_view>
#include <utility>

namespace terrain
{
namespace
{
constexpr std::array<int,120> kRegular = {
      9, -18, -88,    0,  96,   90,   0,   0, -60, -20,
     -9,  18,   8,    0, -96,   30,   0,   0,  60, -20,
      9, -88, -18,   90,  96,    0, -20, -60,   0,   0,
    186, -42, -42, -150, -96, -150,  60,  60,  60,  60,
     54, 162, -78,   30, -24,  -90, -60,  60, -60,  60,
     -9, -32,  18,   30,  24,    0,  20, -60,   0,   0,
     -9,   8,  18,   30, -96,    0, -20,  60,   0,   0,
     54, -78, 162,  -90, -24,   30,  60, -60,  60, -60,
    -54,  78,  78,   90, 144,   90, -60, -60, -60, -60,
      9,  -8, -18,  -30, -24,    0,  20,  60,   0,   0,
     -9,  18, -32,    0,  24,   30,   0,   0, -60,  20,
      9, -18,  -8,    0, -24,  -30,   0,   0,  60,  20,
    };

constexpr std::array<int,120> kNorth = {
      0, 0, -131, 0,  138,  144, 0,   0, -102, -31,
      0, 0,    7, 0, -138,   42, 0,   0,  102, -31,
     62, 0,  -31, 0,    0,  -62, 0,   0,    0,  31,
    124, 0,  -62, 0,    0, -124, 0,   0,    0,  62,
    124, 0,  -62, 0,    0, -124, 0,   0,    0,  62,
     62, 0,  -31, 0,    0,  -62, 0,   0,    0,  31,
      0, 0,   45, 0, -183,   -9, 0,  93,   18,   0,
      0, 0,  216, 0,   33,   87, 0, -93,   12, -93,
      0, 0,  156, 0,  153,   99, 0, -93,  -12, -93,
      0, 0,  -45, 0,   -3,    9, 0,  93,  -18,   0,
      0, 0,  -55, 0,   48,   42, 0,   0,  -84,  31,
      0, 0,   -7, 0,  -48,  -42, 0,   0,   84,  31,
    };

constexpr std::array<int,120> kSouth = {
     18,  -36, -122,   0,  120,  135, 0,   0,  -84, -31,
    -18,   36,   -2,   0, -120,   51, 0,   0,   84, -31,
     36, -165,  -27,  93,  147,   -9, 0, -93,   18,   0,
    210,   45, -111, -93,  -57, -192, 0,  93,   12,  93,
    162,  141,  -75, -93, -129, -180, 0,  93,  -12,  93,
    -36,  -21,   27,  93,   39,    9, 0, -93,  -18,   0,
      0,    0,   62,   0,    0,   31, 0,   0,    0, -31,
      0,    0,  124,   0,    0,   62, 0,   0,    0, -62,
      0,    0,  124,   0,    0,   62, 0,   0,    0, -62,
      0,    0,   62,   0,    0,   31, 0,   0,    0, -31,
    -18,   36,  -64,   0,   66,   51, 0,   0, -102,  31,
     18,  -36,    2,   0,  -66,  -51, 0,   0,  102,  31,
    };
constexpr std::array<int,12> kDx{0,1,-1,0,1,2,-1,0,1,2,0,1};
constexpr std::array<int,12> kDy{-1,-1,0,0,0,0,1,1,1,1,2,2};

std::string_view Trim(std::string_view s)
{
  auto const first = s.find_first_not_of(" \t\r");
  if (first == std::string_view::npos) return {};
  return s.substr(first, s.find_last_not_of(" \t\r") - first + 1);
}

std::pair<std::string_view,std::string_view> Split(std::string_view s)
{
  s = Trim(s);
  auto const end = s.find_first_of(" \t\r");
  return end == std::string_view::npos ? std::pair{s,std::string_view{}} :
      std::pair{s.substr(0,end),Trim(s.substr(end))};
}

template <typename T> T Number(std::string_view s)
{
  T result{};
  if (s.empty()) throw std::runtime_error("Missing geoid metadata number");
  // Metadata permits one explicit leading plus sign.
  if (s.front() == '+') s.remove_prefix(1);
  if (s.empty()) throw std::runtime_error("Invalid geoid metadata number");
  if constexpr (std::is_floating_point_v<T>)
  {
    if (!ParseFiniteDecimal(s,result)) throw std::runtime_error("Invalid geoid metadata number");
  }
  else
  {
    auto const parsed = std::from_chars(s.data(),s.data()+s.size(),result);
    if (parsed.ec != std::errc{} || parsed.ptr != s.data()+s.size())
      throw std::runtime_error("Invalid geoid metadata number");
  }
  return result;
}

class Header
{
public:
  explicit Header(std::span<std::uint8_t const> bytes) : m_bytes(bytes) {}
  std::string_view Line()
  {
    auto const start = m_pos;
    while (m_pos < m_bytes.size() && m_pos < Egm2008Grid::kMaxHeader)
    {
      auto const c = m_bytes[m_pos++];
      if (c == 10)
        return Trim({reinterpret_cast<char const *>(m_bytes.data()+start),m_pos-start-1});
      if (c != 13 && c != 9 && (c < 32 || c > 126))
        throw std::runtime_error("Invalid geoid header byte");
    }
    throw std::runtime_error("Truncated or oversized geoid header");
  }
  std::size_t Position() const { return m_pos; }
private:
  std::span<std::uint8_t const> m_bytes;
  std::size_t m_pos = 0;
};

std::vector<std::uint8_t> ReadPgmBytes(IHeightBlockReader const & reader, std::uint64_t size,
    std::uint64_t base, std::stop_token stop)
{
  CheckCancelled(stop);
  if (base > size || size-base < Egm2008Grid::kSampleBytes ||
      size-base > Egm2008Grid::kSampleBytes+Egm2008Grid::kMaxHeader)
    throw std::runtime_error("Invalid geoid raster length");
  std::vector<std::uint8_t> bytes(static_cast<std::size_t>(size-base));
  for (std::size_t i=0;i<bytes.size();)
  {
    CheckCancelled(stop);
    auto const count = std::min<std::size_t>(32768,bytes.size()-i);
    reader.Read(base+i,std::span(bytes).subspan(i,count));
    i += count;
  }
  CheckCancelled(stop);
  if (reader.Size()!=size) throw std::runtime_error("Geoid resource changed");
  return bytes;
}
}  // namespace

Egm2008Grid::Egm2008Grid(std::vector<std::uint8_t> bytes,std::size_t dataOffset,
    double offset,double scale)
  : m_bytes(std::move(bytes)),m_dataOffset(dataOffset),m_offset(offset),m_scale(scale)
{}

Egm2008Grid Egm2008Grid::ReadPgm(IHeightBlockReader const & reader,std::stop_token stop)
{
  return Parse(ReadPgmBytes(reader,reader.Size(),0,stop),stop);
}

Egm2008Grid Egm2008Grid::ReadResource(IHeightBlockReader const & reader,std::stop_token stop)
{
  CheckCancelled(stop);
  auto const size=reader.Size();
  if (size<36+kSampleBytes || size>36+kSampleBytes+kMaxHeader)
    throw std::runtime_error("Invalid ESG1 size");
  std::array<std::uint8_t,36> header{};
  reader.Read(0,header);
  CheckCancelled(stop);
  if (header[0]!='E'||header[1]!='S'||header[2]!='G'||header[3]!='1')
    throw std::runtime_error("Unknown geoid resource format");
  auto bytes=ReadPgmBytes(reader,size,36,stop);
  auto const digest=Sha256(bytes);
  CheckCancelled(stop);
  if (!std::equal(digest.begin(),digest.end(),header.begin()+4))
    throw std::runtime_error("Geoid resource checksum mismatch");
  return Parse(std::move(bytes),stop);
}

Egm2008Grid Egm2008Grid::Parse(std::vector<std::uint8_t> bytes,std::stop_token stop)
{
  CheckCancelled(stop);
  Header header(bytes);
  if (header.Line()!="P5") throw std::runtime_error("Expected binary geoid PGM");
  double offset=std::numeric_limits<double>::quiet_NaN(),scale=offset;
  bool sawOffset=false,sawScale=false;
  std::string_view line;
  while (true)
  {
    line=header.Line();
    if (line.empty()) continue;
    if (line.front()!='#') break;
    auto const [name,value]=Split(line.substr(1));
    if (name=="Offset")
    {
      if (sawOffset) throw std::runtime_error("Duplicate geoid offset");
      sawOffset=true;offset=Number<double>(value);
    }
    else if (name=="Scale")
    {
      if (sawScale) throw std::runtime_error("Duplicate geoid scale");
      sawScale=true;scale=Number<double>(value);
    }
  }
  auto const [width,height]=Split(line);
  if (Number<int>(width)!=kWidth || Number<int>(height)!=kHeight || header.Line()!="65535")
    throw std::runtime_error("Expected five-minute geoid PGM");
  if (!std::isfinite(offset)||!std::isfinite(scale)||scale<=0||offset< -200||offset>200||
      offset+scale*65535.0>200)
    throw std::runtime_error("Invalid geoid offset or scale");
  auto const start=header.Position();
  if (bytes.size()-start!=kSampleBytes) throw std::runtime_error("Wrong geoid raster length");
  Egm2008Grid grid(std::move(bytes),start,offset,scale);
  int const north=grid.Raw(0,0),south=grid.Raw(0,kHeight-1);
  for (int c=1;c<kWidth;++c)
  {
    CheckCancelled(stop);
    if (grid.Raw(c,0)!=north||grid.Raw(c,kHeight-1)!=south)
      throw std::runtime_error("Geoid pole row not constant");
  }
  return grid;
}

int Egm2008Grid::Raw(int x,int y) const
{
  if (y<0) { y=-y;x+=kWidth/2; }
  else if (y>=kHeight) { y=2*(kHeight-1)-y;x+=kWidth/2; }
  auto const col=static_cast<std::size_t>((x%kWidth+kWidth)%kWidth);
  auto const index=m_dataOffset+2*(static_cast<std::size_t>(y)*kWidth+col);
  return (static_cast<int>(m_bytes[index])<<8)|m_bytes[index+1];
}

double Egm2008Grid::Separation(Point const & point) const
{
  double x=point.longitude()*12,y=-point.latitude()*12;
  int const ix=static_cast<int>(std::floor(x));
  int iy=std::min((kHeight-1)/2-1,static_cast<int>(std::floor(y)));
  x-=ix;y-=iy;iy+=(kHeight-1)/2;
  auto const & matrix=iy==0?kNorth:iy==kHeight-2?kSouth:kRegular;
  double const denominator=iy==0||iy==kHeight-2?372.0:240.0;
  std::array<double,10> t{};
  for (std::size_t j=0;j<kDx.size();++j)
  {
    double const v=Raw(ix+kDx[j],iy+kDy[j]);
    for (std::size_t i=0;i<t.size();++i) t[i]+=v*matrix[10*j+i];
  }
  for (auto & v:t) v/=denominator;
  double const h=t[0]+x*(t[1]+x*(t[3]+x*t[6]))+
      y*(t[2]+x*(t[4]+x*t[7])+y*(t[5]+x*t[8]+y*t[9]));
  return m_offset+m_scale*h;
}

double Egm2008Grid::OrthometricHeight(Point const & point,double ellipsoidalMeters) const
{
  if (!std::isfinite(ellipsoidalMeters))
    throw std::invalid_argument("Invalid ellipsoidal height");
  return ellipsoidalMeters-Separation(point);
}
double Egm2008Grid::EllipsoidalHeight(Point const & point,double orthometricMeters) const
{
  if(!std::isfinite(orthometricMeters))
    throw std::invalid_argument("Invalid orthometric height");
  double const height=orthometricMeters+Separation(point);
  if(!std::isfinite(height))
    throw std::invalid_argument("Invalid converted ellipsoidal height");
  return height;
}

EarthPosition Egm2008Grid::EarthPositionAt(Point const & point,double orthometricMeters) const
{
  return ToEarthPosition(point,EllipsoidalHeight(point,orthometricMeters));
}
}  // namespace terrain
