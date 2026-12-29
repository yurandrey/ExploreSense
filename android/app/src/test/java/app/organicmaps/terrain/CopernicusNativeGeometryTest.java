package app.organicmaps.terrain;

import java.io.File;
import java.io.IOException;
import java.nio.ByteOrder;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class CopernicusNativeGeometryTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static final CopernicusDged.Product PRODUCT=CopernicusDged.Product.GLO90;
  private static final TerrainTileKey KEY=new TerrainTileKey(85,30);
  private static final long BUDGET=32L*1024*1024;
  private static TerrainGeometry.Point p(double lat,double lon)
  { return new TerrainGeometry.Point(lat,lon); }

  private static File tile(File dir,TerrainTileKey key,boolean cropped) throws IOException
  {
    return CopernicusCompressedTest.writeFixture(
        new File(dir,key.fileName().replace(".hgt",".tif")),key,cropped,true,true,
        ByteOrder.LITTLE_ENDIAN,false,0);
  }

  private static CopernicusTerrainSource source(File dir,boolean cropped) throws IOException
  {
    return new CopernicusTerrainSource(dir,PRODUCT,"synthetic","fixture",BUDGET,
        cropped?CopernicusStore.Layout.CROPPED_COG:CopernicusStore.Layout.CLOSED_DGED);
  }

  @Test public void actualNativeSpacingAndConservativeBandBoundary() throws IOException
  {
    var s=source(folder.newFolder(),false);
    assertEquals(1.0/1200,s.spacingAt(p(0,0)).longitudeDegrees(),0);
    assertEquals(1.0/800,s.spacingAt(p(50.5,0)).longitudeDegrees(),0);
    assertEquals(1.0/240,s.spacingAt(p(84.5,0)).longitudeDegrees(),0);
    assertEquals(1.0/120,s.spacingAt(p(85.5,0)).longitudeDegrees(),0);
    assertEquals(1.0/120,s.spacingAt(p(85-.5/1200,0)).longitudeDegrees(),0);
    assertEquals(1.0/120,s.spacingAt(p(-85+.5/1200,0)).longitudeDegrees(),0);
    assertEquals(1.0/120,s.spacingAt(p(90,0)).longitudeDegrees(),0);
    assertEquals(1.0/1200,s.spacingAt(p(85.5,0)).latitudeDegrees(),0);
  }

  @Test public void metricDerivativesAndRasterAgreeAtNativeSpacing() throws IOException
  {
    File dir=folder.newFolder();tile(dir,KEY,false);
    var s=source(dir,false);
    var center=p(85.5,30.5);
    var d=TerrainDerivatives.calculate(s,center);
    assertTrue(d.available());
    assertEquals(1.0/120,d.spacing().longitudeDegrees(),0);
    double phi=Math.toRadians(85.5),e2=6.6943799901413165e-3;
    double w=Math.sqrt(1-e2*Math.sin(phi)*Math.sin(phi));
    double dx=6378137.0/w*Math.cos(phi)*Math.PI/180/120;
    double dy=6378137.0*(1-e2)/(w*w*w)*Math.PI/180/1200;
    assertEquals(.5/dx,d.eastGradient(),1e-10);
    assertEquals(-.25/dy,d.northGradient(),1e-10);
    var r=TerrainRaster.calculate(s,center,4,4,315,45,()->false);
    assertEquals(d.spacing(),r.spacing());
    assertEquals(30.5+3.0/120,r.pointAt(0,3).longitude(),1e-12);
    assertEquals(d.slopeDegrees(),r.valueAt(TerrainRaster.Layer.SLOPE,0,0),1e-6);
    assertEquals(d.aspectDegrees(),r.valueAt(TerrainRaster.Layer.ASPECT,0,0),2e-5);
    assertEquals(d.hillshade(315,45),r.valueAt(TerrainRaster.Layer.HILLSHADE,0,0),1e-6);
  }

  @Test public void rasterRejectsMixedStencilSpacingBeforeElevationReads() throws IOException
  {
    var source=source(folder.newFolder(),false);
    var count=new java.util.concurrent.atomic.AtomicInteger();
    TerrainSurface s=new TerrainSurface()
    {
      public Info info() { return source.info(); }
      public Spacing spacingAt(TerrainGeometry.Point q) { return source.spacingAt(q); }
      public Reading elevation(TerrainGeometry.Point q)
      { count.incrementAndGet();return new Reading(Status.AVAILABLE,0); }
    };
    assertThrows(IllegalArgumentException.class,()->TerrainRaster.calculate(s,
        p(85+1.0/1200,30.5),5,4,315,45,()->false));
    assertEquals(0,count.get());
  }

  @Test public void fractionalNativeContoursDoNotQuantizeHeight() throws IOException
  {
    File dir=folder.newFolder();File f=tile(dir,KEY,false);
    var t=CopernicusDged.read(f,KEY,PRODUCT);
    var r=TerrainContours.extract(t,400,401,0,1,1,100,()->false);
    assertEquals(TerrainGrid.Datum.EGM2008,r.datum());
    assertEquals(1,r.validCells());
    assertEquals(0,r.missingCells());
    assertFalse(r.segments().isEmpty());
    var endpoints=new java.util.ArrayList<TerrainContours.Point>();
    for(var line:r.segments())
    {
      assertEquals(0,line.elevationMeters());
      endpoints.add(line.from());endpoints.add(line.to());
    }
    assertTrue(endpoints.stream().anyMatch(q->
        Math.abs(q.latitude()-(86-400.5/1200))<1e-10 && q.longitude()==30));
    assertTrue(endpoints.stream().anyMatch(q->
        Math.abs(q.longitude()-(30+.25/120))<1e-10 && q.latitude()==t.latitudeAt(400)));
    var s=source(dir,false);
    assertEquals(r,s.contours(KEY,400,401,0,1,1,100,()->false));
  }

  @Test public void croppedContourWindowRequiresOwnedNeighborNodes() throws IOException
  {
    File dir=folder.newFolder();tile(dir,KEY,true);
    var s=source(dir,true);
    var absent=s.contours(KEY,1199,1200,119,120,50,100,()->false);
    assertEquals(1,absent.missingCells());
    assertTrue(absent.segments().isEmpty());
    tile(dir,new TerrainTileKey(85,31),true);
    tile(dir,new TerrainTileKey(84,30),true);
    assertEquals(1,s.contours(KEY,1199,1200,119,120,50,100,()->false).missingCells());
    tile(dir,new TerrainTileKey(84,31),true);
    var r=s.contours(KEY,1199,1200,119,120,50,100,()->false);
    assertEquals(1,r.validCells());
    assertEquals(0,r.missingCells());
    assertFalse(r.segments().isEmpty());
    // Native row 1199/column 119 and east node have heights 259.125
    // and 199.625. The level 250 intersection is on their shared row.
    double lon=30+(119+(259.125-250)/59.5)/120;
    double lat=86-1199.0/1200;
    assertTrue(r.segments().stream().filter(q->q.elevationMeters()==250).anyMatch(q->
        Math.abs(q.from().latitude()-lat)<1e-10 && Math.abs(q.from().longitude()-lon)<1e-10 ||
        Math.abs(q.to().latitude()-lat)<1e-10 && Math.abs(q.to().longitude()-lon)<1e-10));
    assertThrows(IllegalArgumentException.class,()->s.contours(KEY,0,1200,0,121,50,100,()->false));
    assertThrows(java.io.InterruptedIOException.class,()->s.contours(KEY,0,1,0,1,50,100,()->true));
  }
}
