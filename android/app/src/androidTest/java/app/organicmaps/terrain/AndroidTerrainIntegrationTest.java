// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import android.content.Context;
import android.net.Uri;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import app.organicmaps.MwmApplication;
import java.io.File;
import java.nio.ByteOrder;
import java.util.UUID;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Real application context, Android private storage, SharedPreferences,
 * ContentResolver and ART/JNI. Synthetic DEM plus the real pinned offline geoid. */
@RunWith(AndroidJUnit4.class)
public final class AndroidTerrainIntegrationTest
{
  @Test public void archiveDocumentPreviewAndVerification() throws Exception
  {
    Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
    File file=new File(context.getCacheDir(),"archive-ci-"+UUID.randomUUID()+".espack");
    // Independent canonical ZIP64 fixture: Python struct/hashlib/zipfile,
    // one synthetic four-byte map resource. No production MWM claim.
    byte[] bytes=android.util.Base64.decode(
        "UEsDBC0ACAAAAAAAIQAAAAAA//////////8NABQAbWFuaWZlc3QuZXNwbQEAEAAAAAAAAAAAAAAAAAAAAAAARVNQ" +
        "TTEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA/vxAAAAAQAAAAEAAAAHRml4dHVyZQAAAAdG" +
        "aXh0dXJlAQAAAAZDb01hcHMAAAAHRml4dHVyZQAAAAYyNjExMDUAAAAIT0RiTC0xLjAAAAARU3ludGhldGljIGZp" +
        "eHR1cmUAAAAAAAAABNwRFM0HSRS9hyzB+aI+yRDqIgO8eXeasuF9oleCpiT8AAAAAQAAAACJuLIeratJK8Kd1ths" +
        "P8kNyw3wTCXcSCmYY8ZNBIi1y1BLBwh2Km+53AAAAAAAAADcAAAAAAAAAFBLAwQtAAgAAAAAACEAAAAAAP//////" +
        "////DQAUAHBheWxvYWQvMC5iaW4BABAAAAAAAAAAAAAAAAAAAAAAAGFiYwBQSwcIUGhdpwQAAAAAAAAABAAAAAAA" +
        "AABQSwECLQMtAAgAAAAAACEAdipvuf//////////DQAcAAAAAAAAAAAApIH/////bWFuaWZlc3QuZXNwbQEAGADc" +
        "AAAAAAAAANwAAAAAAAAAAAAAAAAAAABQSwECLQMtAAgAAAAAACEAUGhdp///////////DQAcAAAAAAAAAAAApIH/" +
        "////cGF5bG9hZC8wLmJpbgEAGAAEAAAAAAAAAAQAAAAAAAAAMwEAAAAAAABQSwYGLAAAAAAAAAAtAy0AAAAAAAAA" +
        "AAACAAAAAAAAAAIAAAAAAAAArgAAAAAAAACOAQAAAAAAAFBLBgcAAAAAPAIAAAAAAAABAAAAUEsFBgAAAAD/////" +
        "//////////8AAA==",android.util.Base64.DEFAULT);
    try
    {
      try(var out=new java.io.FileOutputStream(file)) {out.write(bytes);}
      Uri uri=androidx.core.content.FileProvider.getUriForFile(context,context.getPackageName()+".provider",file);
      var preview=ResourceArchiveDocuments.inspect(context,uri,false,()->false);
      assertEquals(261105L,preview.mapVersion());
      assertEquals(1,preview.regionCount());
      assertEquals(1,preview.resourceCount());
      assertEquals(4L,preview.payloadBytes());
      assertFalse(preview.payloadVerified());
      var verified=ResourceArchiveDocuments.inspect(context,uri,true,()->false);
      assertTrue(verified.payloadVerified());
      assertThrows(java.io.InterruptedIOException.class,
          ()->ResourceArchiveDocuments.inspect(context,uri,true,()->true));
      var calls=new java.util.concurrent.atomic.AtomicInteger();
      assertThrows(java.io.InterruptedIOException.class,
          ()->ResourceArchiveDocuments.inspect(context,uri,true,()->calls.incrementAndGet()>4));
      bytes[370]^=1; // corrupt stored payload, leave manifest and footer intact
      try(var out=new java.io.FileOutputStream(file)) {out.write(bytes);}
      assertFalse(ResourceArchiveDocuments.inspect(context,uri,false,()->false).payloadVerified());
      assertThrows(java.io.IOException.class,
          ()->ResourceArchiveDocuments.inspect(context,uri,true,()->false));
      assertThrows(IllegalArgumentException.class,
          ()->ResourceArchiveDocuments.inspect(context,Uri.fromFile(file),false,()->false));
    }
    finally
    {
      if(file.exists() && !file.delete()) throw new java.io.IOException("Archive test cleanup");
    }
  }

