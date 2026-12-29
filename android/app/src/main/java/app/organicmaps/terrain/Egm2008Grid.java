package app.organicmaps.terrain;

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

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Offline WGS84 geoid separation N, not terrain elevation.
 * Strict GeographicLib five-minute binary PGM layout. Immutable grid. */
public final class Egm2008Grid
{
  public static final int WIDTH=4320,HEIGHT=2161;
  public static final long SAMPLE_BYTES=2L*WIDTH*HEIGHT;
  static final int MAX_HEADER=4096;
  private final char[] codes;
  private final double offset,scale;
  private static final int[] REGULAR={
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
  private static final int[] NORTH={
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
  private static final int[] SOUTH={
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

  private static final int[] DX={0,1,-1,0,1,2,-1,0,1,2,0,1};
  private static final int[] DY={-1,-1,0,0,0,0,1,1,1,1,2,2};

  private Egm2008Grid(char[] codes,double offset,double scale)
  { this.codes=codes;this.offset=offset;this.scale=scale; }

  private static final class Header
  {
    final InputStream in;
    int count;
    Header(InputStream in) { this.in=in; }
    String line() throws IOException
    {
      var text=new java.io.ByteArrayOutputStream();
      while(true)
      {
        if(++count>MAX_HEADER) throw new IOException("Oversized geoid header");
        int c=in.read();
        if(c<0) throw new IOException("Truncated geoid header");
        if(c==10) return text.toString(StandardCharsets.US_ASCII.name()).trim();
        if(c!=13 && c!=9 && (c<32 || c>126)) throw new IOException("Invalid geoid header");
        text.write(c);
      }
    }
  }

  /** Does not close the supplied stream. File authenticity must be
   * established by the resource installer, not by PGM metadata. */
  public static Egm2008Grid read(InputStream input) throws IOException
  {
    if(input==null) throw new IllegalArgumentException("Missing geoid input");
    var in=new DataInputStream(new BufferedInputStream(input,32768));
    var h=new Header(in);
    if(!h.line().equals("P5")) throw new IOException("Expected binary geoid PGM");
    double offset=Double.NaN,scale=Double.NaN;
    boolean sawOffset=false,sawScale=false;
    try
    {
      String line;
      while((line=h.line()).startsWith("#") || line.isEmpty())
      {
        if(line.isEmpty()) continue;
        var parts=line.substring(1).trim().split("\\s+",2);
        if(parts[0].equals("Offset"))
        {
          if(sawOffset || parts.length!=2) throw new IOException("Invalid geoid offset");
          sawOffset=true;offset=Double.parseDouble(parts[1]);
        }
        if(parts[0].equals("Scale"))
        {
          if(sawScale || parts.length!=2) throw new IOException("Invalid geoid scale");
          sawScale=true;scale=Double.parseDouble(parts[1]);
        }
      }
      var size=line.split("\\s+");
      if(size.length!=2 || Integer.parseInt(size[0])!=WIDTH ||
          Integer.parseInt(size[1])!=HEIGHT || !h.line().equals("65535"))
        throw new IOException("Expected five-minute geoid grid");
    }
    catch(NumberFormatException e) { throw new IOException("Invalid geoid metadata",e); }
    if(!Double.isFinite(offset) || !Double.isFinite(scale) || scale<=0 ||
        offset< -200 || offset>200 || offset+scale*65535>200)
      throw new IOException("Invalid geoid scale or offset");
    char[] values=new char[WIDTH*HEIGHT];
    for(int r=0;r<HEIGHT;r++)
    {
      if(Thread.currentThread().isInterrupted())
        throw new java.io.InterruptedIOException("Geoid read cancelled");
      for(int c=0;c<WIDTH;c++) values[r*WIDTH+c]=in.readChar();
    }
    if(in.read()!=-1) throw new IOException("Trailing geoid raster bytes");
    for(int c=1;c<WIDTH;c++)
      if(values[c]!=values[0] || values[(HEIGHT-1)*WIDTH+c]!=values[(HEIGHT-1)*WIDTH])
        throw new IOException("Geoid pole row is not constant");
    return new Egm2008Grid(values,offset,scale);
  }

  private int raw(int x,int y)
  {
    if(y<0) { y=-y;x+=WIDTH/2; }
    else if(y>=HEIGHT) { y=2*(HEIGHT-1)-y;x+=WIDTH/2; }
    return codes[y*WIDTH+Math.floorMod(x,WIDTH)];
  }

  /** Weighted cubic fit with pole-specific constraints, same stencil as
   * GeographicLib. Longitude is periodic; no extrapolation in latitude. */
  public double separation(TerrainGeometry.Point point)
  {
    if(point==null) throw new IllegalArgumentException("Missing geoid position");
    double x=point.longitude()*12,y=-point.latitude()*12;
    int ix=(int)Math.floor(x),iy=Math.min((HEIGHT-1)/2-1,(int)Math.floor(y));
    x-=ix;y-=iy;iy+=(HEIGHT-1)/2;
    int[] matrix=iy==0?NORTH:iy==HEIGHT-2?SOUTH:REGULAR;
    double denominator=matrix==REGULAR?240:372;
    double[] t=new double[10];
    for(int j=0;j<DX.length;j++)
    {
      int v=raw(ix+DX[j],iy+DY[j]);
      for(int i=0;i<t.length;i++) t[i]+=(double)v*matrix[10*j+i];
    }
    for(int i=0;i<t.length;i++) t[i]/=denominator;
    double h=t[0]+x*(t[1]+x*(t[3]+x*t[6]))+
        y*(t[2]+x*(t[4]+x*t[7])+y*(t[5]+x*t[8]+y*t[9]));
    return offset+scale*h;
  }

  /** H = h - N. Input must be an actual WGS84 ellipsoidal height. */
  public double orthometricHeight(TerrainGeometry.Point point,double ellipsoidalMeters)
  {
    if(!Double.isFinite(ellipsoidalMeters)) throw new IllegalArgumentException("Invalid ellipsoid height");
    return ellipsoidalMeters-separation(point);
  }
}
