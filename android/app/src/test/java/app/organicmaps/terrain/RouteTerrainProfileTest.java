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
    assertEquals(RouteTerrainProfile.State.ABSENT,absent.state());
    assertFalse(absent.permitsMwmFallback());assertNull(absent.chart());
    assertEquals(90,absent.profile().requestedMaxStepMeters(),0);
    var voids=RouteTerrainProfile.calculate(surface(TerrainGrid.Datum.EGM2008,1.0/1200,
        p->reading(TerrainSurface.Status.NO_DATA)),POINTS,()->false);
    assertEquals(RouteTerrainProfile.State.INCOMPLETE,voids.state());
    assertFalse(voids.permitsMwmFallback());assertNull(voids.chart());
    var partial=RouteTerrainProfile.calculate(surface(TerrainGrid.Datum.EGM2008,1.0/1200,
        p->reading(p.longitude()==0?TerrainSurface.Status.AVAILABLE:TerrainSurface.Status.NO_TILE)),POINTS,()->false);
    assertEquals(RouteTerrainProfile.State.INCOMPLETE,partial.state());
    assertFalse(partial.permitsMwmFallback());assertNull(partial.chart());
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
