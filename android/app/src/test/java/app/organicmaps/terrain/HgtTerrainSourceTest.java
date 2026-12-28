package app.organicmaps.terrain;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class HgtTerrainSourceTest
{
  private static final int SIDE=1201;
  private static final int BYTES=2*SIDE*SIDE;
  private static final HgtTerrainSource.Metadata META=
      new HgtTerrainSource.Metadata("synthetic","1",TerrainGrid.Datum.EGM96,SIDE);
  @Rule public TemporaryFolder folder=new TemporaryFolder();

  private static void set(byte[] bytes,int r,int c,short value)
  {
    int index=2*(r*SIDE+c);
    bytes[index]=(byte)(value>>>8);
    bytes[index+1]=(byte)value;
  }

  private static void tile(File dir,TerrainTileKey key,short value) throws IOException
  {
    byte[] row=new byte[2*SIDE];
    for(int c=0;c<SIDE;c++)
    {
      row[2*c]=(byte)(value>>>8);
      row[2*c+1]=(byte)value;
    }
    try(var out=new FileOutputStream(new File(dir,key.fileName())))
    {
      for(int r=0;r<SIDE;r++) out.write(row);
    }
  }

  @Test public void tileNamesAndNegativeCoordinates()
  {
    var key=TerrainTileKey.at(-0.2,-0.1);
    assertEquals(new TerrainTileKey(-1,-1),key);
    assertEquals("S01W001.hgt",key.fileName());
    assertEquals(key,TerrainTileKey.parse("s01w001.HGT"));
    assertEquals(new TerrainTileKey(89,-180),TerrainTileKey.at(90,180));
    assertEquals(new TerrainTileKey(-90,-180),TerrainTileKey.at(-90,-180));
    for(String name:List.of("../N00E000.hgt","S00E000.hgt","N00W000.hgt","N90E000.hgt",
        "N00E180.hgt","N00E000.hgt.zip"))
      assertThrows(IllegalArgumentException.class,()->TerrainTileKey.parse(name));
    assertThrows(IllegalArgumentException.class,()->TerrainTileKey.at(Double.NaN,0));
    assertThrows(IllegalArgumentException.class,()->TerrainTileKey.at(0,181));
  }

  @Test public void exactSharedEdgesOnly()
  {
    assertEquals(List.of(new TerrainTileKey(0,0),new TerrainTileKey(-1,0),
        new TerrainTileKey(0,-1),new TerrainTileKey(-1,-1)),TerrainTileKey.candidates(0,0));
    assertEquals(List.of(new TerrainTileKey(0,-180),new TerrainTileKey(0,179)),
        TerrainTileKey.candidates(0.5,180));
    assertEquals(1,TerrainTileKey.candidates(0.00001,0.00001).size());
    assertEquals(1,TerrainTileKey.candidates(90,0.5).size());
    assertEquals(1,TerrainTileKey.candidates(-90,0.5).size());
    assertEquals(180,new TerrainTileKey(0,179).longitudeInside(-180),0);
  }

  @Test public void readerHonorsOrientationSignedEndianAndVoid() throws IOException
  {
    byte[] bytes=new byte[BYTES];
    set(bytes,0,0,(short)-123);
    set(bytes,0,SIDE-1,(short)2345);
    set(bytes,SIDE-1,0,(short)456);
    set(bytes,SIDE-1,SIDE-1,TerrainGrid.NO_DATA);
    var grid=HgtTileReader.read(new ByteArrayInputStream(bytes),bytes.length,
        new TerrainTileKey(-1,30),TerrainGrid.Datum.EGM96);
    assertEquals(-123,grid.height(0,30),0);
    assertEquals(2345,grid.height(0,31),0);
    assertEquals(456,grid.height(-1,30),0);
    assertTrue(Double.isNaN(grid.height(-1,31)));
    assertEquals(0,grid.height(-0.5,30.5),0);
    assertEquals(3601,HgtTileReader.side(2L*3601*3601));
  }

  @Test public void rejectBadSizesAndIncompleteStreams()
  {
    byte[] bytes=new byte[BYTES];
    var key=new TerrainTileKey(0,0);
    assertThrows(IOException.class,()->HgtTileReader.side(100));
    assertThrows(IOException.class,()->HgtTileReader.read(
        new ByteArrayInputStream(bytes,0,BYTES-1),BYTES,key,META.datum()));
    assertThrows(IOException.class,()->HgtTileReader.read(
        new ByteArrayInputStream(Arrays.copyOf(bytes,BYTES+1)),BYTES,key,META.datum()));
  }

  @Test public void missingPrimaryMayUseSameDatasetSharedEdge() throws IOException
  {
    File dir=folder.newFolder();
    tile(dir,new TerrainTileKey(0,179),(short)71);
    tile(dir,new TerrainTileKey(-1,-1),(short)-12);
    var source=new HgtTerrainSource(dir,META,2L*BYTES);
    var edge=source.sample(0.5,-180);
    assertEquals(HgtTerrainSource.Status.AVAILABLE,edge.status());
    assertEquals(new TerrainTileKey(0,179),edge.tile());
    assertEquals(71,edge.heightMeters(),0);
    assertEquals(edge,source.sample(0.5,180));
    assertEquals(-12,source.sample(0,0).heightMeters(),0);
    var missing=source.sample(0.01,0.01);
    assertEquals(HgtTerrainSource.Status.NO_TILE,missing.status());
    assertTrue(Double.isNaN(missing.heightMeters()));
    assertEquals(META,missing.metadata());
  }

  @Test public void primaryVoidAndCorruptionNeverSilentlyFallBack() throws IOException
  {
    File dir=folder.newFolder();
    var primary=new TerrainTileKey(0,0);
    tile(dir,primary,TerrainGrid.NO_DATA);
    tile(dir,new TerrainTileKey(-1,0),(short)99);
    var source=new HgtTerrainSource(dir,META,BYTES);
    assertEquals(HgtTerrainSource.Status.NO_DATA,source.sample(0,0.5).status());
    assertTrue(Double.isNaN(source.sample(0,0.5).heightMeters()));
    source.clearCache();
    try(var out=new FileOutputStream(new File(dir,primary.fileName()))) { out.write(1); }
    assertThrows(IOException.class,()->source.sample(0,0.5));
  }

  @Test public void lruBudgetAndExplicitRefresh() throws IOException
  {
    File dir=folder.newFolder();
    for(int i=0;i<3;i++) tile(dir,new TerrainTileKey(0,i),(short)(10+i));
    var source=new HgtTerrainSource(dir,META,2L*BYTES);
    assertEquals(10,source.sample(0.5,0.5).heightMeters(),0);
    assertEquals(11,source.sample(0.5,1.5).heightMeters(),0);
    assertEquals(10,source.sample(0.5,0.5).heightMeters(),0); // touch first
    assertEquals(12,source.sample(0.5,2.5).heightMeters(),0); // evict second
    assertEquals(2,source.cachedTiles());
    assertEquals(2L*BYTES,source.cachedSampleBytes());
    tile(dir,new TerrainTileKey(0,0),(short)20);
    tile(dir,new TerrainTileKey(0,1),(short)21);
    assertEquals(10,source.sample(0.5,0.5).heightMeters(),0);
    assertEquals(21,source.sample(0.5,1.5).heightMeters(),0);
    source.clearCache();
    assertEquals(0,source.cachedSampleBytes());
    assertEquals(20,source.sample(0.5,0.5).heightMeters(),0);
  }

  @Test public void disabledCacheAndSpacingMismatch() throws IOException
  {
    File dir=folder.newFolder();
    tile(dir,new TerrainTileKey(0,0),(short)0);
    var source=new HgtTerrainSource(dir,META,0);
    assertEquals(HgtTerrainSource.Status.AVAILABLE,source.sample(0.5,0.5).status());
    assertEquals(0,source.cachedTiles());
    var other=new HgtTerrainSource(dir,new HgtTerrainSource.Metadata(
        "synthetic","2",TerrainGrid.Datum.EGM2008,3601),BYTES);
    assertThrows(IOException.class,()->other.sample(0.5,0.5));
    assertThrows(IllegalArgumentException.class,()->new HgtTerrainSource(dir,META,
        HgtTerrainSource.MAX_CACHE_BYTES+1));
  }
  @Test public void actualOneArcSecondTileReadsFullSize() throws IOException
  {
    File dir=folder.newFolder();
    var key=new TerrainTileKey(47,38);
    File file=new File(dir,key.fileName());
    int n=3601;
    long bytes=2L*n*n;
    try(var out=new java.io.RandomAccessFile(file,"rw"))
    {
      out.setLength(bytes);
      out.seek(0);
      out.writeShort(1234);
      out.seek(bytes-2);
      out.writeShort(-56);
    }
    var metadata=new HgtTerrainSource.Metadata("synthetic-one-second","1",
        TerrainGrid.Datum.EGM96,n);
    var source=new HgtTerrainSource(dir,metadata,32L*1024*1024);
    assertEquals(1234,source.sample(48,38).heightMeters(),0);
    // Primary at the east/south vertex may be absent; use this tile.
    assertEquals(-56,source.sample(47,39).heightMeters(),0);
    assertEquals(bytes,source.cachedSampleBytes());
  }

}
