// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class TerrainObserverToolsTest
{
  private static final TerrainGeometry.Point ORIGIN=new TerrainGeometry.Point(45,0);
  private static final TerrainGeometry.Point TARGET=TerrainGeometry.destination(ORIGIN,90,1000);
  private static final TerrainGrid.Datum EGM=TerrainGrid.Datum.EGM2008;
  private static final TerrainViewshed.Settings AREA=new TerrainViewshed.Settings(1000,36,10,1);
  private static final TerrainVisibility.Settings LINE=new TerrainVisibility.Settings(50,100,1);
  private static final long START=1718928000000L,END=START+86400000L;

  private static TerrainSurface.Info info(TerrainGrid.Datum datum)
  { return new TerrainSurface.Info("fixture","1",datum,"fixture",.01,.01); }
  private static TerrainSurface.Reading h(double z)
  { return new TerrainSurface.Reading(TerrainSurface.Status.AVAILABLE,z); }
  private static HeightReference.Height actual(double z)
  { return new HeightReference.Height(z,EGM); }
  private static TerrainSurface flat(TerrainGrid.Datum datum)
  {
    return new TerrainSurface()
    {
      public Info info() { return TerrainObserverToolsTest.info(datum); }
      public Reading elevation(TerrainGeometry.Point p) { return h(100); }
    };
  }

  @Test public void allFourToolsUseSameObserverPolicy() throws IOException
  {
    var s=flat(EGM);
    for(double height:new double[]{50,101,101.5,102,200})
    {
      var a=actual(height);
      double expected=Math.max(height,101.5)-100;
      var line=TerrainObserverTools.visibility(s,ORIGIN,a,TARGET,2,LINE,()->false);
      var area=TerrainObserverTools.viewshed(s,ORIGIN,a,2,AREA,()->false);
      var horizon=TerrainObserverTools.horizon(s,ORIGIN,a,AREA,()->false);
      var sun=TerrainObserverTools.sun(s,ORIGIN,a,AREA,START,END,()->false);
      assertEquals(expected,line.calculation().observerOffsetMeters(),0);
      assertEquals(expected,area.calculation().observerOffsetMeters(),0);
      assertEquals(expected,horizon.calculation().observerOffsetMeters(),0);
      assertEquals(expected,sun.calculation().horizon().observerOffsetMeters(),0);
      assertEquals(height,line.observer().orElseThrow().actualMeters(),0);
      assertEquals(height<101.5,line.observer().orElseThrow().raised());
      assertEquals(horizon.observer(),sun.observer());
      assertEquals(height,a.meters(),0);
    }
  }

  @Test public void absentActualHeightUsesDsmAndHigherObserverChangesSkyline() throws IOException
  {
    var s=flat(EGM);
    var low=TerrainObserverTools.sun(s,ORIGIN,null,AREA,START,END,()->false);
    var high=TerrainObserverTools.sun(s,ORIGIN,actual(200),AREA,START,END,()->false);
    assertTrue(low.observer().orElseThrow().usedSurfaceFallback());
    assertEquals(101.5,low.observer().orElseThrow().effectiveMeters(),0);
    assertTrue(low.calculation().complete());assertTrue(high.calculation().complete());
    assertTrue(high.calculation().horizon().angleAt(90)<low.calculation().horizon().angleAt(90));
    assertTrue(high.calculation().rises().get(0)<low.calculation().rises().get(0));
    assertTrue(high.calculation().sets().get(0)>low.calculation().sets().get(0));
  }

  @Test public void groundIsReadOnceAndBoundToTheCalculation() throws IOException
  {
    AtomicInteger reads=new AtomicInteger();
    var s=new TerrainSurface()
    {
      public Info info() { return TerrainObserverToolsTest.info(EGM); }
      public Reading elevation(TerrainGeometry.Point p)
      { return h(p.equals(ORIGIN)?100+100*(reads.getAndIncrement()):100); }
    };
    var result=TerrainObserverTools.horizon(s,ORIGIN,actual(200),AREA,()->false);
    assertEquals(1,reads.get());
    assertEquals(100,result.ground().heightMeters(),0);
    assertEquals(100,result.calculation().observerGround().heightMeters(),0);
    assertEquals(100,result.calculation().observerOffsetMeters(),0);
  }

  @Test public void absentObserverGroundIsUnknownNotSeaLevel() throws IOException
  {
    for(var status:new TerrainSurface.Status[]{TerrainSurface.Status.NO_DATA,TerrainSurface.Status.NO_TILE})
    {
      AtomicInteger reads=new AtomicInteger();
      var s=new TerrainSurface()
      {
        public Info info() { return TerrainObserverToolsTest.info(EGM); }
        public Reading elevation(TerrainGeometry.Point p)
        { reads.incrementAndGet();return new Reading(status,Double.NaN); }
      };
      var sun=TerrainObserverTools.sun(s,ORIGIN,actual(200),AREA,START,END,()->false);
      assertEquals(1,reads.get());
      assertTrue(sun.observer().isEmpty());assertFalse(sun.calculation().complete());
      assertEquals(-1,sun.calculation().aboveMs());
      var views=TerrainObserverTools.viewshed(s,ORIGIN,null,2,AREA,()->false);
      assertEquals(360,views.calculation().count(TerrainVisibility.Status.UNKNOWN));
      assertTrue(views.observer().isEmpty());
      var line=TerrainObserverTools.visibility(s,ORIGIN,actual(200),TARGET,2,LINE,()->false);
      assertEquals(TerrainVisibility.Status.UNKNOWN,line.calculation().status());
    }
  }

  @Test public void datumMismatchAndCancellationRejectBeforeReading() throws IOException
  {
    var s=new TerrainSurface()
    {
      public Info info() { return TerrainObserverToolsTest.info(TerrainGrid.Datum.EGM96); }
      public Reading elevation(TerrainGeometry.Point p) { fail("Unexpected read");return h(0); }
    };
    assertThrows(IOException.class,()->TerrainObserverTools.horizon(s,ORIGIN,null,AREA,()->false));
    assertThrows(IOException.class,()->TerrainObserverTools.horizon(flat(EGM),ORIGIN,
        new HeightReference.Height(100,TerrainGrid.Datum.UNKNOWN),AREA,()->false));
    assertThrows(InterruptedIOException.class,()->TerrainObserverTools.horizon(s,ORIGIN,null,AREA,()->true));
  }
}
