package app.organicmaps.terrain;

import java.util.List;
import java.util.ArrayList;
import java.util.Set;
import java.util.HashSet;
import org.junit.Test;
import static org.junit.Assert.*;

public final class TerrainMapRegionTest
{
  private static TerrainGeometry.Point p(double lat,double lon)
  { return new TerrainGeometry.Point(lat,lon); }

  @Test public void rotatedLocalViewportUsesAllSampleExtrema()
  {
    var r=TerrainMapRegion.envelope(p(60,25),List.of(
        p(59.5,24.9),p(60.2,24.4),p(60.6,25.1),p(59.8,25.5),
        p(60.7,25),p(59.9,24.3)));
    assertEquals(59.5,r.south(),1e-10);
    assertEquals(24.3,r.west(),1e-10);
    assertEquals(60.7,r.north(),1e-10);
    assertEquals(25.5,r.east(),1e-10);
  }

  @Test public void crossingDatelineDoesNotSelectWholeWorld()
  {
    var points=List.of(p(60,179.6),p(60,-179.7),p(60.5,179.5),p(60.5,-179.8));
    for(var center:List.of(p(60.25,179.9),p(60.25,-179.9)))
    {
      var r=TerrainMapRegion.envelope(center,points);
      assertEquals(179.5,r.west(),1e-10);
      assertEquals(-179.7,r.east(),1e-10);
      assertEquals(Set.of(new TerrainTileKey(60,179),new TerrainTileKey(60,-180)),
          new HashSet<>(r.tiles()));
    }
  }

  @Test public void roundingIsOutwardAndSmallRegionsRemainNonempty()
  {
    var r=TerrainMapRegion.envelope(p(60.1234565,25.1234565),List.of(
        p(60.1234564,25.1234564),p(60.1234566,25.1234564),
        p(60.1234564,25.1234566),p(60.1234566,25.1234566)));
    assertTrue(r.south()<=60.1234564 && r.north()>=60.1234566);
    assertTrue(r.west()<=25.1234564 && r.east()>=25.1234566);
    assertEquals(1,r.tiles().size());
  }

  @Test public void broadOrDegenerateViewsRequireZoom()
  {
    assertThrows(IllegalArgumentException.class,()->TerrainMapRegion.envelope(p(0,0),
        List.of(p(-20,-100),p(-20,100),p(20,-100),p(20,100))));
    assertThrows(IllegalArgumentException.class,()->TerrainMapRegion.envelope(p(0,0),
        List.of(p(-40,-1),p(-40,1),p(40,-1),p(40,1))));
    assertThrows(IllegalArgumentException.class,()->TerrainMapRegion.envelope(p(0,0),
        List.of(p(0,-1),p(0,1),p(0,2),p(0,3))));
  }

  @Test public void invalidAndExcessiveSampleInventoriesRejected()
  {
    assertThrows(IllegalArgumentException.class,()->TerrainMapRegion.envelope(p(0,0),
        List.of(p(0,0))));
    List<TerrainGeometry.Point> points=new ArrayList<>();
    for(int i=0;i<65;i++) points.add(p(1,1));
    assertThrows(IllegalArgumentException.class,()->TerrainMapRegion.envelope(p(0,0),points));
    assertThrows(IllegalArgumentException.class,()->TerrainMapRegion.envelope(null,points));
  }
}
