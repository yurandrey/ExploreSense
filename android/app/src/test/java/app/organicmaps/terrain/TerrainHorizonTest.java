package app.organicmaps.terrain;

import app.organicmaps.sdk.measurements.Astronomy;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class TerrainHorizonTest
{
  private static final double R=TerrainGeometry.EARTH_RADIUS_METERS;
  private static final TerrainGeometry.Point ORIGIN=new TerrainGeometry.Point(45,0);
  private static final TerrainSurface.Info INFO=new TerrainSurface.Info("synthetic","1",
      TerrainGrid.Datum.EGM96,"fixture",1.0/3600,1.0/3600);
  private static final long START=1718928000000L,END=START+86400000L;

  @FunctionalInterface private interface Lookup
  { TerrainSurface.Reading read(TerrainGeometry.Point p) throws IOException; }

  private static TerrainSurface surface(Lookup lookup)
  {
    return new TerrainSurface()
    {
      public Info info() { return INFO; }
      public Reading elevation(TerrainGeometry.Point p) throws IOException { return lookup.read(p); }
    };
  }
  private static TerrainSurface.Reading h(double z)
  { return new TerrainSurface.Reading(TerrainSurface.Status.AVAILABLE,z); }
  private static TerrainSurface.Reading missing()
  { return new TerrainSurface.Reading(TerrainSurface.Status.NO_DATA,Double.NaN); }

  private static TerrainHorizon.Result horizon(TerrainSurface s,double height) throws IOException
  {
    return TerrainHorizon.calculate(s,ORIGIN,height,
        new TerrainViewshed.Settings(1000,36,10,1),()->false);
  }

  private static TerrainHorizon.Result constantAngle(double angle) throws IOException
  {
    return horizon(surface(q->{
      double d=TerrainGeometry.distance(ORIGIN,q);
      if(d==0) return h(0);
      double t=d/R;
      return h(R/(Math.cos(t)-Math.tan(Math.toRadians(angle))*Math.sin(t))-R);
    }),0);
  }

  @Test public void flatEarthSurfaceDepressesHorizonWithObserverHeight() throws IOException
  {
    AtomicInteger reads=new AtomicInteger();
    var r=horizon(surface(q->{ reads.incrementAndGet();return h(0); }),2);
    assertEquals(721,reads.get());
    assertEquals(reads.get(),r.elevationReads());
    assertEquals(INFO,r.source());
    double expected=Math.toDegrees(Math.atan(TerrainVisibility.apparentSlope(1000,2,0,R)));
    for(var d:r.directions())
    {
      assertEquals(TerrainHorizon.Coverage.COMPLETE,d.coverage());
      assertEquals(20,d.availableSamples());
      assertEquals(1000,d.obstructionDistanceMeters(),0);
      assertEquals(expected,d.highestKnownDegrees(),1e-10);
    }
    assertTrue(r.angleAt(0)<0);
    assertEquals(r.angleAt(0),r.angleAt(360),0);
    assertThrows(UnsupportedOperationException.class,()->r.directions().clear());
  }

  @Test public void eastHillIsRetainedAndNorthSeamInterpolates() throws IOException
  {
    var r=horizon(surface(q->{
      double d=TerrainGeometry.distance(ORIGIN,q);
      return h(q.longitude()>0.001 && Math.abs(q.latitude()-45)<.00001 && d<600?100:0);
    }),2);
    assertTrue(r.angleAt(90)>5);
    assertTrue(r.angleAt(270)<0);
    assertEquals((r.angleAt(350)+r.angleAt(0))/2,r.angleAt(355),1e-12);
    assertEquals((r.angleAt(90)+r.angleAt(100))/2,r.angleAt(95),1e-12);
  }

  @Test public void partialBearingDoesNotBecomeACompleteSkyline() throws IOException
  {
    var r=horizon(surface(q->q.longitude()>0.001 && Math.abs(q.latitude()-45)<.00001?
        missing():h(0)),2);
    var east=r.directions().get(9);
    assertEquals(TerrainHorizon.Coverage.PARTIAL,east.coverage());
    assertTrue(east.voidSamples()>0);
    assertFalse(Double.isNaN(east.highestKnownDegrees()));
    assertTrue(Double.isNaN(r.angleAt(90)));
    assertTrue(Double.isNaN(r.angleAt(95)));
    assertFalse(Double.isNaN(r.angleAt(100)));
  }

  @Test public void missingObserverDoesNotReadOtherTerrain() throws IOException
  {
    AtomicInteger reads=new AtomicInteger();
    var r=horizon(surface(q->{ reads.incrementAndGet();return missing(); }),2);
    assertEquals(1,reads.get());
    assertTrue(r.directions().stream().allMatch(d->d.coverage()==TerrainHorizon.Coverage.UNKNOWN));
    assertTrue(Double.isNaN(r.angleAt(0)));
    var solar=TerrainSunEvents.calculate(r,START,END,()->false);
    assertFalse(solar.complete());
    assertEquals(-1,solar.aboveMs());
    assertTrue(solar.rises().isEmpty());
    assertTrue(solar.sets().isEmpty());
  }

  @Test public void zeroHorizonMatchesOrdinarySolarEvents() throws IOException
  {
    var r=constantAngle(0);
    assertEquals(0,r.angleAt(37),1e-8);
    var actual=TerrainSunEvents.calculate(r,START,END,()->false);
    var ordinary=Astronomy.events(Astronomy.Body.SUN,45,0,START,END,Astronomy.SUN_HORIZON);
    assertTrue(actual.complete());
    assertEquals(1,actual.rises().size());
    assertEquals(1,actual.sets().size());
    assertEquals(ordinary.rises.get(0).doubleValue(),actual.rises().get(0).doubleValue(),2000);
    assertEquals(ordinary.sets.get(0).doubleValue(),actual.sets().get(0).doubleValue(),2000);
    assertEquals(ordinary.aboveMs,actual.aboveMs(),2000);
  }

  @Test public void raisedSkylineDelaysRiseAndAdvancesSet() throws IOException
  {
    var r=constantAngle(10);
    assertEquals(10,r.angleAt(123),1e-8);
    var high=TerrainSunEvents.calculate(r,START,END,()->false);
    var normal=TerrainSunEvents.calculate(constantAngle(0),START,END,()->false);
    assertTrue(high.complete());
    assertTrue(high.rises().get(0)>normal.rises().get(0));
    assertTrue(high.sets().get(0)<normal.sets().get(0));
    assertTrue(high.aboveMs()<normal.aboveMs());
  }

  @Test public void unknownSkylineAlongSolarPathMakesDailyTotalUndefined() throws IOException
  {
    var r=horizon(surface(q->q.longitude()>.001?missing():h(0)),2);
    var solar=TerrainSunEvents.calculate(r,START,END,()->false);
    assertFalse(solar.complete());
    assertTrue(solar.unknownEvaluations()>0);
    assertEquals(-1,solar.aboveMs());
    assertTrue(solar.rises().isEmpty());
    assertEquals(1,solar.sets().size());
  }

  @Test public void noCrossingDaysAndInvalidTimeBounds() throws IOException
  {
    var r=constantAngle(85);
    var dark=TerrainSunEvents.calculate(r,START,END,()->false);
    assertTrue(dark.complete());
    assertEquals(0,dark.aboveMs());
    assertTrue(dark.rises().isEmpty());
    assertTrue(dark.sets().isEmpty());
    assertThrows(IllegalArgumentException.class,()->TerrainSunEvents.calculate(r,END,START,()->false));
    assertThrows(IllegalArgumentException.class,()->TerrainSunEvents.calculate(r,START,END+86400000L,()->false));
    assertThrows(IllegalArgumentException.class,()->r.angleAt(Double.NaN));
  }

  @Test public void cancellationAndSourceErrorsAbortCalculation() throws IOException
  {
    AtomicInteger reads=new AtomicInteger();
    var s=surface(q->{reads.incrementAndGet();return h(0);});
    assertThrows(InterruptedIOException.class,()->TerrainHorizon.calculate(s,ORIGIN,2,
        new TerrainViewshed.Settings(1000,4,4,1),()->reads.get()>=4));
    assertEquals(4,reads.get());
    assertThrows(IOException.class,()->horizon(surface(q->{throw new IOException("damaged");}),2));
    var r=constantAngle(0);
    assertThrows(InterruptedIOException.class,()->TerrainSunEvents.calculate(r,START,END,()->true));
  }
}
