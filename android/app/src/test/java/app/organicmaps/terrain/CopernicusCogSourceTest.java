package app.organicmaps.terrain;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteOrder;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class CopernicusCogSourceTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static final CopernicusDged.Product PRODUCT=CopernicusDged.Product.GLO90;
  private static final CopernicusStore.Layout COG=CopernicusStore.Layout.CROPPED_COG;
  private static final long BUDGET=32L*1024*1024;
  private static final TerrainTileKey NW=new TerrainTileKey(85,30),NE=new TerrainTileKey(85,31),
      SW=new TerrainTileKey(84,30),SE=new TerrainTileKey(84,31);

  private static File tile(File dir,TerrainTileKey key,boolean cropped) throws IOException
  {
    return CopernicusCompressedTest.writeFixture(
        new File(dir,key.fileName().replace(".hgt",".tif")),key,cropped,true,true,
        ByteOrder.LITTLE_ENDIAN,false,0);
  }
  private static CopernicusTerrainSource source(File dir) throws IOException
  { return new CopernicusTerrainSource(dir,PRODUCT,"synthetic","fixture",BUDGET,COG); }
  private static TerrainSurface.Reading at(CopernicusTerrainSource s,double lat,double lon) throws IOException
  { return s.elevation(new TerrainGeometry.Point(lat,lon)); }
  private static double z(int row,int col) { return -100.125+row*.25+col*.5; }

  @Test public void exactOwnerPlanMatchesActualFourTileInterpolation() throws IOException
  {
    File dir=folder.newFolder();
    double lat=85+.5/1200,lon=31-.5/240;
    var point=new TerrainGeometry.Point(lat,lon);
    var required=CopernicusTerrainSource.croppedOwners(PRODUCT,point);
    assertEquals(java.util.Set.of(NW,NE,SW,SE),required);
    // Each positive-weight owner is necessary: with exactly the other three,
    // the real source must report NO_TILE, and after installing it, AVAILABLE.
    for(var missing:required)
    {
      File subset=folder.newFolder();
      for(var key:required) if(!key.equals(missing)) tile(subset,key,true);
      var s=source(subset);
      assertEquals(TerrainSurface.Status.NO_TILE,s.elevation(point).status());
      tile(subset,missing,true);
      assertTrue(s.elevation(point).available());
    }
    // With only the actual owner installed, interior and exact owned boundary
    // nodes do not need any halo.
    tile(dir,NW,true);
    var s=source(dir);
    var interior=new TerrainGeometry.Point(85.5,31-1.0/120);
    assertEquals(java.util.Set.of(NW),CopernicusTerrainSource.croppedOwners(PRODUCT,interior));
    assertTrue(s.elevation(interior).available());
  }

  @Test public void actualEastNeighborOwnsBoundaryAndMissingIsNotZero() throws IOException
  {
    File dir=folder.newFolder();
    tile(dir,NW,true);
    var s=source(dir);
    double lon=31-.5/120;
    assertEquals(TerrainSurface.Status.NO_TILE,at(s,85.5,lon).status());
    assertEquals(TerrainSurface.Status.NO_TILE,at(s,85.5,31).status());
    assertEquals(z(600,119),at(s,85.5,31-1.0/120).heightMeters(),1e-8);
    tile(dir,NE,true);
    assertEquals((z(600,119)+z(600,0))/2,at(s,85.5,lon).heightMeters(),1e-8);
    assertEquals(z(600,0),at(s,85.5,31).heightMeters(),1e-8);
  }

  @Test public void southRowUsesItsOwnNativeLongitudeSpacing() throws IOException
  {
    File dir=folder.newFolder();tile(dir,NW,true);
    var s=source(dir);
    double lon=30+.25;
    assertEquals(TerrainSurface.Status.NO_TILE,at(s,85+.5/1200,lon).status());
    tile(dir,SW,true);
    assertEquals(z(0,60),at(s,85,lon).heightMeters(),1e-8);
    assertEquals((z(1199,30)+z(0,60))/2,at(s,85+.5/1200,lon).heightMeters(),1e-8);
    assertEquals(z(0,60),at(s,85,lon).heightMeters(),1e-8);
  }

  @Test public void cornerUsesFourTilesAndDoesNotBlendAcrossAbsentData() throws IOException
  {
    File dir=folder.newFolder();tile(dir,NW,true);tile(dir,NE,true);tile(dir,SW,true);
    var s=source(dir);
    double lat=85+.5/1200,lon=31-.5/240;
    assertEquals(TerrainSurface.Status.NO_TILE,at(s,lat,lon).status());
    tile(dir,SE,true);
    double upper=.25*z(1199,119)+.75*z(1199,0);
    double lower=.5*z(0,239)+.5*z(0,0);
    assertEquals((upper+lower)/2,at(s,lat,lon).heightMeters(),1e-8);
    assertEquals(z(0,0),at(s,85,31).heightMeters(),0);
    assertEquals(TerrainSurface.Status.NO_DATA,at(s,85,31+1.0/240).status());
  }

  @Test public void dateLineUsesEastNeighborAndPoleHasNoInventedSouthernRow() throws IOException
  {
    File dir=folder.newFolder();
    tile(dir,new TerrainTileKey(85,179),true);tile(dir,new TerrainTileKey(85,-180),true);
    var s=source(dir);
    assertEquals((z(600,119)+z(600,0))/2,at(s,85.5,180-.5/120).heightMeters(),1e-8);
    assertEquals(at(s,85.5,-180),at(s,85.5,180));
    assertEquals(TerrainSurface.Status.NO_DATA,at(s,-90,0).status());
  }

  @Test public void zeroWeightDoesNotRequireMissingNeighborOrVoid() throws IOException
  {
    File dir=folder.newFolder();tile(dir,NW,true);
    var s=source(dir);
    assertEquals(z(0,0),at(s,86,30).heightMeters(),0);
    assertEquals(TerrainSurface.Status.NO_DATA,at(s,86,30+1.0/120).status());
    assertEquals(z(0,2),at(s,86,30+2.0/120).heightMeters(),1e-8);
    assertEquals(z(1199,119),at(s,85+1.0/1200,30+119.0/120).heightMeters(),1e-8);
  }

  @Test public void managedLayoutSurvivesReopenAndRejectsClosedTiles() throws IOException
  {
    File dir=folder.newFolder(),input=folder.newFolder(),closedDir=folder.newFolder();
    var description=new CopernicusStore.Description(PRODUCT,"synthetic","fixture",BUDGET,COG);
    var store=CopernicusStore.create(dir,description);
    File nw=tile(input,NW,true);
    assertTrue(store.importTile(NW,nw));
    assertFalse(store.importTile(NW,nw));
    assertThrows(IOException.class,()->store.importTile(NE,tile(input,NE,false)));
    var reopened=CopernicusStore.open(dir);
    assertEquals(description,reopened.description());
    assertTrue(new File(dir,"N85E030.estc").isFile());
    reopened.verifyAll();
    var s=reopened.source(BUDGET);
    assertEquals(COG,s.layout());
    assertTrue(s.info().dataset().endsWith(" COG"));
    assertEquals(TerrainSurface.Status.NO_TILE,at(s,85.5,31-.5/120).status());
    assertTrue(reopened.importTile(NE,tile(input,NE,true)));
    assertEquals((z(600,119)+z(600,0))/2,at(s,85.5,31-.5/120).heightMeters(),1e-8);
    var closed=CopernicusStore.create(closedDir,new CopernicusStore.Description(
        PRODUCT,"synthetic","fixture",BUDGET));
    assertThrows(IOException.class,()->closed.importTile(NW,nw));
    assertEquals(CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.open(closedDir).description().layout());
  }

  @Test public void corruptionOfRequiredNeighborIsAnIoError() throws IOException
  {
    File dir=folder.newFolder(),input=folder.newFolder();
    var store=CopernicusStore.create(dir,new CopernicusStore.Description(
        PRODUCT,"synthetic","fixture",BUDGET,COG));
    store.importTile(NW,tile(input,NW,true));store.importTile(NE,tile(input,NE,true));
    try(var out=new RandomAccessFile(new File(dir,"N85E031.estc"),"rw"))
    { long offset=out.length()-1;out.seek(offset);int value=out.readUnsignedByte();
      out.seek(offset);out.writeByte(value^1); }
    var s=store.source(BUDGET);
    assertEquals(z(600,50),at(s,85.5,30+50.0/120).heightMeters(),1e-8);
    assertThrows(IOException.class,()->at(s,85.5,31-.5/120));
  }
}