  @Test public void archiveDocumentDemImport() throws Exception
  {
    Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
    String sourceId="ci-espack-source-"+UUID.randomUUID();
    String targetId="ci-espack-target-"+UUID.randomUUID();
    var key=new TerrainTileKey(84,30);
    File input=File.createTempFile("es-ci-pack-dem-",".tif",context.getCacheDir());
    File document=File.createTempFile("es-ci-dem-",".espack",context.getCacheDir());
    try
    {
      CopernicusTiffFixture.writeFixture(input,key,false,true,true,ByteOrder.LITTLE_ENDIAN,false,0);
      var sourceDesc=new CopernicusStore.Description(CopernicusDged.Product.GLO90,
          "archive integration fixture","synthetic",64L*1024*1024,
          CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.Encoding.UINT16_BLOCKS);
      var targetDesc=new CopernicusStore.Description(CopernicusDged.Product.GLO90,
          "archive integration fixture","synthetic",96L*1024*1024,
          CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.Encoding.UINT16_BLOCKS);
      TerrainData.createCopernicus(context,sourceId,sourceDesc);
      TerrainData.createCopernicus(context,targetId,targetDesc);
      assertTrue(TerrainData.importTile(context,sourceId,TerrainCatalog.Format.DGED,key,Uri.fromFile(input)));
      File root=new File(context.getFilesDir(),"terrain-datasets");
      File source=new File(root,sourceId),target=new File(root,targetId);
      String record=key.fileName().replace(".hgt",".estb");
      ArchiveDocumentFixture.write(document,record,
          java.nio.file.Files.readAllBytes(new File(source,record).toPath()),
          java.nio.file.Files.readAllBytes(new File(source,"dataset.esd").toPath()));
      Uri uri=androidx.core.content.FileProvider.getUriForFile(context,context.getPackageName()+".provider",document);
      var review=ResourceArchiveDocuments.inspect(context,uri,false,()->false);
      assertEquals(2,review.resourceCount());
      assertEquals(64,review.manifestSha256().length());
      File installed=new File(target,record);
      assertThrows(java.io.IOException.class,()->TerrainData.importArchiveTile(context,targetId,key,uri,
          "0".repeat(64),()->false));
      assertFalse(installed.exists());
      assertThrows(java.io.InterruptedIOException.class,()->TerrainData.importArchiveTile(context,targetId,key,
          uri,review.manifestSha256(),()->true));
      assertFalse(installed.exists());
      long before=TerrainData.renderRevision();
      assertTrue(TerrainData.importArchiveTile(context,targetId,key,uri,review.manifestSha256(),()->false));
      assertTrue(installed.isFile());
      assertTrue(TerrainData.renderRevision()>before && (TerrainData.renderRevision()&1)==0);
      TerrainData.verify(context,targetId);
      assertFalse(TerrainData.importArchiveTile(context,targetId,key,uri,review.manifestSha256(),()->false));
      assertEquals(96L*1024*1024,CopernicusStore.open(target).description().byteBudget());
      assertEquals(1,CopernicusStore.open(target).coverage().tiles().size());
      byte[] original=java.nio.file.Files.readAllBytes(new File(source,record).toPath());
      byte[] imported=java.nio.file.Files.readAllBytes(installed.toPath());
      assertEquals(original.length,imported.length);
      assertArrayEquals(java.util.Arrays.copyOfRange(original,44,original.length),
          java.util.Arrays.copyOfRange(imported,44,imported.length));
      assertThrows(java.io.IOException.class,()->TerrainData.importArchiveTile(context,targetId,
          new TerrainTileKey(84,31),uri,review.manifestSha256(),()->false));
    }
    finally
    {
      if(input.exists() && !input.delete()) throw new java.io.IOException("DEM fixture cleanup");
      if(document.exists() && !document.delete()) throw new java.io.IOException("Archive fixture cleanup");
    }
  }

