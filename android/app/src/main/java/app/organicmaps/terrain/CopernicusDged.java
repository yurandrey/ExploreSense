package app.organicmaps.terrain;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Restricted Copernicus DGED/COG reader, not a general TIFF decoder.
 * Classic TIFF, float32, north-up WGS84, original and explicitly cropped layouts.
 * EGM2008 is a declared product property, not inferred from elevations. */
public final class CopernicusDged
{
  private CopernicusDged() {}
  public enum Product
  {
    GLO30(3601),GLO90(1201);
    public final int rows;
    Product(int rows) { this.rows=rows; }
    public int columns(TerrainTileKey key)
    {
      double lat=Math.abs(key.south()+0.5);
      int n=rows-1;
      return 1+(lat<50?n:lat<60?n*2/3:lat<70?n/2:lat<80?n/3:lat<85?n/5:n/10);
    }
  }

  public static final class Tile implements TerrainContours.Grid
  {
    private final TerrainTileKey key;
    private final int rows,columns;
    private final float[] values;
    private Tile(TerrainTileKey key,int rows,int columns,float[] values)
    { this.key=key;this.rows=rows;this.columns=columns;this.values=values; }
    public TerrainTileKey key() { return key; }
    public int rows() { return rows; }
    public int columns() { return columns; }
    public long sampleBytes() { return 4L*values.length; }
    public float sampleAt(int row,int column)
    {
      if(row<0 || row>=rows || column<0 || column>=columns)
        throw new IndexOutOfBoundsException("DGED sample");
      return values[row*columns+column];
    }
    @Override public TerrainGrid.Datum datum() { return TerrainGrid.Datum.EGM2008; }
    @Override public double latitudeAt(int row)
    {
      if(row<0 || row>=rows) throw new IndexOutOfBoundsException("DGED row");
      return key.south()+1-row/(double)(rows-1);
    }
    @Override public double longitudeAt(int column)
    {
      if(column<0 || column>=columns) throw new IndexOutOfBoundsException("DGED column");
      return key.west()+column/(double)(columns-1);
    }
    @Override public double heightAt(int row,int column) { return sampleAt(row,column); }

    public double height(double latitude,double longitude)
    {
      if(!(latitude>=key.south() && latitude<=key.south()+1 &&
          longitude>=key.west() && longitude<=key.west()+1)) return Double.NaN;
      double y=index((key.south()+1-latitude)*(rows-1),rows);
      double x=index((longitude-key.west())*(columns-1),columns);
      int r=Math.min((int)Math.floor(y),rows-2),c=Math.min((int)Math.floor(x),columns-2);
      double fy=y-r,fx=x-c;
      return weighted(sampleAt(r,c),(1-fy)*(1-fx))+weighted(sampleAt(r,c+1),(1-fy)*fx)+
          weighted(sampleAt(r+1,c),fy*(1-fx))+weighted(sampleAt(r+1,c+1),fy*fx);
    }
    private static double index(double x,int size)
    {
      x=Math.max(0,Math.min(size-1,x));
      double n=Math.rint(x);
      return Math.abs(x-n)<1e-9?n:x;
    }
    private static double weighted(float z,double w) { return w==0?0:z*w; }
  }

  /** Internal canonical float payload; caller verifies the record digest. */
  static Tile readPayload(java.io.DataInputStream in,TerrainTileKey key,Product product)
      throws IOException
  {
    int rows=product.rows,cols=product.columns(key);
    float[] values=new float[rows*cols];
    byte[] row=new byte[4*cols];
    for(int r=0;r<rows;r++)
    {
      if(Thread.currentThread().isInterrupted())
        throw new java.io.InterruptedIOException("DGED record read cancelled");
      in.readFully(row);
      ByteBuffer b=ByteBuffer.wrap(row);
      for(int c=0;c<cols;c++)
      {
        float z=b.getFloat();
        if(!Float.isNaN(z) && Math.abs(z)>100000)
          throw new IOException("Invalid stored DGED elevation");
        values[r*cols+c]=z;
      }
    }
    return new Tile(key,rows,cols,values);
  }

