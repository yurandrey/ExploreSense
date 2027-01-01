// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import app.organicmaps.sdk.terrain.NativeTerrain;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteOrder;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Actual JNI calls on host JVM and Android ART; both use the same
 * JNI source and C++ kernel as the Android target. Host execution alone is not an APK/device test. */
public final class NativeTerrainBridgeTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();

  @Test public void viewshedProjectionBridgeWithoutDemHandles() throws Exception
  {
    byte[] cells=new byte[32];
    cells[2*4+1]=5;cells[2*4+2]=6;
    var grid=new NativeTerrain.ViewshedGrid(0,0,1000,8,4,true,cells);
    java.util.Arrays.fill(cells,(byte)2); // Snapshot is independent.
    var colors=new java.util.HashSet<Integer>();
    for(int y:new int[]{16383,16384})
      for(int x:new int[]{16383,16384})
      {
        var pixels=grid.renderTile(15,x,y,32,()->false);
        assertEquals(1024,pixels.length);
        for(int pixel:pixels) colors.add(pixel);
      }
    assertEquals(java.util.Set.of(0,0xff259d80,0xffcc6942,0xff85858b),colors);
    var outside=grid.renderTile(3,0,0,16,()->false);
    for(int pixel:outside) assertEquals(0,pixel);
    assertThrows(IllegalArgumentException.class,()->grid.renderTile(15,16384,16384,257,()->false));
    assertThrows(IllegalArgumentException.class,()->new NativeTerrain.ViewshedGrid(0,0,1000,8,4,true,new byte[1]));
    cells[0]=3;
    assertThrows(IllegalArgumentException.class,()->new NativeTerrain.ViewshedGrid(0,0,1000,8,4,true,cells));
    cells[0]=0;
    assertThrows(IllegalArgumentException.class,()->new NativeTerrain.ViewshedGrid(0,0,1000,8,4,false,cells));
    var checkpoints=new java.util.concurrent.atomic.AtomicInteger();
    assertThrows(java.io.InterruptedIOException.class,()->grid.renderTile(15,16384,16384,32,
        ()->checkpoints.incrementAndGet()>=5));
    assertEquals(5,checkpoints.get());
    assertThrows(IllegalStateException.class,()->grid.renderTile(15,16384,16384,32,
        ()->{if(checkpoints.incrementAndGet()>=8)throw new IllegalStateException("fixture");return false;}));
    assertEquals(1024,grid.renderTile(15,16384,16384,32,()->false).length);
  }

  @Test public void javaStoredTileNativeReadAndLease() throws Exception
  {
    File root=folder.newFolder("terrain-\u00e9");
    var key=new TerrainTileKey(84,30);
    var store=CopernicusStore.create(root,new CopernicusStore.Description(
        CopernicusDged.Product.GLO90,"fixture","\u00a9 DEM \ud83d\uddfa",64L*1024*1024,
        CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.Encoding.UINT16_BLOCKS));
    assertTrue(store.importTile(key,CopernicusTiffFixture.writeFixture(folder.newFile(),
        key,false,true,true,ByteOrder.LITTLE_ENDIAN,false,0)));
    var javaSurface=store.source(65536);
    try(var nativeSurface=new NativeCopernicusSurface(root,65536))
    {
      assertEquals(javaSurface.info(),nativeSurface.info());
      for(var point:new TerrainGeometry.Point[]{new TerrainGeometry.Point(85,30),
          new TerrainGeometry.Point(85,30+1.0/240),new TerrainGeometry.Point(85-127.5/1200,30+127.5/240),
          new TerrainGeometry.Point(82.5,35)})
      {
        var expected=javaSurface.elevation(point);
        var actual=nativeSurface.elevation(point);
        assertEquals(expected.status(),actual.status());
        assertEquals(expected.heightMeters(),actual.heightMeters(),1e-8);
        assertEquals(javaSurface.spacingAt(point),nativeSurface.spacingAt(point));
      }
      assertThrows(IOException.class,()->NativeTerrain.openSurface(root,0));
      nativeSurface.verifyAll();
    }
    try(var opened=NativeTerrain.openSurface(root,0))
    {
      assertThrows(IllegalArgumentException.class,()->opened.elevation(Double.NaN,0));
      assertEquals(NativeTerrain.Status.NO_TILE,opened.elevation(0,0).status());
    }
    var closed=NativeTerrain.openSurface(root,0);
    closed.close();closed.close();
    assertThrows(IllegalStateException.class,()->closed.elevation(85,30));
    try(var out=new RandomAccessFile(new File(root, "N84E030.estb"),"rw"))
    {
      long length=out.length();
      out.seek(length-1);int b=out.readUnsignedByte();
      out.seek(length-1);out.writeByte(b^1);
    }
    try(var damaged=NativeTerrain.openSurface(root,0))
    { assertThrows(IOException.class,damaged::verifyAll); }
  }

  @Test public void productionRouteUsesNativeSurfaceAndKeepsCatalogClean() throws Exception
  {
    File parent=folder.newFolder();
    var catalog=TerrainCatalog.production(parent);
    var key=new TerrainTileKey(84,30);
    catalog.createCopernicus("cop",new CopernicusStore.Description(
        CopernicusDged.Product.GLO90,"fixture","fixture",64L*1024*1024,
        CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.Encoding.UINT16_BLOCKS));
    var input=CopernicusTiffFixture.writeFixture(folder.newFile(),key,false,true,true,
        ByteOrder.LITTLE_ENDIAN,false,0);
    assertTrue(catalog.importCopernicus("cop",key,input));
    catalog.select("cop");
    var route=RouteTerrainProfile.geometry(new double[]{84.9,30.1,84.901,30.102});
    var legacy=new TerrainCatalog(parent);
    legacy.select("cop");
    var expected=legacy.routeProfile(65536,route,()->false);
    assertEquals(RouteTerrainProfile.State.COMPLETE,expected.state());
    // Native lease busy must be an error, never a silent Java retry.
    try(var held=NativeTerrain.openSurface(new File(parent,"cop"),0))
    {
      assertNotNull(held.info());
      assertThrows(IOException.class,()->catalog.routeProfile(65536,route,()->false));
    }
    var actual=catalog.routeProfile(65536,route,()->{
      assertThrows(IllegalStateException.class,catalog::clearSelection);
      return false;
    });
    assertEquals(expected.state(),actual.state());
    assertEquals(expected.profile().samples().size(),actual.profile().samples().size());
    for(int i=0;i<actual.profile().samples().size();i++)
    {
      var a=actual.profile().samples().get(i);
      var e=expected.profile().samples().get(i);
      assertEquals(e.point(),a.point());
      assertEquals(e.distanceMeters(),a.distanceMeters(),0);
      assertEquals(e.reading().status(),a.reading().status());
      assertEquals(e.reading().heightMeters(),a.reading().heightMeters(),1e-8);
    }
    assertTrue(new File(parent,"cop.exploresense-dem.lock").isFile());
    assertEquals(1,catalog.list().size());
    var absent=RouteTerrainProfile.geometry(new double[]{60,24,60.001,24.002});
    assertTrue(catalog.routeProfile(0,absent,()->false).permitsMwmFallback());
    assertThrows(java.io.InterruptedIOException.class,()->catalog.routeProfile(0,route,()->true));
    assertEquals("cop",catalog.selectedId());
    assertEquals(RouteTerrainProfile.State.COMPLETE,catalog.routeProfile(65536,route,()->false).state());
    assertTrue(new File(parent,"unexpected.exploresense-dem.lock").createNewFile());
    assertEquals(2,catalog.list().size());
    assertFalse(catalog.list().get(1).available());
  }

  // Intentional early close: verify shared grid survives owner invalidation.
  @SuppressWarnings("try")
  @Test public void nativeGeoidCachePreservesDatumAndInvalidates() throws Exception
  {
    var point=new TerrainGeometry.Point(60.025,30.025);
    var ellipsoid=new HeightReference.Height(123,TerrainGrid.Datum.WGS84_ELLIPSOID);
    var normalized=new HeightReference.Height(20,TerrainGrid.Datum.EGM2008);
    // Android java.io.tmpdir may be an alias of the private directory.
    // Production passes a canonical private path; test the same contract.
    File directory=folder.newFolder().getCanonicalFile();
    File file=new File(directory,"egm2008-5.esg");
    try(var cache=new NativeGeoidCache())
    {
      assertSame(normalized,cache.normalize(file,normalized,null));
      assertThrows(IOException.class,()->cache.normalize(file,
          new HeightReference.Height(20,TerrainGrid.Datum.EGM96),point));
      assertThrows(IOException.class,()->cache.normalize(file,ellipsoid,point));
      GeoidFixture.write(file,true);
      cache.verify(file);
      var javaGrid=Egm2008Resource.open(directory);
      for(var p:new TerrainGeometry.Point[]{point,new TerrainGeometry.Point(90,80),
          new TerrainGeometry.Point(-90,-120),new TerrainGeometry.Point(45,180),
          new TerrainGeometry.Point(45,-180)})
      {
        var result=cache.normalize(file,ellipsoid,p);
        assertEquals(TerrainGrid.Datum.EGM2008,result.datum());
        assertEquals(javaGrid.orthometricHeight(p,123),result.meters(),1e-8);
      }
      try(var pinned=cache.snapshot(file))
      {
        cache.close();
        assertEquals(javaGrid.orthometricHeight(point,123),
            pinned.orthometricHeight(point.latitude(),point.longitude(),123),1e-8);
        // The recording snapshot remains valid when the cache is invalidated.
        cache.verify(file);
        cache.close();
        assertEquals(javaGrid.orthometricHeight(point,123),
            pinned.orthometricHeight(point.latitude(),point.longitude(),123),1e-8);
      }
      cache.verify(file);
      Thread.currentThread().interrupt();
      try { assertThrows(java.io.InterruptedIOException.class,()->cache.normalize(file,ellipsoid,point)); }
      finally { Thread.interrupted(); }
      GeoidFixture.corrupt(file);
      assertThrows(IOException.class,()->cache.normalize(file,ellipsoid,point));
      assertTrue(file.isFile());
      GeoidFixture.write(file,false);
      assertEquals(111,cache.normalize(file,ellipsoid,point).meters(),1e-8);
      assertTrue(file.delete());
      assertThrows(IOException.class,()->cache.normalize(file,ellipsoid,point));
      // Error invalidation released the cached handle.
      GeoidFixture.write(file,false);
      try(var a=NativeTerrain.openGeoid(file);var b=NativeTerrain.openGeoid(file);
          var c=NativeTerrain.openGeoid(file);var d=NativeTerrain.openGeoid(file))
      {
        for(var handle:new NativeTerrain.Geoid[]{a,b,c,d})
          assertEquals(111,handle.orthometricHeight(60,24,123),1e-8);
        assertThrows(IOException.class,()->cache.verify(file));
      }
    }
  }

  @Test public void productionDownloadUsesNativeImportAndCancellation() throws Exception
  {
    File parent=folder.newFolder(),scratch=folder.newFolder();
    var catalog=TerrainCatalog.production(parent);
    var provider=TerrainDownload.Provider.GLO90;
    var key=new TerrainTileKey(85,30);
    var region=new TerrainRegion(85.1,30.1,85.9,30.9);
    long budget=64L*1024*1024;
    File input=CopernicusTiffFixture.writeFixture(folder.newFile(),key,true,true,true,
        ByteOrder.LITTLE_ENDIAN,false,0);
    catalog.createCopernicus(provider.id(),provider.description(budget));
    File root=new File(parent,provider.id());
    var review=TerrainDownload.prepare(catalog,provider,region,budget);
    var requests=new java.util.ArrayList<String>();
    TerrainDownload.Transport transport=url->{
      requests.add(url.toString());
      if(url.toString().equals(provider.index().toString()))
        return new java.io.ByteArrayInputStream((provider.name(key)+"\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
      if(url.toString().equals(provider.tile(key).toString())) return new java.io.FileInputStream(input);
      throw new IOException("Unexpected tile");
    };
    // Lease contention proves the production downloader did not use Java fallback.
    try(var held=NativeTerrain.openSurface(root,0))
    {
      assertNotNull(held.info());
      assertThrows(IOException.class,()->TerrainDownload.download(catalog,review,scratch,transport,
          (a,b,c)->{},()->false));
    }
    assertEquals(0,catalog.list().get(0).dataset().tiles());
    assertEquals(0,scratch.list().length);
    var checkpoints=new java.util.concurrent.atomic.AtomicInteger();
    assertThrows(java.io.InterruptedIOException.class,()->catalog.importDownloadedCopernicus(
        provider.id(),key,input,()->checkpoints.incrementAndGet()>=10));
    assertTrue(checkpoints.get()>=10);
    assertEquals(0,catalog.list().get(0).dataset().tiles());
    assertEquals(0,catalog.list().get(0).dataset().interruptedImports());
    requests.clear();
    var routeReview=RouteTerrainDownload.prepare(catalog,null,provider,
        java.util.List.of(new TerrainGeometry.Point(85.5,30.1),
            new TerrainGeometry.Point(85.5,30.2)),()->false);
    assertEquals(java.util.List.of(key),routeReview.coverage().missingPrimary());
    assertTrue(routeReview.coverage().missingHalo().isEmpty());
    var result=TerrainDownload.download(catalog,routeReview,scratch,transport,(a,b,c)->{},()->false);
    assertEquals(1,result.imported());
    assertTrue(result.unavailable().isEmpty());
    assertEquals(2,requests.size());
    assertEquals(0,scratch.list().length);
    assertNull(catalog.selectedId());
    catalog.verify(provider.id()); // Java verifies native EST4 publication.
    catalog.select(provider.id());
    var point=new TerrainGeometry.Point(85.5,30.5);
    var expected=catalog.calculate(65536,source->source.elevation(point));
    try(var surface=NativeTerrain.openSurface(root,65536))
    {
      assertTrue(expected.available());
      assertEquals(expected.heightMeters(),surface.elevation(85.5,30.5).heightMeters(),1e-8);
    }
    assertFalse(catalog.importDownloadedCopernicus(provider.id(),key,input,()->false));
    assertTrue(new File(root,"N85E030.estb").isFile());
  }

  @Test public void mapRasterUsesNativeProjectedPixelCenters() throws Exception
  {
    File parent=folder.newFolder();
    var catalog=TerrainCatalog.production(parent);
    var key=new TerrainTileKey(84,30);
    catalog.createCopernicus("cop",new CopernicusStore.Description(
        CopernicusDged.Product.GLO90,"fixture","fixture",64L*1024*1024,
        CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.Encoding.UINT16_BLOCKS));
    assertTrue(catalog.importCopernicus("cop",key,CopernicusTiffFixture.writeFixture(folder.newFile(),
        key,false,true,true,ByteOrder.LITTLE_ENDIAN,false,0)));
    int zoom=14,n=1<<zoom;
    double lat=84.5,lon=30.5;
    int x=(int)((lon+180)/360*n);
    int y=(int)((1-Math.log(Math.tan(Math.PI/4+Math.toRadians(lat)/2))/Math.PI)*n/2);
    var request=new NativeTerrain.RasterRequest(zoom,x,y,16,315,45);
    assertThrows(IOException.class,()->catalog.mapRaster(request,NativeTerrain.RasterLayer.HILLSHADE,()->false));
    catalog.select("cop");
    var raster=catalog.mapRaster(request,NativeTerrain.RasterLayer.HILLSHADE,()->false);
    assertEquals(request,raster.request());
    assertEquals(256,raster.copyArgb().length);
    var legacy=new TerrainCatalog(parent);
    legacy.select("cop");
    for(int row:new int[]{0,7,8,15})
      for(int col:new int[]{0,15})
      {
        double u=(x+(col+.5)/16)/n,v=(y+(row+.5)/16)/n;
        var point=new TerrainGeometry.Point(Math.toDegrees(Math.atan(Math.sinh(Math.PI*(1-2*v)))),u*360-180);
        var expected=legacy.calculate(65536,source->TerrainDerivatives.calculate(source,point));
        assertEquals(expected.status().name(),raster.statusAt(row,col).name());
        if(expected.available())
        {
          int gray=Math.round((float)expected.hillshade(315,45)*255);
          assertEquals(0xff000000|(gray<<16)|(gray<<8)|gray,raster.argbAt(row,col));
        }
      }
    assertEquals(NativeTerrain.RasterStatus.AVAILABLE,raster.statusAt(8,8));
    for(var pair:java.util.List.of(
        java.util.List.of(NativeTerrain.RasterLayer.SLOPE,NativeTerrain.RasterLayer.SHADED_SLOPE),
        java.util.List.of(NativeTerrain.RasterLayer.ASPECT,NativeTerrain.RasterLayer.SHADED_ASPECT)))
    {
      var plain=catalog.mapRaster(request,pair.get(0),()->false);
      var composite=catalog.mapRaster(request,pair.get(1),()->false);
      for(int row=0;row<16;row++)
        for(int col=0;col<16;col++)
        {
          assertEquals(plain.statusAt(row,col),composite.statusAt(row,col));
          assertEquals(raster.statusAt(row,col),composite.statusAt(row,col));
          int rgb=plain.argbAt(row,col),shaded=composite.argbAt(row,col);
          assertEquals(rgb>>>24,shaded>>>24);
          if(composite.statusAt(row,col)==NativeTerrain.RasterStatus.AVAILABLE)
          {
            double light=.55+.45*(raster.argbAt(row,col)&255)/255.0;
            for(int shift:new int[]{0,8,16})
              assertEquals(((rgb>>>shift)&255)*light,(shaded>>>shift)&255,1.0);
          }
          else assertEquals(0,shaded);
        }
    }
    int[] copied=raster.copyArgb();copied[0]=0;
    assertNotEquals(0,raster.argbAt(0,0));
    var absent=catalog.mapRaster(new NativeTerrain.RasterRequest(14,8192,8192,8,315,45),
        NativeTerrain.RasterLayer.SLOPE,()->false);
    assertEquals(NativeTerrain.RasterStatus.NO_TILE,absent.statusAt(0,0));
    assertEquals(0,absent.argbAt(0,0));
    var checks=new java.util.concurrent.atomic.AtomicInteger();
    assertThrows(java.io.InterruptedIOException.class,()->catalog.mapRaster(request,
        NativeTerrain.RasterLayer.ASPECT,()->checks.incrementAndGet()>=3));
    assertEquals(NativeTerrain.RasterStatus.AVAILABLE,catalog.mapRaster(request,
        NativeTerrain.RasterLayer.ASPECT,()->false).statusAt(8,8));
    assertThrows(IllegalArgumentException.class,()->new NativeTerrain.RasterRequest(14,n,0,16,315,45));
  }

  @Test public void selectedPointSlopeUsesNativeDerivatives() throws Exception
  {
    File parent=folder.newFolder();
    var catalog=TerrainCatalog.production(parent);
    var key=new TerrainTileKey(84,30);
    catalog.createCopernicus("cop",new CopernicusStore.Description(
        CopernicusDged.Product.GLO90,"fixture","fixture",64L*1024*1024,
        CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.Encoding.UINT16_BLOCKS));
    assertTrue(catalog.importCopernicus("cop",key,CopernicusTiffFixture.writeFixture(folder.newFile(),
        key,false,true,true,ByteOrder.LITTLE_ENDIAN,false,0)));
    var point=new TerrainGeometry.Point(84.5,30.5);
    assertThrows(IOException.class,()->catalog.pointSlope(point,()->false));
    catalog.select("cop");
    var slope=catalog.pointSlope(point,()->false);
    assertTrue(slope.available());
    assertTrue(slope.slopeDegrees()>0);
    var legacy=new TerrainCatalog(parent);
    legacy.select("cop");
    var expected=legacy.calculate(65536,source->TerrainDerivatives.calculate(source,point));
    assertEquals(expected.slopeDegrees(),slope.slopeDegrees(),1e-8);
    assertEquals(expected.slopePercent(),slope.slopePercent(),1e-8);
    assertEquals(expected.aspectDegrees(),slope.downhillAzimuth(),1e-8);
    assertEquals((slope.downhillAzimuth()+180)%360,slope.uphillAzimuth(),1e-8);
    assertEquals(slope.slopeDegrees(),slope.along(slope.uphillAzimuth()).degrees(),1e-8);
    assertEquals(-slope.slopePercent(),slope.along(slope.downhillAzimuth()).percent(),1e-8);
    assertEquals(0,slope.along((slope.uphillAzimuth()+90)%360).percent(),1e-8);
    assertThrows(IllegalArgumentException.class,()->slope.along(361));
    try(var lease=NativeTerrain.openSurface(new File(parent,"cop"),0))
    {
      assertNotNull(lease.info());
      assertThrows(IOException.class,()->catalog.pointSlope(point,()->false));
    }
    var absent=catalog.pointSlope(new TerrainGeometry.Point(0,0),()->false);
    assertEquals(NativeTerrain.RasterStatus.NO_TILE,absent.status());
    assertTrue(Double.isNaN(absent.slopeDegrees()));
    assertTrue(Double.isNaN(absent.uphillAzimuth()));
    assertTrue(Double.isNaN(absent.downhillAzimuth()));
    assertTrue(Double.isNaN(absent.along(180).degrees()));
    var flat=new NativeTerrain.PointSlope(NativeTerrain.RasterStatus.AVAILABLE,0,0,Double.NaN,Double.NaN);
    assertEquals(0,flat.along(90).percent(),0);
    assertThrows(java.io.InterruptedIOException.class,()->catalog.pointSlope(point,()->true));
    assertTrue(catalog.pointSlope(point,()->false).available());
  }

  @Test public void livePhoneHeadingSlopeRejectsStaleAndMagneticSamples()
  {
    final long now=2_000_000_000L;
    var slope=new NativeTerrain.PointSlope(NativeTerrain.RasterStatus.AVAILABLE,45,100,215,35);
    var q=app.organicmaps.sdk.measurements.Measurement.Quantity.TRUE_HEADING_DEG;
    java.util.function.DoubleFunction<app.organicmaps.sdk.measurements.Measurement> sample=
        az->new app.organicmaps.sdk.measurements.Measurement("fixture",q,az,Double.NaN,now,true);
    var up=slope.alongHeading(sample.apply(35),now);
    assertNotNull(up);
    assertEquals(35,up.trueAzimuth(),0);
    assertEquals(45,up.slope().degrees(),1e-8);
    assertEquals(-100,slope.alongHeading(sample.apply(215),now).slope().percent(),1e-8);
    assertEquals(0,slope.alongHeading(sample.apply(125),now).slope().percent(),1e-8);
    assertNotNull(slope.alongHeading(sample.apply(359.9),now+1_000_000_000L));
    assertNull(slope.alongHeading(sample.apply(35),now+1_000_000_001L));
    assertNull(slope.alongHeading(sample.apply(35),now-1));
    assertNull(slope.alongHeading(null,now));
    var magnetic=new app.organicmaps.sdk.measurements.Measurement("fixture",
        app.organicmaps.sdk.measurements.Measurement.Quantity.MAGNETIC_HEADING_DEG,35,Double.NaN,now,false);
    assertNull(slope.alongHeading(magnetic,now));
    var flat=new NativeTerrain.PointSlope(NativeTerrain.RasterStatus.AVAILABLE,0,0,Double.NaN,Double.NaN);
    assertEquals(0,flat.alongHeading(sample.apply(215),now).slope().percent(),0);
    var missing=new NativeTerrain.PointSlope(NativeTerrain.RasterStatus.NO_TILE,
        Double.NaN,Double.NaN,Double.NaN,Double.NaN);
    assertNull(missing.alongHeading(sample.apply(35),now));
  }

  @Test public void previewRasterTimingBaseline() throws Exception
  {
    File parent=folder.newFolder();
    var catalog=TerrainCatalog.production(parent);
    var key=new TerrainTileKey(84,30);
    catalog.createCopernicus("cop",new CopernicusStore.Description(
        CopernicusDged.Product.GLO90,"timing fixture","fixture",64L*1024*1024,
        CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.Encoding.UINT16_BLOCKS));
    assertTrue(catalog.importCopernicus("cop",key,CopernicusTiffFixture.writeFixture(folder.newFile(),
        key,false,true,true,ByteOrder.LITTLE_ENDIAN,false,0)));
    catalog.select("cop");
    int zoom=14,n=1<<zoom;
    double lat=84.5,lon=30.5;
    int x=(int)((lon+180)/360*n);
    int y=(int)((1-Math.log(Math.tan(Math.PI/4+Math.toRadians(lat)/2))/Math.PI)*n/2);
    var request=new NativeTerrain.RasterRequest(zoom,x,y,128,315,45);
    var layer=NativeTerrain.RasterLayer.HILLSHADE;
    long[] timings=new long[3];
    int[] previous=null;
    for(int i=0;i<timings.length;i++)
    {
      long start=System.nanoTime();
      var image=catalog.mapRaster(request,layer,()->false);
      int[] pixels=image.copyArgb();
      timings[i]=System.nanoTime()-start;
      assertEquals(128*128,pixels.length);
      assertEquals(NativeTerrain.RasterStatus.AVAILABLE,image.statusAt(64,64));
      if(previous!=null) assertArrayEquals(previous,pixels);
      previous=pixels;
    }
    System.out.printf(java.util.Locale.ROOT,
        "Terrain preview 128x128 first/repeat1/repeat2 ms: %.3f / %.3f / %.3f%n",
        timings[0]/1e6,timings[1]/1e6,timings[2]/1e6);
    // At 84.5 N the Sun is below the horizon throughout December.
    var solarRequest=new NativeTerrain.RasterRequest(zoom,x,y,128,315,45,1797854400000L);
    long solarStart=System.nanoTime();
    var night=catalog.mapRaster(solarRequest,layer,()->false);
    assertEquals(NativeTerrain.RasterStatus.AVAILABLE,night.statusAt(64,64));
    assertEquals(0xff000000,night.argbAt(64,64));
    System.out.printf(java.util.Locale.ROOT,"Terrain solar preview 128x128 ms: %.3f%n",
        (System.nanoTime()-solarStart)/1e6);
    var summer=new NativeTerrain.RasterRequest(zoom,x,y,16,315,45,1782043200000L);
    var day=catalog.mapRaster(summer,layer,()->false);
    assertEquals(NativeTerrain.RasterStatus.AVAILABLE,day.statusAt(8,8));
    assertNotEquals(0xff000000,day.argbAt(8,8));
    assertThrows(IllegalArgumentException.class,()->new NativeTerrain.RasterRequest(
        zoom,x,y,16,315,45,Long.MAX_VALUE));
    // Diagnostic only: do not make test success depend on runner speed.
    // Includes fresh catalog/session open and copy, not GPU or disk cache.
  }

  @Test public void cachedRasterParityInvalidationAndTiming() throws Exception
  {
    File parent=folder.newFolder(),cache=folder.newFolder();
    var catalog=TerrainCatalog.production(parent);
    var key=new TerrainTileKey(84,30);
    catalog.createCopernicus("cop",new CopernicusStore.Description(
        CopernicusDged.Product.GLO90,"cache fixture","fixture",64L*1024*1024,
        CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.Encoding.UINT16_BLOCKS));
    catalog.select("cop");
    assertTrue(catalog.importCopernicus("cop",key,CopernicusTiffFixture.writeFixture(folder.newFile(),
        key,false,true,true,ByteOrder.LITTLE_ENDIAN,false,0)));
    int zoom=14,n=1<<zoom;
    int x=(int)((30.5+180)/360*n),y=(int)((1-Math.log(Math.tan(Math.PI/4+Math.toRadians(84.5)/2))/Math.PI)*n/2);
    var req=new NativeTerrain.RasterRequest(zoom,x,y,128,315,45);
    var layer=NativeTerrain.RasterLayer.HILLSHADE;
    long limit=4L*1024*1024;
    try
    {
      var plain=catalog.mapRaster(req,layer,()->false);
      long start=System.nanoTime();
      var first=catalog.renderRaster(req,layer,cache,limit,()->false);
      long missNs=System.nanoTime()-start;
      assertFalse(first.cacheHit());
      assertArrayEquals(plain.copyArgb(),first.argb());
      long[] hits=new long[3];
      for(int i=0;i<hits.length;i++)
      {
        start=System.nanoTime();
        var hit=catalog.renderRaster(req,layer,cache,limit,()->false);
        hits[i]=System.nanoTime()-start;
        assertTrue(hit.cacheHit());
        assertArrayEquals(first.argb(),hit.argb());
      }
      System.out.printf(java.util.Locale.ROOT,
          "Raster cache 128x128 miss+write/hits ms: %.3f / %.3f / %.3f / %.3f%n",
          missNs/1e6,hits[0]/1e6,hits[1]/1e6,hits[2]/1e6);
      var night=new NativeTerrain.RasterRequest(zoom,x,y,128,315,45,1797854400000L);
      var solar=catalog.renderRaster(night,layer,cache,limit,()->false);
      assertFalse(solar.cacheHit());
      assertEquals(0xff000000,solar.argb()[64*128+64]);
      assertTrue(catalog.renderRaster(night,layer,cache,limit,()->false).cacheHit());
      assertFalse(catalog.renderRaster(req,NativeTerrain.RasterLayer.SLOPE,cache,limit,()->false).cacheHit());
      assertThrows(java.io.InterruptedIOException.class,()->catalog.renderRaster(req,layer,cache,limit,()->true));
      var other=new TerrainTileKey(84,31);
      assertTrue(catalog.importCopernicus("cop",other,CopernicusTiffFixture.writeFixture(folder.newFile(),
          other,false,true,true,ByteOrder.LITTLE_ENDIAN,false,0)));
      var changed=catalog.renderRaster(req,layer,cache,limit,()->false);
      assertFalse(changed.cacheHit());
      assertArrayEquals(first.argb(),changed.argb());
      assertTrue(catalog.renderRaster(req,layer,cache,limit,()->false).cacheHit());
      assertTrue(NativeTerrain.resizeRasterCache(cache,65536,true));
      assertFalse(catalog.renderRaster(req,layer,cache,65536,()->false).cacheHit());
      assertTrue(NativeTerrain.resizeRasterCache(cache,limit,false));
      assertFalse(catalog.renderRaster(req,layer,cache,limit,()->false).cacheHit());
      assertTrue(catalog.renderRaster(req,layer,cache,limit,()->false).cacheHit());
      var disabled=catalog.renderRaster(req,layer,cache,0,()->false);
      assertFalse(disabled.cacheHit());
      assertArrayEquals(first.argb(),disabled.argb());
      assertFalse(catalog.renderRaster(req,layer,cache,limit,()->false).cacheHit());
      assertTrue(NativeTerrain.clearRasterCache(cache));
      assertFalse(catalog.renderRaster(req,layer,cache,limit,()->false).cacheHit());
      File unavailable=new File(parent,"not-created-cache");
      var noCache=catalog.renderRaster(req,layer,unavailable,limit,()->false);
      assertFalse(noCache.cacheHit());
      assertArrayEquals(first.argb(),noCache.argb());
    }
    finally { assertTrue(NativeTerrain.clearRasterCache(cache)); }
  }

  @Test public void nativeContourViewportAndCancellation() throws Exception
  {
    File parent=folder.newFolder();
    var catalog=TerrainCatalog.production(parent);
    var key=new TerrainTileKey(84,30);
    catalog.createCopernicus("cop",new CopernicusStore.Description(
        CopernicusDged.Product.GLO90,"fixture","fixture",64L*1024*1024,
        CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.Encoding.UINT16_BLOCKS));
    assertTrue(catalog.importCopernicus("cop",key,CopernicusTiffFixture.writeFixture(folder.newFile(),
        key,false,true,true,ByteOrder.LITTLE_ENDIAN,false,0)));
    int zoom=14,n=1<<zoom;
    double lat=84.5,lon=30.5;
    int x=(int)((lon+180)/360*n),y=(int)((1-Math.log(Math.tan(Math.PI/4+Math.toRadians(lat)/2))/Math.PI)*n/2);
    int[] keys={zoom,x,y,zoom,x+1,y};
    assertThrows(IOException.class,()->catalog.contourFrame(keys,20,true,()->false));
    catalog.select("cop");
    double[] packet=catalog.contourFrame(keys,5,true,()->false);
    assertEquals(1,packet[0],0);
    assertEquals(zoom,packet[1],0);
    assertEquals(5,packet[2],0);
    assertEquals(25,packet[3],0);
    assertTrue(packet[4]>0);
    assertEquals(6+6*(int)packet[4]+4*(int)packet[5],packet.length);
    assertArrayEquals(packet,catalog.contourFrame(keys,5,true,()->false),0);
    assertThrows(IllegalArgumentException.class,()->catalog.contourFrame(
        new int[]{zoom,x,y,zoom,x,y},5,true,()->false));
    var checkpoints=new java.util.concurrent.atomic.AtomicInteger();
    assertThrows(java.io.InterruptedIOException.class,()->catalog.contourFrame(
        keys,5,true,()->checkpoints.incrementAndGet()>=4));
    try(var lease=NativeTerrain.openSurface(new File(parent,"cop"),0))
    {
      assertNotNull(lease.info());
      assertThrows(IOException.class,()->catalog.contourFrame(keys,5,true,()->false));
    }
    assertTrue(catalog.contourFrame(keys,5,true,()->false)[4]>0);
    var missing=catalog.contourFrame(new int[]{14,8192,8192},0,true,()->false);
    assertEquals(6,missing.length);
    assertEquals(0,missing[4],0);
  }

  @Test public void rasterLegendMatchesNativePalette()
  {
    var slope=NativeTerrain.rasterLegend(NativeTerrain.RasterLayer.SLOPE);
    assertEquals(7,slope.size());
    assertEquals(0,slope.get(0).value());
    assertEquals(0xff309640,slope.get(0).litArgb());
    assertEquals(90,slope.get(6).value());
    assertEquals(0xffff2d40,slope.get(6).litArgb());
    for(var e:slope) assertEquals(e.litArgb(),e.shadowArgb());
    var aspect=NativeTerrain.rasterLegend(NativeTerrain.RasterLayer.ASPECT);
    assertEquals(9,aspect.size());
    assertEquals(-1,aspect.get(8).value());
    assertEquals(0xffa0a0a0,aspect.get(8).litArgb());
    var shaded=NativeTerrain.rasterLegend(NativeTerrain.RasterLayer.SHADED_ASPECT);
    for(int i=0;i<aspect.size();i++)
    {
      assertEquals(aspect.get(i).value(),shaded.get(i).value());
      assertEquals(aspect.get(i).litArgb(),shaded.get(i).litArgb());
      assertEquals(0xff,shaded.get(i).shadowArgb()>>>24);
      assertNotEquals(shaded.get(i).litArgb(),shaded.get(i).shadowArgb());
    }
    var light=NativeTerrain.rasterLegend(NativeTerrain.RasterLayer.HILLSHADE);
    assertEquals(5,light.size());
    assertEquals(0xff000000,light.get(0).litArgb());
    assertEquals(0xffffffff,light.get(4).litArgb());
    assertThrows(UnsupportedOperationException.class,()->light.clear());
    assertThrows(IllegalArgumentException.class,()->NativeTerrain.rasterLegend(null));
  }

  @Test public void officialDemPairFallsBackWithProvenance() throws Exception
  {
    File parent=folder.newFolder();
    var catalog=TerrainCatalog.production(parent);
    String fine=TerrainDownload.Provider.GLO30.id(),coarse=TerrainDownload.Provider.GLO90.id();
    catalog.createCopernicus(fine,TerrainDownload.Provider.GLO30.description(64L*1024*1024));
    // Keep fine empty; coarse has real installed fixture. A closed
    // layout is used for the coarse fixture without requiring AWS I/O.
    catalog.createCopernicus(coarse,new CopernicusStore.Description(
        CopernicusDged.Product.GLO90,"fixture","fixture",64L*1024*1024,
        CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.Encoding.UINT16_BLOCKS));
    var key=new TerrainTileKey(84,30);
    assertTrue(catalog.importCopernicus(coarse,key,CopernicusTiffFixture.writeFixture(folder.newFile(),
        key,false,true,true,ByteOrder.LITTLE_ENDIAN,false,0)));
    var point=new TerrainGeometry.Point(84.5,30.5);
    catalog.select(coarse);
    var expected=catalog.pointSlope(point,()->false);
    var result=catalog.preferredPointSlope(point,()->false);
    assertTrue(result.slope().available());
    assertEquals(90,result.resolutionMeters());
    assertEquals(coarse,result.datasetId());
    assertEquals(NativeTerrain.RasterStatus.NO_TILE,result.fineMissing());
    assertEquals(expected,result.slope());
    catalog.select(fine);
    assertEquals(result,catalog.preferredPointSlope(point,()->false));
    var absent=catalog.preferredPointSlope(new TerrainGeometry.Point(0,0),()->false);
    assertFalse(absent.slope().available());
    assertTrue(Double.isNaN(absent.slope().slopeDegrees()));
    assertThrows(java.io.InterruptedIOException.class,()->catalog.preferredPointSlope(point,()->true));
    try(var locked=NativeTerrain.openSurface(new File(parent,fine),0))
    {
      assertNotNull(locked.info());
      assertThrows(IOException.class,()->catalog.preferredPointSlope(point,()->false));
    }
    assertEquals(result,catalog.preferredPointSlope(point,()->false));
    int zoom=14,n=1<<zoom;
    int x=(int)((30.5+180)/360*n);
    int y=(int)((1-Math.log(Math.tan(Math.PI/4+Math.toRadians(84.5)/2))/Math.PI)*n/2);
    var request=new NativeTerrain.RasterRequest(zoom,x,y,16,315,45,1782043200000L);
    var layer=NativeTerrain.RasterLayer.SHADED_SLOPE;
    var mixed=catalog.mapRaster(request,layer,()->false);
    assertNotNull(mixed.fallbackInfo());
    try(var source=NativeTerrain.openSurface(new File(parent,coarse),1024*1024))
    {
      var plain=source.mapRaster(request,layer,()->false);
      assertArrayEquals(plain.copyArgb(),mixed.copyArgb());
      for(int row=0;row<16;row++)
        for(int col=0;col<16;col++)
        {
          assertEquals(plain.statusAt(row,col),mixed.statusAt(row,col));
          assertEquals(NativeTerrain.RasterSource.FALLBACK,mixed.sourceAt(row,col));
          assertEquals(plain.infoAt(row,col),mixed.infoAt(row,col));
        }
    }
    var vertices=RouteTerrainProfile.geometry(new double[]{84.5,30.5,84.501,30.5});
    var profile=catalog.routeProfile(32L*1024*1024,vertices,()->false);
    assertEquals(RouteTerrainProfile.State.COMPLETE,profile.state());
    assertNotNull(profile.profile().fallbackSource());
    assertEquals(profile.profile().samples().size(),profile.profile().statistics().fallbackSamples());
    assertEquals(0,profile.profile().statistics().sourceTransitions());
    assertTrue(profile.profile().samples().stream().allMatch(p->p.source()==TerrainProfile.Source.FALLBACK));
    assertEquals(1,RouteTerrainProfile.knownRuns(profile.profile()).size());
    var missingProfile=catalog.routeProfile(32L*1024*1024,
        RouteTerrainProfile.geometry(new double[]{0,0,0,.001}),()->false);
    assertEquals(RouteTerrainProfile.State.ABSENT,missingProfile.state());
    var adjacent=catalog.routeProfile(32L*1024*1024,
        RouteTerrainProfile.geometry(new double[]{83.5,30.5,83.501,30.5}),()->false);
    assertEquals(RouteTerrainProfile.State.INCOMPLETE,adjacent.state());
    assertFalse(adjacent.permitsMwmFallback());
    assertThrows(java.io.InterruptedIOException.class,()->catalog.routeProfile(
        32L*1024*1024,vertices,()->true));
    int[] keys={zoom,x,y,zoom,x+1,y};
    var contours=catalog.contourFrame(keys,5,true,()->false);
    assertTrue(contours[4]>0);
    assertArrayEquals(NativeTerrain.contourFrame(new File(parent,coarse),keys,5,true,()->false),contours,0);
    assertEquals(6,catalog.contourFrame(new int[]{14,8192,8192},0,true,()->false).length);
    assertThrows(java.io.InterruptedIOException.class,()->catalog.contourFrame(keys,5,true,()->true));
    assertThrows(IllegalArgumentException.class,()->NativeTerrain.contourFrame(
        new File(parent,coarse),new File(parent,fine),keys,5,true,()->false));
    var empty=catalog.mapRaster(new NativeTerrain.RasterRequest(14,8192,8192,8,315,45),layer,()->false);
    assertEquals(NativeTerrain.RasterSource.UNAVAILABLE,empty.sourceAt(0,0));
    assertNull(empty.infoAt(0,0));
    assertEquals(0,empty.argbAt(0,0));
    assertThrows(java.io.InterruptedIOException.class,()->catalog.mapRaster(request,layer,()->true));
    assertThrows(IllegalArgumentException.class,()->NativeTerrain.preferredMapRaster(
        new File(parent,coarse),new File(parent,fine),request,layer,()->false));
    assertThrows(IllegalArgumentException.class,()->NativeTerrain.preferredPointSlope(
        new File(parent,coarse),new File(parent,fine),84.5,30.5));
  }

  @Test public void nativePressureReferenceSession() throws Exception
  {
    final long second=1_000_000_000L;
    var legacy=new app.organicmaps.sdk.measurements.AutomaticAltitudeReference();
    try(var nativeRef=new app.organicmaps.sdk.measurements.NativeAutomaticAltitudeReference())
    {
      var unavailable=app.organicmaps.sdk.measurements.AutomaticAltitudeReference.Quality.UNAVAILABLE;
      var provisional=app.organicmaps.sdk.measurements.AutomaticAltitudeReference.Quality.PROVISIONAL;
      var tracking=app.organicmaps.sdk.measurements.AutomaticAltitudeReference.Quality.TRACKING;
      var held=app.organicmaps.sdk.measurements.AutomaticAltitudeReference.Quality.HELD;
      assertEquals(unavailable,nativeRef.quality(second));
      assertFalse(nativeRef.offer(95000,second,500,31,second,second));
      for(int i=0;i<5;i++)
      {
        long t=(1+5*i)*second;
        assertTrue(nativeRef.offer(95000,t,500,5,t,t));
        assertTrue(legacy.offer(95000,t,500,5,t,t));
        assertEquals(legacy.quality(t),nativeRef.quality(t));
        assertEquals(legacy.referencePa(t),nativeRef.referencePa(t),1e-8);
        assertEquals(legacy.sampleCount(t),nativeRef.sampleCount(t));
      }
      long last=21*second;
      assertEquals(tracking,nativeRef.quality(last));
      assertEquals(5,nativeRef.inputAccuracyM(last),0);
      assertFalse(nativeRef.offer(95000,last,500,5,last,last));
      assertFalse(nativeRef.offer(95000,last,500,5,last+1,last));
      assertEquals(unavailable,nativeRef.quality(last-1));
      assertEquals(held,nativeRef.quality(last+31*second));
      assertEquals(31*second,nativeRef.referenceAgeNs(last+31*second));
      assertEquals(unavailable,nativeRef.quality(last+601*second));
      assertTrue(Double.isNaN(nativeRef.referencePa(last+601*second)));
      nativeRef.clear();
      assertEquals(unavailable,nativeRef.quality(last));
      for(int i=0;i<3;i++)
      {
        long t=(1+5*i)*second;
        assertTrue(nativeRef.offer(95000,t,500,25,t,t));
      }
      assertEquals(provisional,nativeRef.quality(11*second));
      // Repeated clear/recreate must release the bounded native registry.
      for(int i=0;i<40;i++)
      {
        nativeRef.clear();
        assertTrue(nativeRef.offer(95000,second,500,5,second,second));
      }
      try(var other=new app.organicmaps.sdk.measurements.NativeAutomaticAltitudeReference())
      {
        assertEquals(unavailable,other.quality(second));
        assertTrue(other.offer(100000,second,10,5,second,second));
        nativeRef.clear();
        assertTrue(other.offer(100000,6*second,10,5,6*second,6*second));
        assertTrue(other.offer(100000,11*second,10,5,11*second,11*second));
        assertEquals(provisional,other.quality(11*second));
      }
    }
  }

  @Test public void geoidAndHandleCapacity() throws Exception
  {
    File file=folder.newFile("egm2008-5.esg");
    GeoidFixture.write(file,false);
    try(var a=NativeTerrain.openGeoid(file);var b=NativeTerrain.openGeoid(file);
        var c=NativeTerrain.openGeoid(file);var d=NativeTerrain.openGeoid(file))
    {
      for(var grid:new NativeTerrain.Geoid[]{a,b,c,d})
        assertEquals(88,grid.orthometricHeight(60,24,100),1e-8);
      assertThrows(IOException.class,()->NativeTerrain.openGeoid(file));
      assertThrows(IllegalArgumentException.class,()->a.orthometricHeight(60,24,Double.NaN));
    }
    var closed=NativeTerrain.openGeoid(file);
    closed.close();
    assertThrows(IllegalStateException.class,()->closed.orthometricHeight(0,0,100));
    try(var out=new RandomAccessFile(file,"rw"))
    { out.seek(4);int b=out.readUnsignedByte();out.seek(4);out.writeByte(b^1); }
    assertThrows(IOException.class,()->NativeTerrain.openGeoid(file));
  }
}
