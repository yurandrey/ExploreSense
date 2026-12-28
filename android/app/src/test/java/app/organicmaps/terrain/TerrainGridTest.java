package app.organicmaps.terrain;

import static org.junit.Assert.*;
import org.junit.Test;

public final class TerrainGridTest
{
  private static TerrainGrid grid(short... heights)
  {
    return new TerrainGrid(60,30,61,31,2,2,TerrainGrid.Datum.EGM96,heights);
  }

  @Test public void orientationAndBilinearInterpolation()
  {
    var g=grid((short)100,(short)200,(short)300,(short)400);
    assertEquals(100,g.height(61,30),0);
    assertEquals(200,g.height(61,31),0);
    assertEquals(300,g.height(60,30),0);
    assertEquals(400,g.height(60,31),0);
    assertEquals(250,g.height(60.5,30.5),1e-10);
    assertEquals(175,g.height(60.75,30.25),1e-10);
    assertEquals(TerrainGrid.Datum.EGM96,g.datum());
  }

  @Test public void missingNodesDoNotBecomeSeaLevel()
  {
    var g=grid((short)-40,(short)0,(short)10,TerrainGrid.NO_DATA);
    assertEquals(-40,g.height(61,30),0);
    assertEquals(0,g.height(61,31),0);
    assertEquals(-20,g.height(61,30.5),0);
    assertEquals(-15,g.height(60.5,30),0);
    assertTrue(Double.isNaN(g.height(60,31)));
    assertTrue(Double.isNaN(g.height(60.5,30.5)));
  }

  @Test public void noExtrapolationOrNonfiniteCoordinates()
  {
    var g=grid((short)1,(short)2,(short)3,(short)4);
    assertFalse(g.contains(59.999,30.5));
    assertTrue(Double.isNaN(g.height(61.001,30.5)));
    assertTrue(Double.isNaN(g.height(60.5,29.999)));
    assertTrue(Double.isNaN(g.height(60.5,31.001)));
    assertTrue(Double.isNaN(g.height(Double.NaN,30)));
    assertTrue(Double.isNaN(g.height(60,Double.POSITIVE_INFINITY)));
  }

  @Test public void nonSquareGridAndExactInteriorNode()
  {
    var g=new TerrainGrid(-2,-3,0,1,3,4,TerrainGrid.Datum.UNKNOWN,
        new short[]{0,10,20,30, 40,50,60,70, 80,90,100,110});
    assertEquals(1,g.latitudeSpacing(),0);
    assertEquals(4.0/3,g.longitudeSpacing(),1e-12);
    assertEquals(60,g.height(-1,-3+8.0/3),1e-10);
    assertEquals(55,g.height(-1,-1),1e-10);
    assertEquals(110,g.height(-2,1),0);
  }

  @Test public void ownsSamplesAndValidatesDimensions()
  {
    short[] a={1,2,3,4};
    var g=grid(a);
    a[0]=99;
    assertEquals(1,g.height(61,30),0);
    assertThrows(IllegalArgumentException.class,()->grid((short)1));
    assertThrows(IllegalArgumentException.class,()->new TerrainGrid(0,0,1,1,
        3602,2,TerrainGrid.Datum.UNKNOWN,a));
    assertThrows(IllegalArgumentException.class,()->new TerrainGrid(0,179,1,-179,
        2,2,TerrainGrid.Datum.UNKNOWN,a));
    assertThrows(IllegalArgumentException.class,()->new TerrainGrid(0,0,1,1,2,2,null,a));
    assertThrows(IllegalArgumentException.class,()->new TerrainGrid(0,0,91,1,
        2,2,TerrainGrid.Datum.UNKNOWN,a));
  }
}