  private record Tag(int type,long count,byte[] field) {}
  private static final long MAX_FILE=128L*1024*1024;

  private static final class Reader implements AutoCloseable
  {
    final RandomAccessFile file;
    final long length;
    final ByteOrder order;
    final Map<Integer,Tag> tags=new HashMap<>();
    final java.util.List<long[]> metadataRanges=new java.util.ArrayList<>();
    Reader(File path,boolean cropped) throws IOException
    {
      file=new RandomAccessFile(path,"r");
      try
      {
        length=file.length();
        if(length<8 || length>MAX_FILE) throw new IOException("Invalid DGED file size");
        int a=file.readUnsignedByte(),b=file.readUnsignedByte();
        if(a=='I' && b=='I') order=ByteOrder.LITTLE_ENDIAN;
        else if(a=='M' && b=='M') order=ByteOrder.BIG_ENDIAN;
        else throw new IOException("Invalid TIFF byte order");
        if(u16()!=42) throw new IOException("Only classic TIFF is supported");
        long ifd=u32();
        seek(ifd,2);
        int n=u16();
        if(n<1 || n>512 || ifd<8 || ifd+2+12L*n+4>length) throw new IOException("Invalid TIFF directory");
        metadataRanges.add(new long[]{0,8});
        metadataRanges.add(new long[]{ifd,ifd+2+12L*n+4});
        for(int i=0;i<n;i++)
        {
          int id=u16(),type=u16();long count=u32();
          byte[] field=new byte[4];file.readFully(field);
          if(tags.put(id,new Tag(type,count,field))!=null) throw new IOException("Duplicate TIFF tag");
        }
        long next=u32();
        // Full-resolution COG is the first IFD; additional overview images
        // are deliberately not decoded or used as native samples.
        if(next!=0 && (!cropped || next<8 || next>length-2 || next==ifd))
          throw new IOException("Unsupported TIFF image directory chain");
      }
      catch(IOException | RuntimeException e) { file.close();throw e; }
    }
    ByteBuffer buffer(byte[] bytes) { return ByteBuffer.wrap(bytes).order(order); }
    int u16() throws IOException
    { byte[] b=new byte[2];file.readFully(b);return buffer(b).getShort()&65535; }
    long u32() throws IOException
    { byte[] b=new byte[4];file.readFully(b);return buffer(b).getInt()&0xffffffffL; }
    void seek(long offset,long size) throws IOException
    {
      if(offset<0 || size<0 || offset>length || size>length-offset)
        throw new IOException("TIFF range outside file");
      file.seek(offset);
    }
    Tag required(int id) throws IOException
    {
      Tag t=tags.get(id);if(t==null) throw new IOException("Missing TIFF tag "+id);return t;
    }
    ByteBuffer data(Tag t,int unit,int limit) throws IOException
    {
      if(t.count<1 || t.count>limit) throw new IOException("Invalid TIFF tag count");
      int bytes=(int)t.count*unit;
      if(bytes<=4) return buffer(t.field);
      long offset=buffer(t.field).getInt()&0xffffffffL;
      byte[] raw=new byte[bytes];seek(offset,bytes);
      metadataRanges.add(new long[]{offset,offset+bytes});
      file.readFully(raw);return buffer(raw);
    }
    long[] integers(int id,int limit) throws IOException
    {
      Tag t=required(id);
      if(t.type!=3 && t.type!=4) throw new IOException("Invalid TIFF integer type");
      ByteBuffer b=data(t,t.type==3?2:4,limit);
      long[] result=new long[(int)t.count];
      for(int i=0;i<result.length;i++) result[i]=t.type==3?b.getShort()&65535:b.getInt()&0xffffffffL;
      return result;
    }
    long scalar(int id,long fallback) throws IOException
    { return tags.containsKey(id)?integers(id,1)[0]:fallback; }
    double[] doubles(int id,int count) throws IOException
    {
      Tag t=required(id);
      if(t.type!=12 || t.count!=count) throw new IOException("Invalid TIFF double tag");
      ByteBuffer b=data(t,8,count);double[] result=new double[count];
      for(int i=0;i<count;i++) result[i]=b.getDouble();
      return result;
    }
    void expect(int id,long value,long fallback) throws IOException
    { if(scalar(id,fallback)!=value) throw new IOException("Unsupported TIFF tag "+id); }
    @Override public void close() throws IOException { file.close(); }
  }

