package app.organicmaps.terrain;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class TerrainProfileTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static final TerrainSurface.Info INFO=new TerrainSurface.Info("synthetic","1",
      TerrainGrid.Datum.EGM96,"test fixture",1.0/1200,1.0/1200);

  private static TerrainGeometry.Point p(double lat,double lon)
  { return new TerrainGeometry.Point(lat,lon); }

  private static TerrainSurface.Reading h(double height)
  { return new TerrainSurface.Reading(TerrainSurface.Status.AVAILABLE,height); }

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

  private static TerrainProfile.Result profile(TerrainSurface s,List<TerrainGeometry.Point> points,
      double step,int limit) throws IOException
  { return TerrainProfile.calculate(s,points,step,limit,()->false); }

  @Test public void sphericalDistanceAndDateLine()
  {
    assertEquals(Math.PI*TerrainGeometry.EARTH_RADIUS_METERS/180,
        TerrainGeometry.distance(p(0,0),p(0,1)),1e-8);
    var arc=new TerrainGeometry.Arc(p(0,179),p(0,-179));
    assertEquals(222390.16,arc.distanceMeters(),0.1);
    assertEquals(180,Math.abs(arc.at(.5).longitude()),1e-10);
    assertEquals(0,arc.at(.5).latitude(),1e-10);
    assertEquals(p(0,179),arc.at(0));
    assertEquals(p(0,-179),arc.at(1));
  }

  @Test public void polarIdentityAndAmbiguousArcs()
  {
    assertEquals(p(90,0),p(90,123));
    assertEquals(0,TerrainGeometry.distance(p(90,-180),p(90,100)),0);
    var arc=new TerrainGeometry.Arc(p(80,0),p(80,180));
    assertEquals(90,arc.at(.5).latitude(),1e-10);
    assertThrows(IllegalArgumentException.class,()->new TerrainGeometry.Arc(p(0,0),p(0,180)));
    assertThrows(IllegalArgumentException.class,()->arc.at(Double.NaN));
    assertThrows(IllegalArgumentException.class,()->p(0,181));
    assertTrue(TerrainGeometry.distance(p(0,0),p(0,1e-10))>0);
  }

  @Test public void preservesVerticesAndBoundsIntervals() throws IOException
  {
    var a=p(47,38);
    var b=p(47.001,38);
    var c=p(47.001,38.002);
    var result=profile(surface(q->h(100)),List.of(a,b,b,c),30,100);
    var samples=result.samples();
    assertEquals(a,samples.get(0).point());
    assertEquals(c,samples.get(samples.size()-1).point());
    assertEquals(1,samples.stream().filter(s->s.point().equals(b)).count());
    assertEquals(TerrainGeometry.distance(a,b)+TerrainGeometry.distance(b,c),
        result.statistics().distanceMeters(),1e-8);
    for(int i=1;i<samples.size();i++)
    {
      double step=samples.get(i).distanceMeters()-samples.get(i-1).distanceMeters();
      assertTrue(step>0 && step<=30+1e-8);
    }
    assertTrue(result.statistics().complete());
    assertEquals(result.statistics().distanceMeters(),result.statistics().sampledKnownDistanceMeters(),1e-8);
    assertEquals(0,result.statistics().knownAscentMeters(),0);
    assertEquals(0,result.statistics().knownDescentMeters(),0);
    assertEquals(INFO,result.source());
    assertThrows(UnsupportedOperationException.class,()->samples.clear());
  }

  @Test public void noBridgingVoidsAndDistinctMissingStatuses() throws IOException
  {
    var values=List.of(h(-20),h(10),new TerrainSurface.Reading(TerrainSurface.Status.NO_DATA,Double.NaN),
        h(100),h(80),new TerrainSurface.Reading(TerrainSurface.Status.NO_TILE,Double.NaN),h(-30));
    AtomicInteger reads=new AtomicInteger();
    List<TerrainGeometry.Point> points=new ArrayList<>();
    for(int i=0;i<values.size();i++) points.add(p(0,i*.001));
    var result=profile(surface(q->values.get(reads.getAndIncrement())),points,120,100);
    var stats=result.statistics();
    assertFalse(stats.complete());
    assertEquals(5,stats.availableSamples());
    assertEquals(7,stats.totalSamples());
    assertEquals(-30,stats.minimumMeters(),0);
    assertEquals(100,stats.maximumMeters(),0);
    assertEquals(30,stats.knownAscentMeters(),0);
    assertEquals(20,stats.knownDescentMeters(),0);
    assertEquals(stats.distanceMeters()/3,stats.sampledKnownDistanceMeters(),1e-8);
    assertEquals(TerrainSurface.Status.NO_DATA,result.samples().get(2).reading().status());
    assertEquals(TerrainSurface.Status.NO_TILE,result.samples().get(5).reading().status());
  }

  @Test public void noSamplesAndSinglePointStatistics() throws IOException
  {
    var absent=surface(q->new TerrainSurface.Reading(TerrainSurface.Status.NO_TILE,Double.NaN));
    var missing=profile(absent,List.of(p(0,0),p(0,.001)),120,10).statistics();
    assertEquals(0,missing.availableSamples());
    assertTrue(Double.isNaN(missing.minimumMeters()));
    assertTrue(Double.isNaN(missing.maximumMeters()));
    assertTrue(Double.isNaN(missing.knownAscentMeters()));
    assertTrue(Double.isNaN(missing.knownDescentMeters()));
    assertTrue(Double.isNaN(profile(absent,List.of(p(0,0)),120,10).statistics().knownAscentMeters()));
    var single=profile(surface(q->h(0)),List.of(p(0,0),p(0,0)),120,1).statistics();
    assertTrue(single.complete());
    assertEquals(1,single.totalSamples());
    assertEquals(0,single.minimumMeters(),0);
    assertEquals(0,single.distanceMeters(),0);
    assertEquals(0,single.knownDescentMeters(),0);
  }

  @Test public void limitAndInvalidGeometryAreRejectedBeforeLookup()
  {
    AtomicInteger reads=new AtomicInteger();
    var s=surface(q->{ reads.incrementAndGet(); return h(1); });
    assertThrows(IllegalArgumentException.class,()->profile(s,List.of(p(0,0),p(0,1)),1,100));
    assertThrows(IllegalArgumentException.class,()->profile(s,List.of(p(0,0),p(0,180)),100000,1000));
    assertThrows(IllegalArgumentException.class,()->profile(s,List.of(p(0,0)),Double.NaN,100));
    assertThrows(IllegalArgumentException.class,()->profile(s,List.of(p(0,0)),1,20001));
    assertThrows(IllegalArgumentException.class,()->profile(s,List.of(),1,1));
    assertEquals(0,reads.get());
  }

  @Test public void cancellationAndReadErrorsDoNotPublishPartialResults()
  {
    AtomicInteger reads=new AtomicInteger();
    var s=surface(q->{ reads.incrementAndGet(); return h(1); });
    assertThrows(InterruptedIOException.class,()->TerrainProfile.calculate(s,
        List.of(p(0,0),p(0,.01)),30,100,()->reads.get()>=2));
    assertEquals(2,reads.get());
    var io=surface(q->{ throw new IOException("damaged tile"); });
    assertThrows(IOException.class,()->profile(io,List.of(p(0,0)),30,10));
  }

  @Test public void rejectChangingSourceMetadata()
  {
    AtomicInteger reads=new AtomicInteger();
    TerrainSurface s=new TerrainSurface()
    {
      public Info info()
      {
        return reads.get()==0?INFO:new Info("synthetic","2",TerrainGrid.Datum.EGM96,
            "test fixture",1.0/1200,1.0/1200);
      }
      public Reading elevation(TerrainGeometry.Point q) { reads.incrementAndGet(); return h(1); }
    };
    assertThrows(IOException.class,()->profile(s,List.of(p(0,0)),30,10));
  }

  @Test public void actualManagedTileAdapterRetainsProvenance() throws IOException
  {
    int side=1201,bytes=2*side*side;
    var metadata=new HgtTerrainSource.Metadata("synthetic","1",TerrainGrid.Datum.EGM96,side);
    var store=TerrainStore.create(folder.newFolder(),new TerrainStore.Description(
        metadata,"test fixture",2L*(bytes+76)));
    store.importTile("N47E038.hgt",new ByteArrayInputStream(new byte[bytes]));
    var result=profile(store.source(bytes),List.of(p(47.5,38.5),p(47.501,38.5)),30,100);
    assertTrue(result.statistics().complete());
    assertEquals(0,result.statistics().minimumMeters(),0);
    assertEquals(INFO,result.source());
    assertEquals(0,result.statistics().knownAscentMeters(),0);
    var missing=profile(store.source(bytes),List.of(p(46.99,38.5)),30,100);
    assertEquals(TerrainSurface.Status.NO_TILE,missing.samples().get(0).reading().status());
  }

  @Test public void invalidSourceReadingsCannotSubstituteZeroForMissing()
  {
    assertThrows(IllegalArgumentException.class,()->new TerrainSurface.Reading(TerrainSurface.Status.NO_TILE,0));
    assertThrows(IllegalArgumentException.class,()->h(Double.NaN));
    assertThrows(IllegalArgumentException.class,()->h(Double.POSITIVE_INFINITY));
  }
}
