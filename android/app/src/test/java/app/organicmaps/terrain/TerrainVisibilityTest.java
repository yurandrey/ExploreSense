package app.organicmaps.terrain;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class TerrainVisibilityTest
{
  private static final double R=TerrainGeometry.EARTH_RADIUS_METERS;
  private static final TerrainSurface.Info INFO=new TerrainSurface.Info("synthetic","1",
      TerrainGrid.Datum.EGM96,"fixture",1.0/3600,1.0/3600);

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

  private static TerrainGeometry.Point p(double lon) { return new TerrainGeometry.Point(0,lon); }
  private static TerrainGeometry.Point atDistance(double meters)
  { return p(Math.toDegrees(meters/R)); }
  private static TerrainSurface.Reading h(double height)
  { return new TerrainSurface.Reading(TerrainSurface.Status.AVAILABLE,height); }

  private static TerrainVisibility.Result calculate(TerrainSurface s,double distance,double h0,
      double h1,double step,double k) throws IOException
  {
    return TerrainVisibility.calculate(s,p(0),atDistance(distance),h0,h1,
        new TerrainVisibility.Settings(step,20000,k),()->false);
  }

  @Test public void shortFlatPathIsVisibleAndIncludesEndpoints() throws IOException
  {
    var r=calculate(surface(q->h(100)),1000,1.7,2,70,1);
    assertEquals(TerrainVisibility.Status.VISIBLE,r.status());
    assertEquals(INFO,r.source());
    assertEquals(1000,r.distanceMeters(),1e-8);
    assertEquals(16,r.samples().size());
    assertEquals(p(0),r.samples().get(0).point());
    assertEquals(atDistance(1000),r.samples().get(15).point());
    assertEquals(1.7,r.samples().get(0).clearanceMeters(),0);
    assertEquals(2,r.samples().get(15).clearanceMeters(),0);
    assertTrue(r.minimumInteriorClearanceMeters()>0);
    for(int i=1;i<r.samples().size();i++)
      assertTrue(r.samples().get(i).distanceMeters()-r.samples().get(i-1).distanceMeters()<=70);
    assertThrows(UnsupportedOperationException.class,()->r.samples().clear());
  }

  @Test public void sphericalCurvatureMatchesAnalyticEqualHeightChord() throws IOException
  {
    var r=calculate(surface(q->h(0)),100000,10,10,60000,1);
    double expected=(R+10)*Math.cos(100000/(2*R))-R;
    assertEquals(3,r.samples().size());
    assertEquals(expected,r.minimumInteriorClearanceMeters(),1e-8);
    assertEquals(TerrainVisibility.Status.BLOCKED,r.status());
    assertTrue(r.knownObstruction());
    assertEquals(1,r.lowestClearanceIndex());
  }

  @Test public void effectiveRadiusCanChangeMarginalResult() throws IOException
  {
    var flat=surface(q->h(0));
    var geometric=calculate(flat,10000,1.7,1.7,6000,1);
    var effective=calculate(flat,10000,1.7,1.7,6000,4.0/3);
    assertEquals(TerrainVisibility.Status.BLOCKED,geometric.status());
    assertEquals(TerrainVisibility.Status.VISIBLE,effective.status());
    assertTrue(effective.minimumInteriorClearanceMeters()>geometric.minimumInteriorClearanceMeters());
  }

  @Test public void ridgeBlocksAndEndpointHeightsAreNotObstacles() throws IOException
  {
    double end=atDistance(1000).longitude();
    var ridge=surface(q->h(q.longitude()>end*.4 && q.longitude()<end*.6?80:0));
    var r=calculate(ridge,1000,2,2,300,1);
    assertEquals(TerrainVisibility.Status.BLOCKED,r.status());
    assertTrue(r.minimumInteriorClearanceMeters()<-70);
    var valley=surface(q->h(q.longitude()>0 && q.longitude()<end?-100:0));
    var v=calculate(valley,1000,0,0,1000,1);
    assertEquals(TerrainVisibility.Status.VISIBLE,v.status());
    assertEquals(3,v.samples().size());
    assertEquals(0,v.samples().get(0).clearanceMeters(),0);
    assertTrue(v.minimumInteriorClearanceMeters()>99);
  }

  @Test public void missingInteriorIsUnknownButKnownObstructionIsRetained() throws IOException
  {
    double end=atDistance(1000).longitude();
    var r=calculate(surface(q->{
      double f=q.longitude()/end;
      if(f>.2 && f<.3) return new TerrainSurface.Reading(TerrainSurface.Status.NO_TILE,Double.NaN);
      if(f>.7 && f<.8) return new TerrainSurface.Reading(TerrainSurface.Status.NO_DATA,Double.NaN);
      return h(f>.4 && f<.6?100:0);
    }),1000,2,2,260,1);
    assertEquals(TerrainVisibility.Status.UNKNOWN,r.status());
    assertEquals(1,r.missingTileSamples());
    assertEquals(1,r.voidSamples());
    assertTrue(r.knownObstruction());
    assertTrue(Double.isNaN(r.samples().get(1).clearanceMeters()));
    assertFalse(Double.isNaN(r.samples().get(1).rayHeightMeters()));
  }

  @Test public void missingEndpointMakesEntireRayUndefined() throws IOException
  {
    var r=calculate(surface(q->q.longitude()==0?
        new TerrainSurface.Reading(TerrainSurface.Status.NO_DATA,Double.NaN):h(0)),
        1000,2,2,500,1);
    assertEquals(TerrainVisibility.Status.UNKNOWN,r.status());
    assertFalse(r.knownObstruction());
    assertEquals(-1,r.lowestClearanceIndex());
    for(var sample:r.samples())
    {
      assertTrue(Double.isNaN(sample.rayHeightMeters()));
      assertTrue(Double.isNaN(sample.clearanceMeters()));
    }
  }

  @Test public void asymmetricChordIsReversibleAndNumericallyStable()
  {
    double a=TerrainVisibility.rayHeight(200000,.2,-30,200,R);
    double b=TerrainVisibility.rayHeight(200000,.8,200,-30,R);
    assertEquals(a,b,1e-9);
    assertEquals(-30,TerrainVisibility.rayHeight(200000,0,-30,200,R),0);
    assertEquals(200,TerrainVisibility.rayHeight(200000,1,-30,200,R),0);
    assertTrue(TerrainVisibility.rayHeight(.001,.5,0,0,R)<0);
    assertEquals(2,TerrainVisibility.rayHeight(.001,.5,2,2,R),1e-10);
  }

  @Test public void shortArcAcrossDateLine() throws IOException
  {
    var r=TerrainVisibility.calculate(surface(q->h(-10)),p(179.99),p(-179.99),10,10,
        new TerrainVisibility.Settings(1200,10,1),()->false);
    assertEquals(TerrainVisibility.Status.VISIBLE,r.status());
    assertEquals(3,r.samples().size());
    assertEquals(180,Math.abs(r.samples().get(1).point().longitude()),1e-10);
    assertEquals(2223.9,r.distanceMeters(),.1);
  }

  @Test public void preflightRejectsInvalidOrExcessiveRequestsWithoutReads()
  {
    AtomicInteger reads=new AtomicInteger();
    var s=surface(q->{reads.incrementAndGet();return h(0);});
    assertThrows(IllegalArgumentException.class,()->calculate(s,1000,-1,2,50,1));
    assertThrows(IllegalArgumentException.class,()->calculate(s,0,2,2,50,1));
    assertThrows(IllegalArgumentException.class,()->calculate(s,501000,2,2,50,1));
    assertThrows(IllegalArgumentException.class,()->calculate(s,1000,2,2,.001,1));
    assertThrows(IllegalArgumentException.class,()->calculate(s,1000,2,2,50,Double.NaN));
    assertEquals(0,reads.get());
  }

  @Test public void cancellationIoFailureAndChangedSourceDoNotReturnResult()
  {
    AtomicInteger reads=new AtomicInteger();
    var s=surface(q->{reads.incrementAndGet();return h(0);});
    assertThrows(InterruptedIOException.class,()->TerrainVisibility.calculate(s,p(0),atDistance(1000),
        2,2,new TerrainVisibility.Settings(100,20,1),()->reads.get()>=3));
    assertEquals(3,reads.get());
    assertThrows(IOException.class,()->calculate(surface(q->{throw new IOException("damaged");}),
        1000,2,2,100,1));
    var changed=new TerrainSurface()
    {
      int n;
      public Info info() { return n==0?INFO:new Info("synthetic","2",INFO.datum(),
          INFO.attribution(),INFO.latitudeSpacingDegrees(),INFO.longitudeSpacingDegrees()); }
      public Reading elevation(TerrainGeometry.Point q) { n++;return h(0); }
    };
    assertThrows(IOException.class,()->calculate(changed,1000,2,2,100,1));
  }
}