  private static boolean close(double a,double b) { return Math.abs(a-b)<=1e-10; }

  private static void validateGeo(Reader r,TerrainTileKey key,int rows,int cols,boolean cropped) throws IOException
  {
    if(r.tags.containsKey(34264)) throw new IOException("Rotated/transformed DGED unsupported");
    double[] scale=r.doubles(33550,3),tie=r.doubles(33922,6);
    if(!close(scale[0],1.0/(cols-1)) || !close(scale[1],1.0/(rows-1)) ||
        !close(tie[0],0) || !close(tie[1],0) || !close(tie[2],0) || !close(tie[5],0))
      throw new IOException("DGED grid registration mismatch");
    long[] keys=r.integers(34735,1024);
    if(keys.length<4 || keys[0]!=1 || keys[1]!=1 || keys[2]>1 || keys.length!=4+4*keys[3])
      throw new IOException("Invalid GeoKey directory");
    Map<Long,Long> values=new HashMap<>();
    for(int i=4;i<keys.length;i+=4)
    {
      long id=keys[i];
      if(id==1024 || id==1025 || id==2048 || id==2050 || id==2054 || id==4096 || id==4099)
      {
        if(keys[i+1]!=0 || keys[i+2]!=1 || values.put(id,keys[i+3])!=null)
          throw new IOException("Invalid coordinate GeoKey");
      }
    }
    long registration=values.getOrDefault(1025L,0L);
    boolean point=registration==2;
    boolean area=cropped && registration==1;
    // A PixelIsArea representation is accepted only if its pixel centers
    // are exactly the original DGED nodes, never shifted half a sample.
    if(!(point || area) ||
        !close(tie[3],key.west()-(area?scale[0]/2:0)) ||
        !close(tie[4],key.south()+1+(area?scale[1]/2:0)))
      throw new IOException("DGED grid registration mismatch");
    if(!Long.valueOf(2).equals(values.get(1024L)) ||
        !Long.valueOf(4326).equals(values.get(2048L)) ||
        values.containsKey(2050L) && !Long.valueOf(6326).equals(values.get(2050L)) ||
        values.containsKey(2054L) && !Long.valueOf(9102).equals(values.get(2054L)) ||
        values.containsKey(4096L) && !Long.valueOf(3855).equals(values.get(4096L)) ||
        values.containsKey(4099L) && !Long.valueOf(9001).equals(values.get(4099L)))
      throw new IOException("Unsupported DGED coordinate reference");
    if(r.tags.containsKey(42113))
    {
      Tag t=r.required(42113);
      if(t.type!=2) throw new IOException("Invalid no-data tag");
      ByteBuffer b=r.data(t,1,64);
      byte[] bytes=new byte[(int)t.count];b.get(bytes);
      String value=new String(bytes,StandardCharsets.US_ASCII).replace("\u0000","").trim();
      try
      {
        float missing=Float.parseFloat(value.equalsIgnoreCase("nan")?"NaN":value);
        if(missing!=-32767 && !Float.isNaN(missing)) throw new IOException("Unsupported DGED no-data value");
      }
      catch(NumberFormatException e) { throw new IOException("Invalid no-data value",e); }
    }
  }

  /** Original closed grid; supports uncompressed or zlib DEFLATE blocks. */
  public static Tile read(File file,TerrainTileKey key,Product product) throws IOException
  { return decode(file,key,product,false); }

  /** Explicitly cropped cloud representation. The removed east column and
   * south row are NaN, NOT extrapolated. Neighbor assembly is separate. */
  public static Tile readCog(File file,TerrainTileKey key,Product product) throws IOException
  { return decode(file,key,product,true); }

