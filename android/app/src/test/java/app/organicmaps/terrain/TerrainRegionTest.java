package app.organicmaps.terrain;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class TerrainRegionTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();

  @Test public void formatIndependentTileIdDoesNotAcceptPathsOrNoncanonicalAliases()
  {
    assertEquals(new TerrainTileKey(47,38),TerrainTileKey.parseCoordinateId("N47E038"));
    assertEquals(new TerrainTileKey(-1,-180),TerrainTileKey.parseCoordinateId("s01w180"));
    for(String invalid:new String[]{"N47E038.hgt","N47E038.tif","../N47E038","S00E000","N00W000","N90E000","N00E180"})
      assertThrows(IllegalArgumentException.class,()->TerrainTileKey.parseCoordinateId(invalid));
    assertEquals(new TerrainTileKey(47,38),TerrainTileKey.parse("N47E038.hgt"));
    assertThrows(IllegalArgumentException.class,()->TerrainTileKey.parse("N47E038"));
  }

  @Test public void exactBoundaryAndNegativeCoordinates()
  {
    assertEquals(List.of(new TerrainTileKey(-1,-1)),new TerrainRegion(-1,-1,0,0).tiles());
    assertEquals(List.of(new TerrainTileKey(-1,-1),new TerrainTileKey(-1,0),
        new TerrainTileKey(0,-1),new TerrainTileKey(0,0)),
        new TerrainRegion(-0.2,-0.2,0.2,0.2).tiles());
  }

  @Test public void dateLineAndPolarEdges()
  {
    assertEquals(List.of(new TerrainTileKey(89,-180),new TerrainTileKey(89,179)),
        new TerrainRegion(89.5,179.5,90,-179.5).tiles());
    assertEquals(List.of(new TerrainTileKey(-90,-180)),
        new TerrainRegion(-90,180,-89.5,-179.5).tiles());
    var nearWorld=new TerrainRegion(0,0.9,1,0.1).tiles();
    assertEquals(360,nearWorld.size());
    assertEquals(nearWorld.size(),new HashSet<>(nearWorld).size());
  }

  @Test public void worldIsBoundedAndUnique()
  {
    var keys=new TerrainRegion(-90,-180,90,180).tiles();
    assertEquals(64800,keys.size());
    assertEquals(keys.size(),new HashSet<>(keys).size());
    assertEquals(new TerrainTileKey(-90,-180),keys.get(0));
    assertEquals(new TerrainTileKey(89,179),keys.get(keys.size()-1));
  }

  @Test public void invalidOrEmptyRegionsAreRejected()
  {
    assertThrows(IllegalArgumentException.class,()->new TerrainRegion(0,0,0,1));
    assertThrows(IllegalArgumentException.class,()->new TerrainRegion(0,0,1,0));
    assertThrows(IllegalArgumentException.class,()->new TerrainRegion(0,180,1,-180));
    assertThrows(IllegalArgumentException.class,()->new TerrainRegion(0,0,91,1));
    assertThrows(IllegalArgumentException.class,()->new TerrainRegion(0,Double.NaN,1,1));
  }

  @Test public void estimatesMissingRecordsWithoutImportOrDownload() throws IOException
  {
    int bytes=2*1201*1201;
    var metadata=new HgtTerrainSource.Metadata("synthetic","1",TerrainGrid.Datum.EGM96,1201);
    var store=TerrainStore.create(folder.newFolder(),new TerrainStore.Description(
        metadata,"test fixture",2L*(bytes+76)));
    store.importTile("N00E000.hgt",new ByteArrayInputStream(new byte[bytes]));
    var plan=new TerrainRegion(0,0,1,2).plan(store);
    assertEquals(List.of(new TerrainTileKey(0,0)),plan.installed());
    assertEquals(List.of(new TerrainTileKey(0,1)),plan.missing());
    assertEquals(bytes+76L,plan.missingRecordBytes());
    assertEquals(bytes+76L,plan.remainingBudget());
    assertTrue(plan.fitsBudget());
    assertFalse(new TerrainRegion(0,0,1,3).plan(store).fitsBudget());
    assertEquals(1,store.coverage().tiles().size());
  }
}
