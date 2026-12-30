package app.organicmaps.terrain;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.Random;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class TerrainBlockFileTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();

  @Test public void allCodesRoundTripAndMissingIsReserved()
  {
    for(int q=0;q<65535;q++)
      assertEquals(q,TerrainHeightCodec.encode(TerrainHeightCodec.decode(q)));
    assertEquals(-1000,TerrainHeightCodec.decode(0),0);
    assertEquals(12106.8,TerrainHeightCodec.decode(65534),0);
    assertEquals(5000,TerrainHeightCodec.encode(0));
    assertEquals(65535,TerrainHeightCodec.encode(Double.NaN));
    assertTrue(Double.isNaN(TerrainHeightCodec.decode(65535)));
    assertThrows(IllegalArgumentException.class,()->TerrainHeightCodec.encode(-1000.001));
    assertThrows(IllegalArgumentException.class,()->TerrainHeightCodec.encode(12106.801));
    assertThrows(IllegalArgumentException.class,()->TerrainHeightCodec.encode(Double.POSITIVE_INFINITY));
  }

  // Shared golden vectors in tools/tests/exploresense_terrain_geometry_test.cpp.
  @Test public void nativeHeightPayloadGoldenVectors() throws Exception
  {
    char[] row={(char)5000,(char)65535,0,(char)65534,1,1,0,(char)65535};
    byte[] raw={0,0x13,(byte)0x88,(byte)0xff,(byte)0xff,0,0,(byte)0xff,(byte)0xfe,
        0,1,0,1,0,0,(byte)0xff,(byte)0xff};
    assertArrayEquals(raw,TerrainHeightCodec.compress(row,2,4));
    assertArrayEquals(row,TerrainHeightCodec.decompress(raw,2,4));
    byte[] delta={0x13,(byte)0x88,(byte)0xec,0x77,0,1,(byte)0xff,(byte)0xfe,
        0,1,0,0,(byte)0xff,(byte)0xff,(byte)0xff,(byte)0xff};
    char[] repeated=new char[128*4];
    byte[] expected=new byte[2*repeated.length];
    for(int i=0;i<64;i++)
    {
      System.arraycopy(row,0,repeated,i*8,8);
      System.arraycopy(delta,0,expected,i*16,16);
    }
    byte[] compressed=TerrainHeightCodec.compress(repeated,128,4);
    assertEquals(1,compressed[0]);
    var zip=new java.util.zip.Inflater();
    try
    {
      zip.setInput(compressed,1,compressed.length-1);
      byte[] decoded=new byte[expected.length+1];
      int pos=0;
      while(!zip.finished())
      {
        int n=zip.inflate(decoded,pos,decoded.length-pos);
        if(n==0 && !zip.finished()) fail("Truncated or oversized golden vector");
        pos+=n;
      }
      assertEquals(expected.length,pos);
      assertArrayEquals(expected,Arrays.copyOf(decoded,pos));
      assertEquals(0,zip.getRemaining());
    }
    finally { zip.end(); }
    assertArrayEquals(repeated,TerrainHeightCodec.decompress(compressed,128,4));
    // Fixed RFC1950 stream also decoded by native tests; compressed bytes
    // need not be identical across zlib versions.
    byte[] golden=java.util.HexFormat.of().parseHex(
        "01789c13ee7853cec0f8ff1f032303c37f20101ee58ff247f923860f000f75fe50");
    assertArrayEquals(repeated,TerrainHeightCodec.decompress(golden,128,4));
  }

  @Test public void quantizationErrorStaysWithinTenthMeter()
  {
    Random random=new Random(42);
    for(int i=0;i<100000;i++)
    {
      double z=-1000+random.nextDouble()*13106.8;
      assertEquals(z,TerrainHeightCodec.decode(TerrainHeightCodec.encode(z)),0.10000000001);
    }
    assertEquals(-430.2,TerrainHeightCodec.decode(TerrainHeightCodec.encode(-430.23)),1e-10);
  }

  @Test public void compressedAndRawBlocksPreserveEveryCode() throws IOException
  {
    char[] smooth=new char[128*128];
    for(int r=0;r<128;r++)
      for(int c=0;c<128;c++) smooth[r*128+c]=(char)(5000+r+c);
    smooth[5]=(char)65535;smooth[6]=0;smooth[127]=(char)65534;
    byte[] packed=TerrainHeightCodec.compress(smooth,128,128);
    assertEquals(1,packed[0]);
    assertTrue(packed.length<smooth.length);
    assertArrayEquals(smooth,TerrainHeightCodec.decompress(packed,128,128));
    char[] noise=new char[128*128];Random random=new Random(12);
    for(int i=0;i<noise.length;i++) noise[i]=(char)random.nextInt(65536);
    byte[] raw=TerrainHeightCodec.compress(noise,128,128);
    assertEquals(0,raw[0]);
    assertEquals(1+2*noise.length,raw.length);
    assertArrayEquals(noise,TerrainHeightCodec.decompress(raw,128,128));
    char[] singleton={(char)65535};
    assertArrayEquals(singleton,TerrainHeightCodec.decompress(
        TerrainHeightCodec.compress(singleton,1,1),1,1));
  }

  @Test public void malformedCompressionCannotExpandOrAcceptTrailingData() throws IOException
  {
    char[] zeros=new char[128*128];
    byte[] good=TerrainHeightCodec.compress(zeros,128,128);
    assertEquals(1,good[0]);
    assertThrows(IOException.class,()->TerrainHeightCodec.decompress(
        Arrays.copyOf(good,good.length-1),128,128));
    assertThrows(IOException.class,()->TerrainHeightCodec.decompress(
        Arrays.copyOf(good,good.length+1),128,128));
    assertThrows(IOException.class,()->TerrainHeightCodec.decompress(good,64,128));
    assertThrows(IOException.class,()->TerrainHeightCodec.decompress(new byte[]{2,0},1,1));
    assertThrows(IOException.class,()->TerrainHeightCodec.decompress(new byte[]{0,0},1,1));
  }

  private static double height(int r,int c)
  { return r==128 && c==128?Double.NaN:-450.13+r*.32+c*.17; }

  private static TerrainContours.Grid grid(TerrainGrid.Datum datum,int rows,int columns)
  {
    return new TerrainContours.Grid()
    {
      public TerrainGrid.Datum datum() { return datum; }
      public int rows() { return rows; }
      public int columns() { return columns; }
      public double latitudeAt(int row) { return 61-row*.001; }
      public double longitudeAt(int col) { return 30+col*.001; }
      public double heightAt(int row,int col) { return height(row,col); }
    };
  }

  @Test public void sharedNativeEgbFileGoldenVector() throws IOException
  {
    byte[] bytes=java.util.HexFormat.of().parseHex(
        "454742310000000200000004f954fafd8b0b38d7f6ee1cfd8c578432cc8d18623fc0e3a44525a871e9f0c5e1"
        +"00000011b184e7ffe80118c3bbcd78e563ddfdaa43e766107c5416d011ea73b8d605072a"
        +"001388ffff0000fffe000100010000ffff");
    File file=folder.newFile();
    java.nio.file.Files.write(file.toPath(),bytes);
    try(var reader=new TerrainBlockFile(file))
    {
      assertEquals(2,reader.rows());assertEquals(4,reader.columns());
      assertArrayEquals(new char[]{5000,65535,0,65534,1,1,0,65535},reader.readBlock(0,0));
      reader.verifyAll();
    }
  }

  @Test public void rectangularPartialBlocksAndRandomAccess() throws IOException
  {
    File file=folder.newFile();
    TerrainBlockFile.write(file,grid(TerrainGrid.Datum.EGM2008,259,131));
    assertTrue(file.length()<TerrainBlockFile.maximumBytes(259,131));
    try(var reader=new TerrainBlockFile(file))
    {
      assertEquals(259,reader.rows());assertEquals(131,reader.columns());
      assertEquals(3,reader.blockRows());assertEquals(2,reader.blockColumns());
      assertEquals(9,reader.readBlock(2,1).length);
      for(int[] point:new int[][]{{258,130},{0,0},{128,128},{127,127},{129,0},{0,130}})
      {
        double expected=TerrainHeightCodec.decode(TerrainHeightCodec.encode(height(point[0],point[1])));
        assertEquals(expected,reader.heightAt(point[0],point[1]),0);
      }
      reader.verifyAll();
      assertThrows(IndexOutOfBoundsException.class,()->reader.readBlock(3,0));
    }
  }

  private static void flip(File path,long position) throws IOException
  {
    try(var out=new RandomAccessFile(path,"rw"))
    {
      out.seek(position);int old=out.readUnsignedByte();
      out.seek(position);out.writeByte(old^1);
    }
  }

  @Test public void corruptionIsDetectedLocallyAndByFullVerification() throws IOException
  {
    File path=folder.newFile();
    TerrainBlockFile.write(path,grid(TerrainGrid.Datum.EGM2008,259,131));
    flip(path,path.length()-1);
    try(var reader=new TerrainBlockFile(path))
    {
      assertEquals(TerrainHeightCodec.decode(TerrainHeightCodec.encode(height(0,0))),reader.heightAt(0,0),0);
      assertThrows(IOException.class,()->reader.readBlock(2,1));
      assertThrows(IOException.class,reader::verifyAll);
    }
    flip(path,44);
    assertThrows(IOException.class,()->{try(var reader=new TerrainBlockFile(path)) { reader.verifyAll(); }});
  }

  @Test public void rejectWrongDatumExistingFileAndTruncation() throws IOException
  {
    File path=folder.newFile();
    assertThrows(IllegalArgumentException.class,()->TerrainBlockFile.write(path,
        grid(TerrainGrid.Datum.EGM96,2,2)));
    assertEquals(0,path.length());
    TerrainBlockFile.write(path,grid(TerrainGrid.Datum.EGM2008,2,2));
    long length=path.length();
    assertThrows(IOException.class,()->TerrainBlockFile.write(path,grid(TerrainGrid.Datum.EGM2008,2,2)));
    assertEquals(length,path.length());
    try(var out=new RandomAccessFile(path,"rw")) {out.setLength(length-1);}
    assertThrows(IOException.class,()->{try(var reader=new TerrainBlockFile(path)) { reader.verifyAll(); }});
  }

  @Test public void cancellationDoesNotReturnDecodedBlock() throws IOException
  {
    File path=folder.newFile();
    TerrainBlockFile.write(path,grid(TerrainGrid.Datum.EGM2008,2,2));
    try(var reader=new TerrainBlockFile(path))
    {
      Thread.currentThread().interrupt();
      try
      {
        assertThrows(java.io.InterruptedIOException.class,()->reader.readBlock(0,0));
      }
      finally { Thread.interrupted(); }
      reader.verifyAll();
    }
  }
}