  private static void validateRanges(Reader r,long[] offsets,long[] sizes) throws IOException
  {
    java.util.TreeMap<Long,Long> ranges=new java.util.TreeMap<>();
    for(int i=0;i<offsets.length;i++)
    {
      long offset=offsets[i],size=sizes[i];
      if(size<=0 || offset<8) throw new IOException("Invalid TIFF block");
      r.seek(offset,size);
      var floor=ranges.floorEntry(offset);var ceil=ranges.ceilingEntry(offset);
      if(floor!=null && floor.getValue()>offset || ceil!=null && offset+size>ceil.getKey())
        throw new IOException("Overlapping TIFF blocks");
      for(long[] metadata:r.metadataRanges)
        if(offset<metadata[1] && offset+size>metadata[0])
          throw new IOException("TIFF block overlaps metadata");
      ranges.put(offset,offset+size);
    }
  }

  /** Streaming zlib decoder with an exact compressed and expanded byte
   * budget. One row and a 32 KiB input buffer, never a full expanded block. */
  private static final class Block implements AutoCloseable
  {
    final Reader r;
    final java.util.zip.Inflater inflater;
    final byte[] input;
    long remaining;
    Block(Reader r,long offset,long size,boolean compressed) throws IOException
    {
      this.r=r;remaining=size;r.seek(offset,size);
      inflater=compressed?new java.util.zip.Inflater():null;
      input=compressed?new byte[32768]:null;
    }
    private int inflate(byte[] out,int offset,int size) throws IOException
    {
      try
      {
        while(true)
        {
          if(inflater.needsInput() && remaining>0)
          {
            int n=(int)Math.min(input.length,remaining);
            r.file.readFully(input,0,n);remaining-=n;inflater.setInput(input,0,n);
          }
          int n=inflater.inflate(out,offset,size);
          if(n>0 || inflater.finished()) return n;
          if(inflater.needsDictionary() || inflater.needsInput() && remaining==0)
            throw new IOException("Truncated or unsupported TIFF DEFLATE stream");
          if(!inflater.needsInput()) throw new IOException("Stalled TIFF DEFLATE stream");
        }
      }
      catch(java.util.zip.DataFormatException e) { throw new IOException("Invalid TIFF DEFLATE stream",e); }
    }
    void row(byte[] out) throws IOException
    {
      if(inflater==null)
      {
        if(remaining<out.length) throw new IOException("Short TIFF block");
        r.file.readFully(out);remaining-=out.length;return;
      }
      int offset=0;
      while(offset<out.length)
      {
        int n=inflate(out,offset,out.length-offset);
        if(n==0) throw new IOException("Short expanded TIFF block");
        offset+=n;
      }
    }
    void finish() throws IOException
    {
      if(inflater!=null)
      {
        if(!inflater.finished() && inflate(new byte[1],0,1)!=0)
          throw new IOException("Excess expanded TIFF data");
        if(!inflater.finished() || inflater.getRemaining()!=0)
          throw new IOException("Trailing TIFF DEFLATE data");
      }
      if(remaining!=0) throw new IOException("Trailing TIFF block bytes");
    }
    @Override public void close() { if(inflater!=null) inflater.end(); }
  }

  /** TIFF floating-point predictor: accumulate the byte-plane stream,
   * then reconstruct each sample from most to least significant bytes.
   * The encoded byte-plane order is independent of TIFF byte order. */
  static void undoFloatPredictor(byte[] row)
  {
    for(int i=1;i<row.length;i++) row[i]=(byte)(row[i]+row[i-1]);
  }

  private static float predictedSample(byte[] row,int width,int c)
  {
    int bits=(row[c]&255)<<24 | (row[width+c]&255)<<16 |
        (row[2*width+c]&255)<<8 | row[3*width+c]&255;
    return Float.intBitsToFloat(bits);
  }

