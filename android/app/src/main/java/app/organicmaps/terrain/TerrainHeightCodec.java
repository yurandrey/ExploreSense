package app.organicmaps.terrain;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import java.util.zip.DataFormatException;

/** Canonical EGM2008 height codes. Lossless compression applies AFTER
 * quantization. No per-tile offsets; 65535 is reserved for missing data. */
public final class TerrainHeightCodec
{
  public static final int NO_DATA=65535;
  public static final double MIN_HEIGHT=-1000,MAX_HEIGHT=12106.8;
  public static final int BLOCK_SIDE=128;
  private TerrainHeightCodec() {}

  public static int encode(double height)
  {
    if(Double.isNaN(height)) return NO_DATA;
    if(!(height>=MIN_HEIGHT && height<=MAX_HEIGHT))
      throw new IllegalArgumentException("Elevation outside canonical range");
    return (int)Math.round((height+1000)*5);
  }

  public static double decode(int code)
  {
    if(code<0 || code>NO_DATA) throw new IllegalArgumentException("Invalid elevation code");
    return code==NO_DATA?Double.NaN:(code-5000)/5.0;
  }

  private static void dimensions(int rows,int columns)
  {
    if(rows<1 || rows>BLOCK_SIDE || columns<1 || columns>BLOCK_SIDE)
      throw new IllegalArgumentException("Invalid height block dimensions");
  }

  private static void check() throws InterruptedIOException
  {
    if(Thread.currentThread().isInterrupted())
      throw new InterruptedIOException("Height block operation cancelled");
  }

  /** Encoding byte 0 = raw big-endian codes, 1 = zlib of row-wise
   * modular UInt16 differences. Predictors reset on every row; missing
   * values are ordinary codes for prediction and survive exactly.
   * Raw fallback guarantees size <= 1+2*rows*columns. */
  public static byte[] compress(char[] codes,int rows,int columns) throws IOException
  {
    dimensions(rows,columns);
    if(codes==null || codes.length!=rows*columns)
      throw new IllegalArgumentException("Wrong height block size");
    check();
    byte[] raw=new byte[1+2*codes.length],delta=new byte[2*codes.length];
    var original=ByteBuffer.wrap(raw);original.position(1);
    var differences=ByteBuffer.wrap(delta);
    for(int r=0;r<rows;r++)
    {
      int previous=0;
      for(int c=0;c<columns;c++)
      {
        int value=codes[r*columns+c];
        original.putChar((char)value);
        differences.putChar((char)(value-previous));
        previous=value;
      }
    }
    var zip=new Deflater(Deflater.DEFAULT_COMPRESSION);
    try
    {
      byte[] compressed=new byte[raw.length];
      compressed[0]=1;
      zip.setInput(delta);zip.finish();
      int size=1;
      while(!zip.finished() && size<compressed.length)
      {
        check();
        int n=zip.deflate(compressed,size,compressed.length-size);
        if(n==0 && !zip.finished()) throw new IOException("Height compressor stalled");
        size+=n;
      }
      return zip.finished() && size<raw.length?java.util.Arrays.copyOf(compressed,size):raw;
    }
    finally { zip.end(); }
  }

  public static char[] decompress(byte[] block,int rows,int columns) throws IOException
  {
    dimensions(rows,columns);
    int size=2*rows*columns;
    if(block==null || block.length<2 || block.length>size+1)
      throw new IOException("Invalid height block length");
    check();
    char[] result=new char[rows*columns];
    if(block[0]==0)
    {
      if(block.length!=size+1) throw new IOException("Wrong raw height block length");
      ByteBuffer b=ByteBuffer.wrap(block);b.position(1);
      for(int i=0;i<result.length;i++) result[i]=b.getChar();
      return result;
    }
    if(block[0]!=1) throw new IOException("Unknown height block encoding");
    byte[] delta=new byte[size];
    var zip=new Inflater();
    try
    {
      zip.setInput(block,1,block.length-1);
      int position=0;
      while(position<size)
      {
        check();
        int n=zip.inflate(delta,position,size-position);
        if(n==0) throw new IOException("Truncated or stalled height block");
        position+=n;
      }
      if(!zip.finished() && zip.inflate(new byte[1])!=0)
        throw new IOException("Excess expanded height data");
      if(!zip.finished() || zip.getRemaining()!=0)
        throw new IOException("Incomplete or trailing height compression stream");
    }
    catch(DataFormatException e) { throw new IOException("Invalid compressed height data",e); }
    finally { zip.end(); }
    ByteBuffer b=ByteBuffer.wrap(delta);
    for(int r=0;r<rows;r++)
    {
      int previous=0;
      for(int c=0;c<columns;c++)
      {
        previous=(previous+b.getChar())&65535;
        result[r*columns+c]=(char)previous;
      }
    }
    return result;
  }
}