  @Test public void archiveDocumentDemBatchImport() throws Exception
  {
    Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
    String sourceId="ci-espack-batch-src-"+UUID.randomUUID();
    String targetId="ci-espack-batch-dst-"+UUID.randomUUID();
    var first=new TerrainTileKey(84,30);
    var second=new TerrainTileKey(84,31);
    File input=File.createTempFile("es-ci-batch-",".tif",context.getCacheDir());
    File document=File.createTempFile("es-ci-batch-",".espack",context.getCacheDir());
    try
    {
      var sourceDesc=new CopernicusStore.Description(CopernicusDged.Product.GLO90,
          "archive batch fixture","synthetic",64L*1024*1024,
          CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.Encoding.UINT16_BLOCKS);
      var targetDesc=new CopernicusStore.Description(CopernicusDged.Product.GLO90,
          "archive batch fixture","synthetic",96L*1024*1024,
          CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.Encoding.UINT16_BLOCKS);
      TerrainData.createCopernicus(context,sourceId,sourceDesc);
      TerrainData.createCopernicus(context,targetId,targetDesc);
      File root=new File(context.getFilesDir(),"terrain-datasets");
      File source=new File(root,sourceId),target=new File(root,targetId);
      var records=new java.util.TreeMap<String,byte[]>();
      for(var key:java.util.List.of(first,second))
      {
        CopernicusTiffFixture.writeFixture(input,key,false,true,true,ByteOrder.LITTLE_ENDIAN,false,0);
        assertTrue(TerrainData.importTile(context,sourceId,TerrainCatalog.Format.DGED,key,Uri.fromFile(input)));
        String record=key.fileName().replace(".hgt",".estb");
        records.put(record,java.nio.file.Files.readAllBytes(new File(source,record).toPath()));
      }
      ArchiveDocumentFixture.write(document,records,
          java.nio.file.Files.readAllBytes(new File(source,"dataset.esd").toPath()));
      Uri uri=androidx.core.content.FileProvider.getUriForFile(context,context.getPackageName()+".provider",document);
      var review=ResourceArchiveDocuments.inspect(context,uri,false,()->false);
      assertEquals(3,review.resourceCount());
      String pin=review.manifestSha256();
      var regions=ResourceArchiveDocuments.regions(context,uri,pin,()->false);
      assertEquals(1,regions.size());
      assertEquals(0,regions.get(0).index());
      assertEquals("Fixture",regions.get(0).id());
      assertEquals("Fixture",regions.get(0).name());
      var plan=ResourceArchiveDocuments.select(context,uri,pin,new int[]{0},true,true,true,()->false);
      assertEquals(pin,plan.manifestSha256());
      assertEquals(review.payloadBytes(),plan.payloadBytes());
      assertTrue(plan.maps().isEmpty());
      assertTrue(plan.dem30().isEmpty());
      assertEquals(java.util.List.of(0,1),plan.dem90());
      assertEquals(-1,plan.dem30Metadata());
      assertEquals(2,plan.dem90Metadata());
      assertEquals(2,plan.missing().size());
      assertEquals(app.organicmaps.sdk.terrain.NativeTerrain.ArchiveProduct.MAP,plan.missing().get(0).product());
      assertEquals(app.organicmaps.sdk.terrain.NativeTerrain.ArchiveProduct.GLO30,plan.missing().get(1).product());
      assertThrows(java.io.IOException.class,()->ResourceArchiveDocuments.regions(context,uri,"0".repeat(64),()->false));
      assertThrows(java.io.IOException.class,()->ResourceArchiveDocuments.select(context,uri,"0".repeat(64),
          new int[]{0},false,false,true,()->false));
      assertThrows(java.io.IOException.class,()->ResourceArchiveDocuments.select(context,uri,pin,
          new int[]{1},false,false,true,()->false));
      assertThrows(java.io.InterruptedIOException.class,()->ResourceArchiveDocuments.select(context,uri,pin,
          new int[]{0},false,false,true,()->true));
      File installedFirst=new File(target,records.firstKey());
      File installedSecond=new File(target,records.lastKey());
      int[] selection=plan.dem90().stream().mapToInt(Integer::intValue).toArray();
      assertThrows(java.io.IOException.class,()->TerrainData.importArchiveBatch(context,targetId,selection,
          uri,"0".repeat(64),()->false));
      assertThrows(java.io.IOException.class,()->TerrainData.importArchiveBatch(context,targetId,new int[]{0,2},
          uri,pin,()->false));
      assertThrows(IllegalArgumentException.class,()->TerrainData.importArchiveBatch(context,targetId,new int[]{0,0},
          uri,pin,()->false));
      assertThrows(java.io.InterruptedIOException.class,()->TerrainData.importArchiveBatch(context,targetId,selection,
          uri,pin,()->true));
      assertFalse(installedFirst.exists());
      assertFalse(installedSecond.exists());
      long before=TerrainData.renderRevision();
      var cancelled=TerrainData.importArchiveBatch(context,targetId,selection,uri,pin,installedFirst::exists);
      assertEquals(app.organicmaps.sdk.terrain.NativeTerrain.ArchiveBatchState.CANCELLED,cancelled.state());
      assertEquals(1,cancelled.stoppedAt());
      assertEquals(java.util.List.of(0),cancelled.published());
      assertTrue(cancelled.verifiedExisting().isEmpty());
      assertTrue(installedFirst.isFile());
      assertFalse(installedSecond.exists());
      assertTrue(TerrainData.renderRevision()>before && (TerrainData.renderRevision()&1)==0);
      var resumed=TerrainData.importArchiveBatch(context,targetId,selection,uri,pin,()->false);
      assertEquals(app.organicmaps.sdk.terrain.NativeTerrain.ArchiveBatchState.COMPLETE,resumed.state());
      assertEquals(-1,resumed.stoppedAt());
      assertEquals(java.util.List.of(1),resumed.published());
      assertEquals(java.util.List.of(0),resumed.verifiedExisting());
      assertTrue(installedSecond.isFile());
      TerrainData.verify(context,targetId);
      var repeat=TerrainData.importArchiveBatch(context,targetId,selection,uri,pin,()->false);
      assertEquals(app.organicmaps.sdk.terrain.NativeTerrain.ArchiveBatchState.COMPLETE,repeat.state());
      assertTrue(repeat.published().isEmpty());
      assertEquals(java.util.List.of(0,1),repeat.verifiedExisting());
      assertEquals(96L*1024*1024,CopernicusStore.open(target).description().byteBudget());
      assertEquals(2,CopernicusStore.open(target).coverage().tiles().size());
      for(var item:records.entrySet())
      {
        byte[] imported=java.nio.file.Files.readAllBytes(new File(target,item.getKey()).toPath());
        assertEquals(item.getValue().length,imported.length);
        assertArrayEquals(java.util.Arrays.copyOfRange(item.getValue(),44,item.getValue().length),
            java.util.Arrays.copyOfRange(imported,44,imported.length));
      }
    }
    finally
    {
      if(input.exists() && !input.delete()) throw new java.io.IOException("DEM batch fixture cleanup");
      if(document.exists() && !document.delete()) throw new java.io.IOException("Archive batch fixture cleanup");
    }
  }

