package app.organicmaps.terrain;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/** Internal EGB1 payload, independent 128x128 blocks, row-major index.
 * The caller must bind tile identity and dataset provenance in its outer
 * record and publish only a verified staging file. No network access. */
public final class TerrainBlockFile implements AutoCloseable
{
  private static final int MAGIC=0x45474231,HASH=32,HEADER=12+HASH,ENTRY=4+HASH;
  private static final int SIDE=TerrainHeightCodec.BLOCK_SIDE;
  private static final int MAX_SIDE=3601;
  private final RandomAccessFile file;
  private final int rows,columns,across,down;
  private final byte[] index,indexHash;
  private final long[] offsets;

  private static MessageDigest digest()
  {
    try { return MessageDigest.getInstance("SHA-256"); }
    catch(NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
  }
  private static void check() throws InterruptedIOException
  {
    if(Thread.currentThread().isInterrupted())
      throw new InterruptedIOException("DEM block file operation cancelled");
  }
  private static void dimensions(int rows,int columns)
  {
    if(rows<1 || rows>MAX_SIDE || columns<1 || columns>MAX_SIDE)
      throw new IllegalArgumentException("Invalid DEM dimensions");
  }
  private static int blocks(int n) { return (n+SIDE-1)/SIDE; }
  private static int extent(int n,int block) { return Math.min(SIDE,n-block*SIDE); }

  /** Exact upper bound including index and raw fallback, not an estimate
   * of compressed transfer size. */
  public static long maximumBytes(int rows,int columns)
  {
    dimensions(rows,columns);
    return HEADER+(long)blocks(rows)*blocks(columns)*(ENTRY+1)+2L*rows*columns;
  }

  /** Writes ONLY to an existing empty staging file. Caller owns cleanup.
   * Header and index hash bind dimensions and ordered block digests. */
  public static void write(File stage,TerrainContours.Grid grid) throws IOException
  {
    write(stage,grid,0);
  }

  static void write(File stage,TerrainContours.Grid grid,long base) throws IOException
  {
    if(stage==null || grid==null || grid.datum()!=TerrainGrid.Datum.EGM2008)
      throw new IllegalArgumentException("EGM2008 grid required");
    int rows=grid.rows(),columns=grid.columns();
    dimensions(rows,columns);
    if(base<0 || !stage.isFile() || stage.length()!=base)
      throw new IOException("Expected an empty DEM stage");
    int across=blocks(columns),down=blocks(rows);
    byte[] prefix=ByteBuffer.allocate(12).putInt(MAGIC).putInt(rows).putInt(columns).array();
    byte[] index=new byte[ENTRY*across*down];
    ByteBuffer entries=ByteBuffer.wrap(index);
    try(var out=new RandomAccessFile(stage,"rw"))
    {
      out.seek(base);out.write(prefix);
      out.write(new byte[HASH]);
      out.write(index);
      for(int by=0;by<down;by++)
        for(int bx=0;bx<across;bx++)
        {
          check();
          int nr=extent(rows,by),nc=extent(columns,bx);
          char[] codes=new char[nr*nc];
          try
          {
            for(int r=0;r<nr;r++)
              for(int c=0;c<nc;c++)
                codes[r*nc+c]=(char)TerrainHeightCodec.encode(grid.heightAt(by*SIDE+r,bx*SIDE+c));
          }
          catch(IllegalArgumentException e) { throw new IOException("Invalid EGM2008 sample",e); }
          byte[] block=TerrainHeightCodec.compress(codes,nr,nc);
          entries.putInt(block.length).put(digest().digest(block));
          out.write(block);
        }
      MessageDigest md=digest();
      md.update(prefix);md.update(index);
      out.seek(base+12);out.write(md.digest());out.write(index);
      out.getFD().sync();
    }
  }

  public TerrainBlockFile(File path) throws IOException
  {
    this(path,0);
  }

  TerrainBlockFile(File path,long base) throws IOException
  {
    file=new RandomAccessFile(path,"r");
    try
    {
      if(base<0 || base>file.length()) throw new IOException("Invalid DEM payload offset");
      file.seek(base);
      byte[] prefix=new byte[12],expected=new byte[HASH];
      file.readFully(prefix);file.readFully(expected);
      ByteBuffer header=ByteBuffer.wrap(prefix);
      if(header.getInt()!=MAGIC) throw new IOException("Unknown DEM block file");
      rows=header.getInt();columns=header.getInt();
      try { dimensions(rows,columns); }
      catch(IllegalArgumentException e) { throw new IOException("Invalid DEM block dimensions",e); }
      if(file.length()-base>maximumBytes(rows,columns)) throw new IOException("Oversized DEM block file");
      across=blocks(columns);down=blocks(rows);
      index=new byte[ENTRY*across*down];
      file.readFully(index);
      MessageDigest md=digest();md.update(prefix);md.update(index);
      if(!MessageDigest.isEqual(expected,md.digest())) throw new IOException("DEM index checksum mismatch");
      indexHash=expected;
      offsets=new long[across*down+1];offsets[0]=base+HEADER+index.length;
      ByteBuffer entries=ByteBuffer.wrap(index);
      for(int i=0;i<across*down;i++)
      {
        int length=entries.getInt();
        entries.position(entries.position()+HASH);
        int max=1+2*extent(rows,i/across)*extent(columns,i%across);
        if(length<2 || length>max) throw new IOException("Invalid indexed DEM block length");
        offsets[i+1]=offsets[i]+length;
      }
      if(offsets[offsets.length-1]!=file.length()) throw new IOException("DEM block file length mismatch");
    }
    catch(IOException | RuntimeException e) { file.close();throw e; }
  }

  byte[] indexHash() { return indexHash.clone(); }

  public int rows() { return rows; }
  public int columns() { return columns; }
  public int blockRows() { return down; }
  public int blockColumns() { return across; }

  /** Reads and verifies one block only. Returned codes are independent of
   * the file and may be cached by the caller. */
  public synchronized char[] readBlock(int by,int bx) throws IOException
  {
    if(by<0 || by>=down || bx<0 || bx>=across)
      throw new IndexOutOfBoundsException("DEM block");
    check();
    int i=by*across+bx;
    byte[] block=new byte[(int)(offsets[i+1]-offsets[i])];
    file.seek(offsets[i]);file.readFully(block);
    byte[] expected=Arrays.copyOfRange(index,i*ENTRY+4,(i+1)*ENTRY);
    if(!MessageDigest.isEqual(expected,digest().digest(block)))
      throw new IOException("DEM block checksum mismatch");
    return TerrainHeightCodec.decompress(block,extent(rows,by),extent(columns,bx));
  }

  /** Convenience single sample; bulk consumers should reuse readBlock. */
  public double heightAt(int row,int column) throws IOException
  {
    if(row<0 || row>=rows || column<0 || column>=columns)
      throw new IndexOutOfBoundsException("DEM sample");
    int by=row/SIDE,bx=column/SIDE;
    char[] values=readBlock(by,bx);
    return TerrainHeightCodec.decode(values[(row%SIDE)*extent(columns,bx)+column%SIDE]);
  }

  public void verifyAll() throws IOException
  {
    for(int by=0;by<down;by++)
      for(int bx=0;bx<across;bx++) readBlock(by,bx);
  }

  @Override public synchronized void close() throws IOException { file.close(); }
}
