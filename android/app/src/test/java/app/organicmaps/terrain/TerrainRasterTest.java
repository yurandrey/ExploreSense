package app.organicmaps.terrain;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class TerrainRasterTest
{
  private static final double STEP=1.0/3600;
  private static final TerrainSurface.Info INFO=new TerrainSurface.Info("synthetic","1",
      TerrainGrid.Datum.EGM96,"test",STEP,STEP);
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
  private static TerrainGeometry.Point p(double lat,double lon)
  { return new TerrainGeometry.Point(lat,lon); }
  private static TerrainRaster raster(TerrainSurface source,int rows,int cols) throws IOException
  { return TerrainRaster.calculate(source,p(60,30),rows,cols,315,30,()->false); }

  @Test public void rollingHaloReusesReadingsAndAgreesWithPointDerivatives() throws IOException
  {
    AtomicInteger reads=new AtomicInteger();
    var source=surface(q->{ reads.incrementAndGet();return h(q.longitude()*20000+q.latitude()*3000); });
    var r=raster(source,8,12);
    assertEquals(10*14,reads.get());
    assertEquals(INFO,r.source());
    assertEquals(p(60,30),r.origin());
    assertEquals(60-7*STEP,r.pointAt(7,11).latitude(),1e-12);
    assertEquals(30+11*STEP,r.pointAt(7,11).longitude(),1e-12);
    for(int row=0;row<8;row++)
      for(int col=0;col<12;col++)
      {
        var d=TerrainDerivatives.calculate(source,r.pointAt(row,col));
        assertEquals(d.status(),r.statusAt(row,col));
        assertEquals(d.slopeDegrees(),r.valueAt(TerrainRaster.Layer.SLOPE,row,col),1e-5);
        assertEquals(d.aspectDegrees(),r.valueAt(TerrainRaster.Layer.ASPECT,row,col),2e-5);
        assertEquals(d.hillshade(315,30),r.valueAt(TerrainRaster.Layer.HILLSHADE,row,col),1e-6);
      }
  }

  @Test public void flatAspectNeutralAndTrueBlackShadeAreNotMissing() throws IOException
  {
    var r=TerrainRaster.calculate(surface(q->h(0)),p(0,0),1,1,0,0,()->false);
    assertEquals(TerrainDerivatives.Status.AVAILABLE,r.statusAt(0,0));
    assertEquals(0,r.valueAt(TerrainRaster.Layer.SLOPE,0,0),0);
    assertTrue(Float.isNaN(r.valueAt(TerrainRaster.Layer.ASPECT,0,0)));
    assertEquals(0xffa0a0a0,r.argbAt(TerrainRaster.Layer.ASPECT,0,0));
    assertEquals(0xff000000,r.argbAt(TerrainRaster.Layer.HILLSHADE,0,0));
  }

  @Test public void gapsInHaloAreMaskedAndDoNotContaminateDistantPixels() throws IOException
  {
    var r=raster(surface(q->{
      if(q.longitude()<30-STEP/2)
        return new TerrainSurface.Reading(TerrainSurface.Status.NO_TILE,Double.NaN);
      if(q.longitude()>30+2.5*STEP)
        return new TerrainSurface.Reading(TerrainSurface.Status.NO_DATA,Double.NaN);
      return h(0);
    }),2,4);
    assertEquals(TerrainDerivatives.Status.NO_TILE,r.statusAt(0,0));
    assertEquals(TerrainDerivatives.Status.AVAILABLE,r.statusAt(0,1));
    assertEquals(TerrainDerivatives.Status.NO_DATA,r.statusAt(0,2));
    assertEquals(TerrainDerivatives.Status.NO_DATA,r.statusAt(0,3));
    for(var layer:TerrainRaster.Layer.values())
    {
      assertTrue(Float.isNaN(r.valueAt(layer,0,0)));
      assertEquals(0,r.argbAt(layer,0,0));
      assertEquals(255,r.argbAt(layer,0,1)>>>24);
      assertEquals(0,r.argbAt(layer,0,2));
    }
  }

  @Test public void datelineUsesSharedCoordinatesWithoutHeightJump() throws IOException
  {
    var r=TerrainRaster.calculate(surface(q->{
      double lon=q.longitude();
      return h((lon<0?lon+360:lon)*1000);
    }),p(0,180-STEP),2,3,270,45,()->false);
    assertEquals(-180,r.pointAt(0,1).longitude(),1e-10);
    assertTrue(r.pointAt(0,2).longitude()<-179);
    for(int c=0;c<3;c++)
      assertEquals(270,r.valueAt(TerrainRaster.Layer.ASPECT,0,c),1e-4);
  }

  @Test public void unsupportedPoleRowIsTransparent() throws IOException
  {
    var r=TerrainRaster.calculate(surface(q->{
      assertTrue(Math.abs(q.latitude())<90);return h(0);
    }),p(90,0),4,2,315,45,()->false);
    assertEquals(TerrainDerivatives.Status.UNSUPPORTED_GEOMETRY,r.statusAt(0,0));
    assertEquals(TerrainDerivatives.Status.UNSUPPORTED_GEOMETRY,r.statusAt(1,0));
    assertEquals(0,r.argbAt(TerrainRaster.Layer.SLOPE,0,0));
    assertEquals(TerrainDerivatives.Status.AVAILABLE,r.statusAt(3,0));
  }

  @Test public void invalidRequestsAndCancellationDoNotPublish() 
  {
    AtomicInteger reads=new AtomicInteger();
    var source=surface(q->{reads.incrementAndGet();return h(0);});
    assertThrows(IllegalArgumentException.class,()->raster(source,257,2));
    assertThrows(IllegalArgumentException.class,()->TerrainRaster.calculate(source,p(-90,0),2,1,0,30,()->false));
    assertThrows(IllegalArgumentException.class,()->TerrainRaster.calculate(source,p(0,0),1,1,0,91,()->false));
    assertEquals(0,reads.get());
    assertThrows(InterruptedIOException.class,()->TerrainRaster.calculate(source,p(0,0),8,8,0,30,
        ()->reads.get()>=20));
    assertEquals(20,reads.get());
    assertThrows(IOException.class,()->raster(surface(q->{throw new IOException("damaged");}),1,1));
  }

  @Test public void changedSourceAndOutOfBoundsAreRejected() throws IOException
  {
    AtomicInteger reads=new AtomicInteger();
    var changed=new TerrainSurface()
    {
      public Info info() { return reads.get()==0?INFO:new Info("synthetic","2",
          INFO.datum(),INFO.attribution(),STEP,STEP); }
      public Reading elevation(TerrainGeometry.Point q) {reads.incrementAndGet();return h(0);}
    };
    assertThrows(IOException.class,()->raster(changed,2,2));
    var r=raster(surface(q->h(0)),2,2);
    assertThrows(IndexOutOfBoundsException.class,()->r.pointAt(2,0));
    assertThrows(IndexOutOfBoundsException.class,()->r.valueAt(TerrainRaster.Layer.SLOPE,0,-1));
  }

  @Test public void largestWindowUsesBoundedHalo() throws IOException
  {
    AtomicInteger reads=new AtomicInteger();
    var r=raster(surface(q->{reads.incrementAndGet();return h(5);}),256,256);
    assertEquals(258*258,reads.get());
    assertEquals(256,r.rows());
    assertEquals(256,r.columns());
    assertEquals(0,r.valueAt(TerrainRaster.Layer.SLOPE,255,255),0);
  }
}