  private static Tile decode(File file,TerrainTileKey key,Product product,boolean cropped)
      throws IOException
  {
    if(file==null || key==null || product==null) throw new IllegalArgumentException("Missing DGED input");
    int rows=product.rows,cols=product.columns(key);
    int imageRows=rows-(cropped?1:0),imageCols=cols-(cropped?1:0);
    try(var r=new Reader(file,cropped))
    {
      r.expect(254,0,0);r.expect(256,imageCols,-1);r.expect(257,imageRows,-1);
      r.expect(258,32,-1);r.expect(262,1,-1);r.expect(274,1,1);
      r.expect(277,1,1);r.expect(284,1,1);r.expect(339,3,-1);
      r.expect(266,1,1);
      long compression=r.scalar(259,1),predictor=r.scalar(317,1);
      if(compression!=1 && compression!=8 && compression!=32946 ||
          predictor!=1 && predictor!=3 || compression==1 && predictor!=1)
        throw new IOException("Unsupported TIFF compression or predictor");
      if(r.tags.containsKey(330) && !cropped) throw new IOException("TIFF subimages unsupported");
      validateGeo(r,key,rows,cols,cropped);
      boolean tiled=r.tags.containsKey(322) || r.tags.containsKey(323) ||
          r.tags.containsKey(324) || r.tags.containsKey(325);
      int blockWidth,blockRows,across,down;
      long[] offsets,sizes;
      if(tiled)
      {
        if(r.tags.containsKey(273) || r.tags.containsKey(279))
          throw new IOException("Mixed TIFF strip/tile storage");
        long w=r.scalar(322,-1),h=r.scalar(323,-1);
        if(w<16 || w>2048 || h<16 || h>2048 || w%16!=0 || h%16!=0)
          throw new IOException("Unsupported TIFF block dimensions");
        blockWidth=(int)w;blockRows=(int)h;
        across=(imageCols+blockWidth-1)/blockWidth;down=(imageRows+blockRows-1)/blockRows;
        offsets=r.integers(324,65536);sizes=r.integers(325,65536);
      }
      else
      {
        long h=r.scalar(278,imageRows);
        if(h<1 || h>0xffffffffL) throw new IOException("Invalid TIFF strip rows");
        blockWidth=imageCols;blockRows=(int)Math.min(h,imageRows);
        across=1;down=(imageRows+blockRows-1)/blockRows;
        offsets=r.integers(273,imageRows);sizes=r.integers(279,imageRows);
      }
      if(offsets.length!=across*down || sizes.length!=offsets.length)
        throw new IOException("Invalid TIFF block inventory");
      validateRanges(r,offsets,sizes);
      float[] values=new float[rows*cols];
      if(cropped) java.util.Arrays.fill(values,Float.NaN);
      byte[] row=new byte[4*blockWidth];
      for(int by=0;by<down;by++)
        for(int bx=0;bx<across;bx++)
        {
          int i=by*across+bx;
          int count=tiled?blockRows:Math.min(blockRows,imageRows-by*blockRows);
          if(compression==1 && sizes[i]!=4L*blockWidth*count)
            throw new IOException("Invalid uncompressed TIFF block size");
          try(var block=new Block(r,offsets[i],sizes[i],compression!=1))
          {
            for(int y=0;y<count;y++)
            {
              if(Thread.currentThread().isInterrupted())
                throw new java.io.InterruptedIOException("DGED read cancelled");
              block.row(row);
              if(predictor==3) undoFloatPredictor(row);
              int destRow=by*blockRows+y;
              if(destRow>=imageRows) continue;
              int width=Math.min(blockWidth,imageCols-bx*blockWidth);
              ByteBuffer b=r.buffer(row);
              for(int c=0;c<width;c++)
              {
                float z=predictor==3?predictedSample(row,blockWidth,c):b.getFloat();
                if(z==-32767 || Float.isNaN(z)) z=Float.NaN;
                else if(Math.abs(z)>100000) throw new IOException("Invalid DGED elevation");
                values[destRow*cols+bx*blockWidth+c]=z;
              }
            }
            block.finish();
          }
        }
      return new Tile(key,rows,cols,values);
    }
  }
}
