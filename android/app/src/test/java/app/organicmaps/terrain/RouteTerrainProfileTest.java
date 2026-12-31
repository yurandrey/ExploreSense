// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class RouteTerrainProfileTest
{
  private static final List<TerrainGeometry.Point> POINTS=RouteTerrainProfile.geometry(
      new double[]{0,0,0,.001,0,.002});
  private static TerrainSurface surface(TerrainGrid.Datum datum,double spacing,
      java.util.function.Function<TerrainGeometry.Point,TerrainSurface.Reading> reader)
  {
    return new TerrainSurface()
    {
      public Info info() { return new Info("fixture","1",datum,"fixture",spacing,spacing); }
      public Reading elevation(TerrainGeometry.Point p) { return reader.apply(p); }
    };
  }
  private static TerrainSurface.Reading reading(TerrainSurface.Status status)
  { return new TerrainSurface.Reading(status,status==TerrainSurface.Status.AVAILABLE?0:Double.NaN); }

  @Test public void completeProfilePreservesEndpointsAndRealZero() throws IOException
  {
    var r=RouteTerrainProfile.calculate(surface(TerrainGrid.Datum.EGM2008,1.0/3600,
        p->new TerrainSurface.Reading(TerrainSurface.Status.AVAILABLE,p.longitude()*10000)),POINTS,()->false);
    assertEquals(RouteTerrainProfile.State.COMPLETE,r.state());
    assertFalse(r.permitsMwmFallback());
    assertEquals(30,r.profile().requestedMaxStepMeters(),0);
    assertEquals(POINTS.get(0),r.profile().samples().get(0).point());
    assertEquals(POINTS.get(2),r.profile().samples().get(r.chart().size()-1).point());
    assertEquals(0,r.chart().minM,0);assertEquals(20,r.chart().maxM,1e-8);
    assertEquals(20,r.chart().ascentM,1e-8);assertEquals(0,r.chart().descentM,1e-8);
    assertEquals(r.profile().statistics().distanceMeters(),r.chart().distanceM,0);
  }

  @Test public void missingSamplesDoNotAloneProveDatasetAbsence() throws IOException
  {
    assertTrue(RouteTerrainProfile.noSelection().permitsMwmFallback());
    var absent=RouteTerrainProfile.calculate(surface(TerrainGrid.Datum.EGM2008,1.0/1200,
        p->reading(TerrainSurface.Status.NO_TILE)),POINTS,()->false);
    assertEquals(RouteTerrainProfile.State.ALL_MISSING,absent.state());
    assertFalse(absent.permitsMwmFallback());assertNull(absent.chart());
    assertEquals(90,absent.profile().requestedMaxStepMeters(),0);
    var confirmed=RouteTerrainProfile.confirmAbsence(absent,java.util.Set.of(new TerrainTileKey(20,20)),()->false);
    assertEquals(RouteTerrainProfile.State.ABSENT,confirmed.state());
    assertTrue(confirmed.permitsMwmFallback());
    var adjacent=RouteTerrainProfile.confirmAbsence(absent,java.util.Set.of(new TerrainTileKey(-1,1)),()->false);
    assertEquals(RouteTerrainProfile.State.INCOMPLETE,adjacent.state());
    assertFalse(adjacent.permitsMwmFallback());
    assertThrows(InterruptedIOException.class,()->RouteTerrainProfile.confirmAbsence(absent,java.util.Set.of(),()->true));
    var voids=RouteTerrainProfile.calculate(surface(TerrainGrid.Datum.EGM2008,1.0/1200,
        p->reading(TerrainSurface.Status.NO_DATA)),POINTS,()->false);
    assertEquals(RouteTerrainProfile.State.INCOMPLETE,voids.state());
    assertFalse(voids.permitsMwmFallback());assertNull(voids.chart());
    var partial=RouteTerrainProfile.calculate(surface(TerrainGrid.Datum.EGM2008,1.0/1200,
        p->reading(p.longitude()==0?TerrainSurface.Status.AVAILABLE:TerrainSurface.Status.NO_TILE)),POINTS,()->false);
    assertEquals(RouteTerrainProfile.State.INCOMPLETE,partial.state());
    assertFalse(partial.permitsMwmFallback());assertNull(partial.chart());
  }

  @Test public void absenceProofWrapsDateLineAndConservativelyHandlesPolarBands() throws IOException
  {
    var source=surface(TerrainGrid.Datum.EGM2008,1.0/1200,p->reading(TerrainSurface.Status.NO_TILE));
    var dateline=RouteTerrainProfile.calculate(source,
        RouteTerrainProfile.geometry(new double[]{0,179.999,0,180}),()->false);
    assertFalse(RouteTerrainProfile.confirmAbsence(dateline,java.util.Set.of(new TerrainTileKey(0,-180)),()->false)
        .permitsMwmFallback());
    var polar=RouteTerrainProfile.calculate(source,
        RouteTerrainProfile.geometry(new double[]{89.9,0,89.9001,0}),()->false);
    assertFalse(RouteTerrainProfile.confirmAbsence(polar,java.util.Set.of(new TerrainTileKey(89,90)),()->false)
        .permitsMwmFallback());
  }

  @Test public void knownRunsRetainSingletonsAndDoNotBridgeMissingValues() throws IOException
  {
    var points=RouteTerrainProfile.geometry(new double[]{0,0,0,.001,0,.002,0,.003,0,.004});
    var r=TerrainProfile.calculate(surface(TerrainGrid.Datum.EGM2008,1.0/1200,p->{
      if(p.longitude()==.002 || p.longitude()==.004) return reading(TerrainSurface.Status.NO_TILE);
      return new TerrainSurface.Reading(TerrainSurface.Status.AVAILABLE,10+p.longitude()*1000);
    }),points,200,20,()->false);
    var runs=RouteTerrainProfile.knownRuns(r);
    assertEquals(2,runs.size());
    assertEquals(2,runs.get(0).size());assertEquals(1,runs.get(1).size());
    assertEquals(points.get(3),runs.get(1).get(0).point());
    assertEquals(1,r.statistics().knownAscentMeters(),1e-8);
    assertEquals(0,r.statistics().knownDescentMeters(),0);
    assertThrows(UnsupportedOperationException.class,()->runs.get(0).clear());
    assertThrows(UnsupportedOperationException.class,()->runs.clear());
  }

  @Test public void nativeMixedPacketSplitsRunsAndKeepsPartialStatistics() throws IOException
  {
    var fine=surface(TerrainGrid.Datum.EGM2008,1.0/3600,p->reading(TerrainSurface.Status.AVAILABLE)).info();
    var coarse=surface(TerrainGrid.Datum.EGM2008,1.0/1200,p->reading(TerrainSurface.Status.AVAILABLE)).info();
    double[] packet={1,4,90,60,4,100,500,10,5,2,1,30,0,
        0,0,0,0,100,1, 0,.0001,30,0,110,1,
        0,.0002,60,0,500,2, 0,.0003,90,0,495,2};
    var result=RouteTerrainProfile.preferredPacket(fine,coarse,30,packet);
    assertEquals(RouteTerrainProfile.State.INCOMPLETE,result.state());
    assertNull(result.chart());
    assertTrue(result.profile().statistics().complete());
    assertFalse(result.profile().statistics().continuous());
    assertEquals(10,result.profile().statistics().knownAscentMeters(),0);
    assertEquals(5,result.profile().statistics().knownDescentMeters(),0);
    var runs=RouteTerrainProfile.knownRuns(result.profile());
    assertEquals(2,runs.size());
    assertEquals(TerrainProfile.Source.PRIMARY,runs.get(0).get(0).source());
    assertEquals(TerrainProfile.Source.FALLBACK,runs.get(1).get(0).source());
    assertFalse(result.permitsMwmFallback());
    assertThrows(IOException.class,()->RouteTerrainProfile.preferredPacket(fine,coarse,30,new double[]{1}));
  }

  @Test public void wrongDatumCancellationAndLimitsAreErrors()
  {
    AtomicInteger reads=new AtomicInteger();
    var valid=surface(TerrainGrid.Datum.EGM2008,1.0/3600,p->{
      reads.incrementAndGet();return reading(TerrainSurface.Status.AVAILABLE);
    });
    assertThrows(IOException.class,()->RouteTerrainProfile.calculate(surface(TerrainGrid.Datum.EGM96,
        1.0/3600,p->reading(TerrainSurface.Status.AVAILABLE)),POINTS,()->false));
    assertThrows(InterruptedIOException.class,()->RouteTerrainProfile.calculate(valid,POINTS,()->true));
    assertThrows(IllegalArgumentException.class,()->RouteTerrainProfile.calculate(valid,
        RouteTerrainProfile.geometry(new double[]{0,0,0,100}),()->false));
    assertEquals(0,reads.get());
  }

  @Test public void geometryIsBoundedImmutableAndValidated()
  {
    assertThrows(IllegalArgumentException.class,()->RouteTerrainProfile.geometry(null));
    assertThrows(IllegalArgumentException.class,()->RouteTerrainProfile.geometry(new double[]{0,0,91,0}));
    assertThrows(IllegalArgumentException.class,()->RouteTerrainProfile.geometry(new double[40002]));
    assertThrows(UnsupportedOperationException.class,()->POINTS.clear());
  }
}
