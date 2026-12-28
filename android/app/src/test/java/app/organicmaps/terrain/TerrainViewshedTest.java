package app.organicmaps.terrain;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class TerrainViewshedTest
{
  private static final TerrainSurface.Info INFO=new TerrainSurface.Info("synthetic","1",
      TerrainGrid.Datum.EGM96,"fixture",1.0/3600,1.0/3600);
  private static final TerrainGeometry.Point ORIGIN=new TerrainGeometry.Point(0,0);
  private static final double R=TerrainGeometry.EARTH_RADIUS_METERS;

  @FunctionalInterface private interface Lookup
  { TerrainSurface.Reading read(TerrainGeometry.Point point) throws IOException; }

  private static TerrainSurface surface(Lookup lookup)
  {
    return new TerrainSurface()
    {
      public Info info() { return INFO; }
      public Reading elevation(TerrainGeometry.Point point) throws IOException { return lookup.read(point); }
    };
  }
  private static TerrainSurface.Reading h(double height)
  { return new TerrainSurface.Reading(TerrainSurface.Status.AVAILABLE,height); }
  private static TerrainSurface.Reading missing()
  { return new TerrainSurface.Reading(TerrainSurface.Status.NO_TILE,Double.NaN); }

  private static TerrainViewshed.Result calculate(TerrainSurface surface,double h0,double h1,
      double radius,int bearings,int rings,double k) throws IOException
  {
    return TerrainViewshed.calculate(surface,ORIGIN,h0,h1,
        new TerrainViewshed.Settings(radius,bearings,rings,k),()->false);
  }

  @Test public void flatTerrainIsVisibleAndReadCountIsLinear() throws IOException
  {
    AtomicInteger reads=new AtomicInteger();
    var r=calculate(surface(q->{ reads.incrementAndGet();return h(100); }),2,2,1000,36,20,1);
    assertEquals(720,r.count(TerrainVisibility.Status.VISIBLE));
    assertEquals(0,r.count(TerrainVisibility.Status.UNKNOWN));
    assertEquals(0,r.count(TerrainVisibility.Status.BLOCKED));
    assertEquals(1441,reads.get());
    assertEquals(reads.get(),r.elevationReads());
    assertEquals(r.settings().maximumReads(),r.elevationReads());
    assertEquals(INFO,r.source());
    assertEquals(10,r.settings().angularSpacingDegrees(),0);
    assertEquals(50,r.settings().radialSpacingMeters(),0);
    assertEquals(1000,TerrainGeometry.distance(ORIGIN,r.pointAt(9,19)),1e-8);
  }

  @Test public void eastRidgeBlocksOnlyItsOwnBearing() throws IOException
  {
    var r=calculate(surface(q->{
      double x=Math.toRadians(q.longitude())*R;
      return h(x>100 && x<200 && Math.abs(q.latitude())<1e-6?100:0);
    }),2,2,1000,4,4,1);
    assertEquals(TerrainVisibility.Status.BLOCKED,r.statusAt(1,0));
    assertTrue(r.knownObstructionAt(1,3));
    for(int bearing:new int[]{0,2,3})
      for(int ring=0;ring<4;ring++)
        assertEquals(TerrainVisibility.Status.VISIBLE,r.statusAt(bearing,ring));
  }

  @Test public void targetOffsetDoesNotBecomeAnImaginaryObstruction() throws IOException
  {
    var r=calculate(surface(q->h(0)),1,100,1000,8,10,1);
    assertEquals(80,r.count(TerrainVisibility.Status.VISIBLE));
  }

  @Test public void gapPropagatesOnlyOutwardAndKnownObstacleIsRetained() throws IOException
  {
    var r=calculate(surface(q->{
      double x=Math.toRadians(q.longitude())*R;
      if(Math.abs(q.latitude())<1e-6)
      {
        if(x>350 && x<400) return missing();
        if(x>600 && x<650) return h(100);
      }
      return h(0);
    }),2,2,1000,4,4,1);
    assertEquals(TerrainVisibility.Status.VISIBLE,r.statusAt(1,0));
    for(int ring=1;ring<4;ring++)
      assertEquals(TerrainVisibility.Status.UNKNOWN,r.statusAt(1,ring));
    assertFalse(r.knownObstructionAt(1,1));
    assertTrue(r.knownObstructionAt(1,3));
    assertEquals(13,r.count(TerrainVisibility.Status.VISIBLE));
    assertEquals(3,r.count(TerrainVisibility.Status.UNKNOWN));
  }

  @Test public void unknownObserverRequiresOnlyOneRead() throws IOException
  {
    AtomicInteger reads=new AtomicInteger();
    var r=calculate(surface(q->{ reads.incrementAndGet();return missing(); }),2,2,1000,8,10,1);
    assertEquals(80,r.count(TerrainVisibility.Status.UNKNOWN));
    assertEquals(1,reads.get());
    assertEquals(1,r.elevationReads());
    assertEquals(TerrainSurface.Status.NO_TILE,r.observerGround().status());
    assertFalse(r.knownObstructionAt(0,0));
  }

  @Test public void curvatureAndEffectiveRadiusAffectDistantCells() throws IOException
  {
    var flat=surface(q->h(0));
    var geometric=calculate(flat,1.7,1.7,10000,4,1,1);
    var effective=calculate(flat,1.7,1.7,10000,4,1,4.0/3);
    assertEquals(4,geometric.count(TerrainVisibility.Status.BLOCKED));
    assertEquals(4,effective.count(TerrainVisibility.Status.VISIBLE));
  }

  @Test public void sameSamplesAgreeWithIndependentLineOfSight() throws IOException
  {
    var s=surface(q->{
      double d=TerrainGeometry.distance(ORIGIN,q);
      return h(30*Math.sin(d/170)+200*q.longitude());
    });
    var r=calculate(s,4,12,1200,12,6,1.2);
    for(int bearing=0;bearing<12;bearing++)
      for(int ring=0;ring<6;ring++)
      {
        var line=TerrainVisibility.calculate(s,ORIGIN,r.pointAt(bearing,ring),4,12,
            new TerrainVisibility.Settings(100.000001,100,1.2),()->false);
        assertEquals(line.status(),r.statusAt(bearing,ring));
      }
  }

  @Test public void destinationWrapsDateLineAndUsesTrueNorth() 
  {
    var east=TerrainGeometry.destination(new TerrainGeometry.Point(0,179.99),90,3000);
    assertTrue(east.longitude()<-179.98);
    assertEquals(0,east.latitude(),1e-10);
    var a=new TerrainGeometry.Point(60,30);
    var north=TerrainGeometry.destination(a,0,10000);
    assertEquals(30,north.longitude(),1e-10);
    assertTrue(north.latitude()>60);
    assertEquals(10000,TerrainGeometry.distance(a,north),1e-7);
    assertEquals(north,TerrainGeometry.destination(a,360,10000));
    assertEquals(a,TerrainGeometry.destination(a,90,0));
    assertThrows(IllegalArgumentException.class,()->TerrainGeometry.destination(
        new TerrainGeometry.Point(90,0),0,100));
  }

  @Test public void invalidRequestsAndCancellationDoNotPublish() throws IOException
  {
    AtomicInteger reads=new AtomicInteger();
    var s=surface(q->{reads.incrementAndGet();return h(0);});
    assertThrows(IllegalArgumentException.class,()->calculate(s,2,2,1000,721,1,1));
    assertThrows(IllegalArgumentException.class,()->calculate(s,2,2,1000,4,513,1));
    assertThrows(IllegalArgumentException.class,()->calculate(s,2,2,500001,4,1,1));
    assertThrows(IllegalArgumentException.class,()->calculate(s,2,2,1000,4,1,Double.NaN));
    assertThrows(IllegalArgumentException.class,()->calculate(s,-1,2,1000,4,1,1));
    assertEquals(0,reads.get());
    assertThrows(InterruptedIOException.class,()->TerrainViewshed.calculate(s,ORIGIN,2,2,
        new TerrainViewshed.Settings(1000,4,4,1),()->reads.get()>=5));
    assertEquals(5,reads.get());
    assertThrows(IOException.class,()->calculate(surface(q->{throw new IOException("damaged");}),
        2,2,1000,4,1,1));
    var result=calculate(surface(q->h(0)),2,2,1000,4,1,1);
    assertThrows(IndexOutOfBoundsException.class,()->result.statusAt(4,0));
  }

  @Test public void changingMetadataRejectsResult()
  {
    var s=new TerrainSurface()
    {
      int n;
      public Info info()
      {
        return n==0?INFO:new Info("synthetic","2",INFO.datum(),INFO.attribution(),
            INFO.latitudeSpacingDegrees(),INFO.longitudeSpacingDegrees());
      }
      public Reading elevation(TerrainGeometry.Point q) { n++;return h(0); }
    };
    assertThrows(IOException.class,()->calculate(s,2,2,1000,4,4,1));
  }
}
