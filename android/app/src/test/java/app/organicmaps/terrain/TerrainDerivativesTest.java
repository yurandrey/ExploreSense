package app.organicmaps.terrain;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class TerrainDerivativesTest
{
  private static final double STEP=1.0/3600;
  private static final TerrainSurface.Info INFO=new TerrainSurface.Info("synthetic","1",
      TerrainGrid.Datum.EGM2008,"fixture",STEP,STEP);

  @FunctionalInterface private interface Lookup
  { TerrainSurface.Reading read(TerrainGeometry.Point p) throws IOException; }

  private static TerrainSurface surface(TerrainSurface.Info info,Lookup lookup)
  {
    return new TerrainSurface()
    {
      public Info info() { return info; }
      public Reading elevation(TerrainGeometry.Point point) throws IOException { return lookup.read(point); }
    };
  }
  private static TerrainGeometry.Point p(double lat,double lon)
  { return new TerrainGeometry.Point(lat,lon); }
  private static TerrainSurface.Reading h(double z)
  { return new TerrainSurface.Reading(TerrainSurface.Status.AVAILABLE,z); }

  @Test public void flatTerrainHasNoDownhillDirection() throws IOException
  {
    var r=TerrainDerivatives.calculate(surface(INFO,q->h(-80)),p(0,0));
    assertTrue(r.available());
    assertEquals(INFO,r.source());
    assertEquals(0,r.slopeDegrees(),0);
    assertEquals(0,r.slopePercent(),0);
    assertTrue(Double.isNaN(r.aspectDegrees()));
    assertEquals(.5,r.hillshade(315,30),1e-12);
    assertEquals(1,r.hillshade(0,90),1e-12);
    assertEquals(0,r.hillshade(90,0),1e-12);
  }

  @Test public void risingEastIsWestFacingFortyFiveDegreeSlope() throws IOException
  {
    // At equator WGS84 parallel circumference / 360 = 111319.490793 m/deg.
    var r=TerrainDerivatives.calculate(surface(INFO,q->h(q.longitude()*111319.490793)),p(0,0));
    assertEquals(1,r.eastGradient(),1e-9);
    assertEquals(0,r.northGradient(),1e-12);
    assertEquals(45,r.slopeDegrees(),1e-8);
    assertEquals(100,r.slopePercent(),1e-7);
    assertEquals(270,r.aspectDegrees(),1e-8);
    assertEquals(1,r.hillshade(270,45),1e-10);
    assertEquals(0,r.hillshade(90,0),1e-12);
  }

  @Test public void risingNorthIsSouthFacingSlope() throws IOException
  {
    // Meridian distance per degree at equator is 110574.275822 m.
    var r=TerrainDerivatives.calculate(surface(INFO,q->h(q.latitude()*110574.275822*.5)),p(0,0));
    assertEquals(.5,r.northGradient(),1e-9);
    assertEquals(0,r.eastGradient(),1e-12);
    assertEquals(Math.toDegrees(Math.atan(.5)),r.slopeDegrees(),1e-8);
    assertEquals(180,r.aspectDegrees(),1e-8);
  }

  @Test public void diagonalAndOppositeAspects() throws IOException
  {
    var r=TerrainDerivatives.calculate(surface(INFO,q->h(-q.longitude()*111319.490793-
        q.latitude()*110574.275822)),p(0,0));
    assertEquals(45,r.aspectDegrees(),1e-8);
    assertEquals(Math.toDegrees(Math.atan(Math.sqrt(2))),r.slopeDegrees(),1e-8);
    assertEquals(100*Math.sqrt(2),r.slopePercent(),1e-7);
  }

  @Test public void longitudeDegreesArePhysicallyShorterAtHighLatitude() throws IOException
  {
    var s=surface(INFO,q->h(q.longitude()*10000));
    var eq=TerrainDerivatives.calculate(s,p(0,0));
    var high=TerrainDerivatives.calculate(s,p(60,0));
    // WGS84 parallel distance at 60 degrees = 55800.001572 m/deg.
    assertEquals(10000/55800.001572,high.eastGradient(),1e-9);
    assertTrue(high.eastGradient()>1.99*eq.eastGradient());
    assertEquals(270,high.aspectDegrees(),1e-8);
  }

  @Test public void stencilCrossesDateLineWithoutArtificialJump() throws IOException
  {
    List<TerrainGeometry.Point> points=new ArrayList<>();
    var r=TerrainDerivatives.calculate(surface(INFO,q->{
      points.add(q);
      double delta=q.longitude()+180;
      if(delta>180) delta-=360;
      return h(delta*111319.490793);
    }),p(0,180));
    assertEquals(9,points.size());
    assertTrue(points.stream().anyMatch(q->q.longitude()>179));
    assertTrue(points.stream().anyMatch(q->q.longitude()<-179));
    assertEquals(1,r.eastGradient(),1e-8);
  }

  @Test public void missingStencilNeverBecomesFlatOrDark() throws IOException
  {
    var r=TerrainDerivatives.calculate(surface(INFO,q->q.longitude()>0?
        new TerrainSurface.Reading(TerrainSurface.Status.NO_DATA,Double.NaN):h(0)),p(0,0));
    assertEquals(TerrainDerivatives.Status.NO_DATA,r.status());
    assertTrue(Double.isNaN(r.slopeDegrees()));
    assertTrue(Double.isNaN(r.hillshade(315,45)));
    var absent=TerrainDerivatives.calculate(surface(INFO,q->q.longitude()<0?
        new TerrainSurface.Reading(TerrainSurface.Status.NO_TILE,Double.NaN):
        new TerrainSurface.Reading(TerrainSurface.Status.NO_DATA,Double.NaN)),p(0,0));
    assertEquals(TerrainDerivatives.Status.NO_TILE,absent.status());
  }

  @Test public void unsupportedPoleAndSpacingDoNotRead() throws IOException
  {
    AtomicInteger reads=new AtomicInteger();
    Lookup lookup=q->{ reads.incrementAndGet(); return h(0); };
    assertEquals(TerrainDerivatives.Status.UNSUPPORTED_GEOMETRY,
        TerrainDerivatives.calculate(surface(INFO,lookup),p(90,0)).status());
    var coarse=new TerrainSurface.Info("fixture","1",TerrainGrid.Datum.EGM96,"",2,2);
    assertEquals(TerrainDerivatives.Status.UNSUPPORTED_GEOMETRY,
        TerrainDerivatives.calculate(surface(coarse,lookup),p(0,0)).status());
    assertEquals(0,reads.get());
  }

  @Test public void errorsAndInvalidIlluminationAreNotHidden() throws IOException
  {
    assertThrows(IOException.class,()->TerrainDerivatives.calculate(surface(INFO,q->{
      throw new IOException("damaged record");
    }),p(0,0)));
    var r=TerrainDerivatives.calculate(surface(INFO,q->h(0)),p(0,0));
    assertThrows(IllegalArgumentException.class,()->r.hillshade(0,-1));
    assertThrows(IllegalArgumentException.class,()->r.hillshade(Double.NaN,45));
    assertThrows(IllegalArgumentException.class,()->r.hillshade(361,45));
  }

  @Test public void changedMetadataIsRejected() 
  {
    AtomicInteger calls=new AtomicInteger();
    var changed=new TerrainSurface.Info("synthetic","2",TerrainGrid.Datum.EGM2008,"fixture",STEP,STEP);
    TerrainSurface s=new TerrainSurface()
    {
      public Info info() { return calls.get()==0?INFO:changed; }
      public Reading elevation(TerrainGeometry.Point q) { calls.incrementAndGet(); return h(0); }
    };
    assertThrows(IOException.class,()->TerrainDerivatives.calculate(s,p(0,0)));
  }
}