  @Test public void privateGeoidService() throws Exception
  {
    Context target=InstrumentationRegistry.getInstrumentation().getTargetContext();
    File root=new File(target.getCacheDir(),"geoid-ci-"+UUID.randomUUID());
    assertTrue(root.mkdir());
    // Preserve the explicit unbundled-development fallback test without
    // masking or changing the real application's packaged resource.
    Context testApk=InstrumentationRegistry.getInstrumentation().getContext();
    Context context=new android.content.ContextWrapper(target)
    {
      @Override public File getFilesDir() { return root; }
      @Override public android.content.res.AssetManager getAssets() { return testApk.getAssets(); }
    };
    var assets=context.getAssets().list("geoid");
    assertTrue(assets==null || !java.util.Arrays.asList(assets).contains("egm2008-5.esg"));
    var point=new TerrainGeometry.Point(60.025,30.025);
    var ellipsoid=new HeightReference.Height(123,TerrainGrid.Datum.WGS84_ELLIPSOID);
    var normalized=new HeightReference.Height(20,TerrainGrid.Datum.EGM2008);
    try
    {
      assertEquals(GeoidData.State.MISSING,GeoidData.state(context));
      assertSame(normalized,GeoidData.normalize(context,normalized,null));
      assertThrows(java.io.IOException.class,()->GeoidData.normalize(context,ellipsoid,point));
      File file=new File(new File(root,"geoid"),"egm2008-5.esg");
      GeoidFixture.write(file,true);
      assertEquals(GeoidData.State.READY,GeoidData.state(context));
      var actual=GeoidData.normalize(context,ellipsoid,point);
      double expected=123-(-108+.003*(35000+2*(90-60.025)*12+30.025*12));
      assertEquals(TerrainGrid.Datum.EGM2008,actual.datum());
      assertEquals(expected,actual.meters(),1e-8);
      GeoidFixture.corrupt(file);
      assertEquals(GeoidData.State.DAMAGED,GeoidData.state(context));
      assertThrows(java.io.IOException.class,()->GeoidData.normalize(context,ellipsoid,point));
      assertTrue(file.isFile());
    }
    finally { GeoidData.releaseCache(); }
  }

