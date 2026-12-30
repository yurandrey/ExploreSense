// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <algorithm>
#include <array>
#include <bit>
#include <cstdint>
#include <span>
#include <stdexcept>
#include <string_view>
#include <utility>
#include <vector>
#include <zlib.h>

namespace exploresense::test
{
// Synthetic full-size polar GLO90 TIFF. The fixture follows the same
// sample function as the Java CopernicusCompressedTest, with independently
// generated TIFF directories and predictor byte planes.
inline float ImportSample(std::size_t row, std::size_t col)
{
  return -100.125f + static_cast<float>(row) * .25f + static_cast<float>(col) * .5f;
}

inline void PutTiffWord(std::span<std::uint8_t> bytes, std::size_t offset,
                 std::uint64_t word, std::size_t count, bool little)
{
  for (std::size_t i=0;i<count;++i)
    bytes[offset+i]=static_cast<std::uint8_t>(word >> (8*(little?i:count-1-i)));
}

inline std::vector<std::uint8_t> ImportFixture(bool cropped,bool tiled,bool compressed,
    bool predictor,bool little,bool area,int fault=0)
{
  std::size_t const rows=cropped?1200u:1201u,cols=cropped?120u:121u;
  std::size_t const width=tiled?128u:cols,height=tiled?128u:100u;
  auto const across=(cols+width-1)/width,down=(rows+height-1)/height;
  std::vector<std::vector<std::uint8_t>> blocks;
  for(std::size_t by=0;by<down;++by)
    for(std::size_t bx=0;bx<across;++bx)
    {
      auto const count=tiled?height:std::min(height,rows-by*height);
      std::vector<std::uint8_t> raw(count*width*4);
      for(std::size_t y=0;y<count;++y)
      {
        auto row=std::span(raw).subspan(y*width*4,width*4);
        for(std::size_t c=0;c<width;++c)
        {
          auto const r=by*height+y,col=bx*width+c;
          float const value=r>=rows || col>=cols?0.0f:
              r==0 && col==1?-32767.0f:ImportSample(r,col);
          auto const bits=std::bit_cast<std::uint32_t>(value);
          if(predictor)
            for(std::size_t p=0;p<4;++p)
              row[p*width+c]=static_cast<std::uint8_t>(bits>>(24-8*p));
          else PutTiffWord(row,c*4,bits,4,little);
        }
        if(predictor)
          for(std::size_t i=row.size()-1;i>0;--i)
            row[i]=static_cast<std::uint8_t>(static_cast<unsigned>(row[i])-row[i-1]);
      }
      if(compressed)
      {
        if(fault==1 && blocks.empty()) raw.push_back(42);
        uLongf n=compressBound(static_cast<uLong>(raw.size()));
        std::vector<std::uint8_t> zip(static_cast<std::size_t>(n));
        if(compress2(zip.data(),&n,raw.data(),static_cast<uLong>(raw.size()),Z_DEFAULT_COMPRESSION)!=Z_OK)
          throw std::runtime_error("Cannot compress test TIFF");
        zip.resize(static_cast<std::size_t>(n));
        if(fault==2 && blocks.empty()) zip.pop_back();
        if(fault==3 && blocks.empty()) zip.push_back(0);
        blocks.push_back(std::move(zip));
      }
      else blocks.push_back(std::move(raw));
    }
  std::vector<std::uint8_t> file(16384);
  auto put=[&](std::size_t offset,std::uint64_t value,std::size_t count){
    PutTiffWord(file,offset,value,count,little);
  };
  file[0]=file[1]=static_cast<std::uint8_t>(little?'I':'M');
  put(2,42,2);put(4,8,4);put(8,tiled?18u:17u,2);
  std::size_t pos=10;
  auto tag=[&](unsigned id,unsigned type,std::size_t count,std::uint64_t value){
    put(pos,id,2);put(pos+2,type,2);put(pos+4,count,4);
    put(pos+8,value,type==3 && count==1?2u:4u);pos+=12;
  };
  tag(254,4,1,0);tag(256,4,1,cols);tag(257,4,1,rows);tag(258,3,1,32);
  tag(259,3,1,compressed?8u:1u);tag(262,3,1,1);tag(277,3,1,1);tag(284,3,1,1);
  tag(317,3,1,predictor?3u:1u);tag(339,3,1,3);
  if(tiled)
  {
    tag(322,4,1,width);tag(323,4,1,height);
    tag(324,4,blocks.size(),512);tag(325,4,blocks.size(),1024);
  }
  else
  {
    tag(273,4,blocks.size(),512);tag(278,4,1,height);tag(279,4,blocks.size(),1024);
  }
  tag(33550,12,3,2048);tag(33922,12,6,2080);tag(34735,3,20,2200);
  tag(42113,2,7,2300);
  put(pos,cropped?3000u:0u,4);
  std::string_view const nodata="-32767";
  std::copy(nodata.begin(),nodata.end(),file.begin()+2300);
  std::size_t offset=file.size();
  for(std::size_t i=0;i<blocks.size();++i)
  {
    put(512+i*4,fault==4 && i==0?2048:offset,4);
    put(1024+i*4,blocks[i].size(),4);offset+=blocks[i].size();
  }
  auto dbl=[&](std::size_t at,double value){put(at,std::bit_cast<std::uint64_t>(value),8);};
  double const dx=1.0/120.0,dy=1.0/1200.0;
  dbl(2048,dx);dbl(2056,dy);dbl(2064,0);
  dbl(2080,0);dbl(2088,0);dbl(2096,0);
  dbl(2104,30-(area?dx/2:0));dbl(2112,86+(area?dy/2:0));dbl(2120,0);
  std::array<unsigned,20> const keys{1,1,0,4,1024,0,1,2,1025,0,1,area?1u:2u,
      2048,0,1,4326,4096,0,1,3855};
  for(std::size_t i=0;i<keys.size();++i) put(2200+2*i,keys[i],2);
  for(auto const & block:blocks) file.insert(file.end(),block.begin(),block.end());
  return file;
}


}  // namespace exploresense::test
