// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;

public final class HeightReferenceTest
{
  private static final TerrainGrid.Datum EGM=TerrainGrid.Datum.EGM2008;
  private static TerrainSurface.Info info(TerrainGrid.Datum datum)
  { return new TerrainSurface.Info("fixture","1",datum,"fixture",.01,.01); }
  private static TerrainSurface.Reading ground(double z)
  { return new TerrainSurface.Reading(TerrainSurface.Status.AVAILABLE,z); }
  private static HeightReference.Height height(double z)
  { return new HeightReference.Height(z,EGM); }

  @Test public void alreadyNormalizedIsNeverCorrectedAgain() throws IOException
  {
    var h=height(-430.25);
    assertSame(h,HeightReference.normalize(h,null,null));
    assertThrows(IOException.class,()->HeightReference.normalize(
        new HeightReference.Height(120,TerrainGrid.Datum.WGS84_ELLIPSOID),null,null));
    for(var datum:new TerrainGrid.Datum[]{TerrainGrid.Datum.UNKNOWN,TerrainGrid.Datum.EGM96})
      assertThrows(IOException.class,()->HeightReference.normalize(
          new HeightReference.Height(120,datum),null,null));
    assertThrows(IllegalArgumentException.class,()->height(Double.NaN));
  }

  @Test public void observerFloorRetainsOriginalMeasuredHeight() throws IOException
  {
    for(double z:new double[]{80,100,101,101.5,102,200})
    {
      var result=HeightReference.observer(info(EGM),ground(100),height(z)).orElseThrow();
      assertEquals(z,result.actualMeters(),0);
      assertEquals(Math.max(z,101.5),result.effectiveMeters(),0);
      assertEquals(z<101.5,result.raised());
      assertFalse(result.usedSurfaceFallback());
    }
  }

  @Test public void absentMeasuredHeightUsesSurfacePlusOnePointFive() throws IOException
  {
    var result=HeightReference.observer(info(EGM),ground(-430),null).orElseThrow();
    assertNull(result.actualMeters());
    assertTrue(result.usedSurfaceFallback());
    assertFalse(result.raised());
    assertEquals(-428.5,result.effectiveMeters(),0);
    assertEquals(1.5,result.offsetMeters(),0);
  }

  @Test public void missingSurfaceAndUnconfirmedDatumNeverInventHeight() throws IOException
  {
    for(var status:new TerrainSurface.Status[]{TerrainSurface.Status.NO_DATA,TerrainSurface.Status.NO_TILE})
      assertFalse(HeightReference.observer(info(EGM),new TerrainSurface.Reading(status,Double.NaN),
          height(100)).isPresent());
    assertThrows(IOException.class,()->HeightReference.observer(info(TerrainGrid.Datum.EGM96),
        ground(100),height(100)));
    assertThrows(IOException.class,()->HeightReference.observer(info(EGM),ground(100),
        new HeightReference.Height(100,TerrainGrid.Datum.UNKNOWN)));
  }
}