  @Test public void bundledGeoidService() throws Exception
  {
    Context target=InstrumentationRegistry.getInstrumentation().getTargetContext();
    File root=new File(target.getCacheDir(),"bundled-geoid-ci-"+UUID.randomUUID());
    assertTrue(root.mkdir());
    Context context=new android.content.ContextWrapper(target)
    { @Override public File getFilesDir() { return root; } };
    GeoidData.releaseCache();
    try
    {
      assertEquals(1,android.provider.Settings.Global.getInt(context.getContentResolver(),
          android.provider.Settings.Global.AIRPLANE_MODE_ON));
      try(var fd=context.getAssets().openFd("geoid/egm2008-5.esg"))
      { assertEquals(18671480L,fd.getDeclaredLength()); }
      assertEquals(GeoidData.State.READY,GeoidData.state(context));
      var height=new HeightReference.Height(123,TerrainGrid.Datum.WGS84_ELLIPSOID);
      // Independent original PGM node values: cubic interpolation is
      // not necessarily exact at the nodes, so allow 0.5 m here.
      double[][] reference={{0,0,17.226},{90,0,14.898},{-90,0,-30.15},
          {51.5,0,45.921},{60,24,19.119}};
      try(var pinned=GeoidData.openTrackSnapshot(context))
      {
        for(var row:reference)
        {
          var point=new TerrainGeometry.Point(row[0],row[1]);
          var result=GeoidData.normalize(context,height,point);
          assertEquals(TerrainGrid.Datum.EGM2008,result.datum());
          assertEquals(123-row[2],result.meters(),.5);
          assertEquals(result.meters(),pinned.orthometricHeight(row[0],row[1],123),1e-8);
        }
        GeoidData.releaseCache();
        assertEquals(123-17.226,pinned.orthometricHeight(0,0,123),.5);
      }
      assertFalse(GeoidData.install(context,()->false));
      assertEquals(GeoidData.State.READY,GeoidData.state(context));
      assertFalse("No persistent duplicate geoid",new File(root,"geoid").exists());
      assertEquals(0,root.list().length);
    }
    finally { GeoidData.releaseCache(); }
  }

  @Test public void privateRasterCacheSettings() throws Exception
  {
    Context target=InstrumentationRegistry.getInstrumentation().getTargetContext();
    File root=new File(target.getCacheDir(),"raster-settings-ci-"+UUID.randomUUID());
    assertTrue(root.mkdir());
    String preferences="raster-settings-ci-"+UUID.randomUUID();
    Context context=new android.content.ContextWrapper(target)
    {
      @Override public File getCacheDir() { return root; }
      @Override public android.content.SharedPreferences getSharedPreferences(String name,int mode)
      { return target.getSharedPreferences(preferences+"-"+name,mode); }
    };
    assertEquals(1024,TerrainData.rasterCacheLimitMiB(context));
    long revision=TerrainData.renderRevision();
    try
    {
      TerrainData.setRasterCacheLimitMiB(context,128);
      assertEquals(128,TerrainData.rasterCacheLimitMiB(context));
      File cache=new File(root,"exploresense-derived-terrain");
      assertTrue(cache.mkdir());
      TerrainData.setRasterCacheLimitMiB(context,0);
      assertEquals(0,TerrainData.rasterCacheLimitMiB(context));
      TerrainData.clearRasterCache(context);
      TerrainData.setRasterCacheLimitMiB(context,1024);
      assertEquals(1024,TerrainData.rasterCacheLimitMiB(context));
      assertThrows(IllegalArgumentException.class,()->TerrainData.setRasterCacheLimitMiB(context,16385));
      assertEquals(revision,TerrainData.renderRevision());
    }
    finally { target.deleteSharedPreferences(preferences+"-exploresense_local_terrain_cache"); }
  }

  @Test public void privateImportSelectionAndNativeRoute() throws Exception
  {
    Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
    assertTrue(context.getApplicationContext() instanceof MwmApplication);
    assertTrue(context.getFilesDir().isDirectory());
    String previous=TerrainData.selectedId(context);
    String id="ci-"+UUID.randomUUID().toString();
    var key=new TerrainTileKey(84,30);
    File input=File.createTempFile("es-ci-terrain-",".tif",context.getCacheDir());
    try
    {
      CopernicusTiffFixture.writeFixture(input,key,false,true,true,ByteOrder.LITTLE_ENDIAN,false,0);
      var description=new CopernicusStore.Description(CopernicusDged.Product.GLO90,
          "instrumentation fixture","synthetic",64L*1024*1024,
          CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.Encoding.UINT16_BLOCKS);
      long before=TerrainData.renderRevision();
      assertEquals(id,TerrainData.createCopernicus(context,id,description).id());
      assertTrue(TerrainData.renderRevision()>before && (TerrainData.renderRevision()&1)==0);
      assertTrue(TerrainData.importTile(context,id,TerrainCatalog.Format.DGED,key,Uri.fromFile(input)));
      TerrainData.select(context,id);
      assertEquals(id,TerrainData.selectedId(context));
      long revision=TerrainData.renderRevision();
      var request=new app.organicmaps.sdk.terrain.NativeTerrain.RasterRequest(14,8192,8192,8,315,45);
      var layer=app.organicmaps.sdk.terrain.NativeTerrain.RasterLayer.HILLSHADE;
      assertEquals(app.organicmaps.sdk.terrain.NativeTerrain.RasterStatus.NO_TILE,
          TerrainData.mapRaster(context,id,request,layer,()->false).statusAt(0,0));
      var rendered=TerrainData.renderTile(context,id,revision,request,layer,()->false);
      assertEquals(0,rendered.argb()[0]);
      assertFalse(rendered.cacheHit());
      var point=new TerrainGeometry.Point(84.5,30.5);
      var slope=TerrainData.pointSlope(context,id,revision,point,()->false);
      assertTrue(slope.available());
      assertEquals((slope.downhillAzimuth()+180)%360,slope.uphillAzimuth(),1e-8);
      var visibilitySettings=new TerrainViewshed.Settings(200,8,4,1);
      var visibility=TerrainData.viewshed(context,id,revision,point,null,0,visibilitySettings,()->false);
      assertTrue(visibility.observer().isPresent());
      assertEquals(1.5,visibility.observer().get().offsetMeters(),1e-8);
      assertEquals(TerrainGrid.Datum.EGM2008,visibility.source().datum());
      assertEquals(65,visibility.calculation().elevationReads());
      assertEquals(0,visibility.calculation().count(TerrainVisibility.Status.UNKNOWN));
      assertEquals(256,visibility.calculation().mapGrid().renderTile(3,0,0,16,()->false).length);
      assertThrows(java.io.InterruptedIOException.class,()->TerrainData.viewshed(context,id,revision,
          point,null,0,visibilitySettings,()->true));
      TerrainData.select(context,id);
      assertThrows(java.io.InterruptedIOException.class,
          ()->TerrainData.pointSlope(context,id,revision,point,()->false));
      assertThrows(java.io.InterruptedIOException.class,()->TerrainData.viewshed(context,id,revision,
          point,null,0,visibilitySettings,()->false));
      assertThrows(java.io.InterruptedIOException.class,
          ()->TerrainData.renderTile(context,id,revision,request,layer,()->false));
      var route=RouteTerrainProfile.geometry(new double[]{84.9,30.1,84.901,30.102});
      var result=TerrainData.routeProfile(context,id,route,()->false);
      assertEquals(RouteTerrainProfile.State.COMPLETE,result.state());
      assertNotNull(result.chart());
      assertTrue(result.profile().statistics().complete());
      assertFalse(result.permitsMwmFallback());
      assertEquals(id,TerrainData.inventory(context).selected());
      TerrainData.verify(context,id);
      assertThrows(java.io.InterruptedIOException.class,
          ()->TerrainData.routeProfile(context,id,route,()->true));
      assertEquals(RouteTerrainProfile.State.COMPLETE,
          TerrainData.routeProfile(context,id,route,()->false).state());
      TerrainData.select(context,null);
      assertThrows(java.io.IOException.class,()->TerrainData.routeProfile(context,id,route,()->false));
      assertEquals(RouteTerrainProfile.State.NO_SELECTION,
          TerrainData.routeProfile(context,null,route,()->false).state());
    }
    finally
    {
      TerrainData.select(context,previous);
      // The isolated emulator is wiped between runs. Leave the committed
      // fixture dataset for diagnosis, remove only our own input scratch.
      if(input.exists() && !input.delete()) throw new java.io.IOException("Test scratch cleanup");
    }
  }
}
