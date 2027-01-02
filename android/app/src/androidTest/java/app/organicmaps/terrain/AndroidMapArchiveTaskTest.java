// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import app.organicmaps.MwmApplication;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.downloader.RegionalMapImports;
import java.io.File;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Real Android Framework owner and FileProvider transport, including
 * valid regional MWM installation and rejection of invalid documents. */
@RunWith(AndroidJUnit4.class)
public final class AndroidMapArchiveTaskTest
{
  private static <T> T owner(Callable<T> action) throws Exception
  {
    var task=new FutureTask<T>(action);
    InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
    return task.get(10,TimeUnit.SECONDS);
  }

  private static RegionalMapImports.Status await(long id) throws Exception
  {
    long deadline=android.os.SystemClock.elapsedRealtime()+15000;
    while(android.os.SystemClock.elapsedRealtime()<deadline)
    {
      var status=owner(()->RegionalMapImports.status(id));
      assertNotNull(status);
      if(status.terminal()) return status;
      Thread.sleep(25);
    }
    throw new AssertionError("Map import task did not acknowledge completion");
  }

  // Exercise the same Java worker/JNI path used by storage settings,
  // with synthetic files in private cache, not the live map root.
  private static void verifyNonDestructiveCopy(Context context) throws Exception
  {
    var root=java.nio.file.Files.createTempDirectory(context.getCacheDir().toPath(),"es-map-copy-");
    try
    {
      var from=java.nio.file.Files.createDirectories(root.resolve("source"));
      var to=java.nio.file.Files.createDirectories(root.resolve("destination"));
      var sourceVersion=java.nio.file.Files.createDirectory(from.resolve("261105"));
      var targetVersion=java.nio.file.Files.createDirectory(to.resolve("261105"));
      var a=sourceVersion.resolve("A.mwm");
      var b=sourceVersion.resolve("B.mwm");
      var targetA=targetVersion.resolve("A.mwm");
      var targetB=targetVersion.resolve("B.mwm");
      java.nio.file.Files.write(a,new byte[]{1,2,3});
      java.nio.file.Files.write(b,new byte[]{4,5,6});
      java.nio.file.Files.write(targetB,new byte[]{7});
      assertTrue(owner(()->Framework.nativeTryBeginMapStorageMove()));
      try
      {
        assertFalse(app.organicmaps.sdk.settings.StoragePathManager.moveStorage(to.toString(),from.toString()));
        assertFalse(java.nio.file.Files.exists(targetA));
        assertArrayEquals(new byte[]{7},java.nio.file.Files.readAllBytes(targetB));
        assertArrayEquals(new byte[]{1,2,3},java.nio.file.Files.readAllBytes(a));
        java.nio.file.Files.delete(targetB);
        assertTrue(app.organicmaps.sdk.settings.StoragePathManager.moveStorage(to.toString(),from.toString()));
        assertArrayEquals(java.nio.file.Files.readAllBytes(a),java.nio.file.Files.readAllBytes(targetA));
        assertArrayEquals(java.nio.file.Files.readAllBytes(b),java.nio.file.Files.readAllBytes(targetB));
        assertTrue(app.organicmaps.sdk.settings.StoragePathManager.moveStorage(to.toString(),from.toString()));
      }
      finally {owner(()->{Framework.nativeEndMapStorageMove();return null;});}
    }
    finally
    {
      try(var walk=java.nio.file.Files.walk(root))
      {
        for(var path:walk.sorted(java.util.Comparator.reverseOrder()).toList())
          java.nio.file.Files.delete(path);
      }
    }
  }

  private static void verifyMapAuthority(Context context) throws Exception
  {
    var root=java.nio.file.Files.createTempDirectory(context.getCacheDir().toPath(),"es-map-authority-");
    try
    {
      var dir=root.resolve("journal").toFile();
      owner(()->{
        var journal=new app.organicmaps.sdk.settings.MapStorageAuthority(dir);
        assertNull(journal.read());
        long initial=journal.initialize("internal");
        long pending=journal.begin(initial,"removable");
        var reopened=new app.organicmaps.sdk.settings.MapStorageAuthority(dir);
        assertEquals("internal",reopened.read().active());
        assertEquals("removable",reopened.read().pending());
        try {reopened.commitVerified(initial,"internal","removable");fail("Stale commit");}
        catch(java.io.IOException expected) {}
        reopened.abort(pending);
        assertEquals("internal",journal.read().active());
        assertEquals("",journal.read().pending());
        pending=journal.begin(journal.read().version(),"removable");
        journal.commitVerified(pending,"internal","removable");
        assertEquals("removable",reopened.read().active());
        assertEquals("",reopened.read().pending());
        try {reopened.abort(pending);fail("Stale abort");}
        catch(java.io.IOException expected) {}
        // Real startup initialized a separate production authority.
        var live=app.organicmaps.sdk.settings.MapStorageAuthority.forContext(context).read();
        assertNotNull(live);
        assertEquals("",live.pending());
        assertEquals(app.organicmaps.sdk.util.StorageUtils.addTrailingSeparator(Framework.nativeGetWritableDir()),
            app.organicmaps.sdk.settings.StoragePathManager.findMapsStorage(context));
        return null;
      });
    }
    finally
    {
      try(var walk=java.nio.file.Files.walk(root))
      {
        for(var path:walk.sorted(java.util.Comparator.reverseOrder()).toList())
          java.nio.file.Files.delete(path);
      }
    }
  }

  @Test public void realMapDocumentImport() throws Exception
  {
    var instrumentation=InstrumentationRegistry.getInstrumentation();
    Context context=instrumentation.getTargetContext();
    var app=(MwmApplication)context.getApplicationContext();
    var loaded=new CountDownLatch(1);
    owner(()->{
      if(!app.initOrganicMaps(loaded::countDown)) loaded.countDown();
      return null;
    });
    assertTrue(loaded.await(60,TimeUnit.SECONDS));
    String region="Nauru";
    byte[] map;
    try(var input=instrumentation.getContext().getAssets().open("es-real-mwm/Nauru.mwm"))
    {map=input.readAllBytes();}
    assertEquals(635308,map.length);
    assertEquals("MnqsDwNp3aTpKNfsnCMXy6/75v4=",
        android.util.Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-1").digest(map),
            android.util.Base64.NO_WRAP));
    var installed=new java.util.ArrayList<String>();
    owner(()->{MapManager.nativeListWorkspaceInstalledMaps(installed);return null;});
    assertFalse(installed.contains(region));
    File file=File.createTempFile("es-ci-real-map-",".espack",context.getCacheDir());
    try
    {
      ArchiveDocumentFixture.writeMap(file,region,map);
      var uri=androidx.core.content.FileProvider.getUriForFile(context,context.getPackageName()+".provider",file);
      var summary=ResourceArchiveDocuments.inspect(context,uri,true,()->false);
      assertTrue(summary.payloadVerified());
      assertEquals(1,summary.resourceCount());
      assertEquals(map.length,summary.payloadBytes());
      long id;
      try(var descriptor=ResourceArchiveDocuments.openMapImportSource(context,uri))
      {
        id=owner(()->RegionalMapImports.start(descriptor,region,summary.manifestSha256(),0));
        assertTrue(id>0);
      }
      assertEquals(RegionalMapImports.State.SUCCEEDED,await(id).state());
      assertTrue(owner(()->RegionalMapImports.forget(id)));
      owner(()->{
        installed.clear();
        MapManager.nativeListWorkspaceInstalledMaps(installed);
        assertTrue(installed.contains(region));
        assertFalse(Framework.nativeMapStorageOperationBusy());
        return null;
      });
      var path=new File(owner(()->Framework.nativeGetWritableDir()),"261105/Nauru.mwm").toPath();
      assertArrayEquals(map,java.nio.file.Files.readAllBytes(path));
      verifyRealMapExport(context,region,map,uri);
      verifyMixedExport(context,region,map);
      verifyManagedDemExport(context);
      // A new-only task cannot replace the registered map.
      try(var descriptor=ResourceArchiveDocuments.openMapImportSource(context,uri))
      {
        // A registered destination is an admission error, not the
        // zero-ID busy/capacity result. FutureTask wraps the JNI IOException.
        try
        {
          owner(()->RegionalMapImports.start(descriptor,region,summary.manifestSha256(),0));
          fail("Registered destination must reject new-only import");
        }
        catch(java.util.concurrent.ExecutionException rejected)
        {
          assertTrue("Unexpected admission exception: "+rejected.getCause(),
              rejected.getCause() instanceof java.io.IOException);
          assertEquals("Regional map import admission failed",rejected.getCause().getMessage());
        }
      }
      assertArrayEquals(map,java.nio.file.Files.readAllBytes(path));
      owner(()->{
        installed.clear();
        MapManager.nativeListWorkspaceInstalledMaps(installed);
        assertEquals(1,java.util.Collections.frequency(installed,region));
        assertFalse(Framework.nativeMapStorageOperationBusy());
        return null;
      });
    }
    finally
    {
      if(file.exists() && !file.delete()) throw new java.io.IOException("Real map document cleanup");
      // The emulator is disposable; retain installed bytes for diagnostics.
    }
  }

  private static void verifyRealMapExport(Context context,String region,byte[] map,android.net.Uri occupied)
      throws Exception
  {
    var output=File.createTempFile("es-ci-export-",".espack",context.getCacheDir());
    var uri=androidx.core.content.FileProvider.getUriForFile(context,context.getPackageName()+".provider",output);
    var session=owner(()->app.organicmaps.sdk.downloader.RegionalMapExports.prepare(
        new String[]{region,"Tuvalu"}));
    assertNotNull(session);
    try
    {
      owner(()->{
        assertTrue(Framework.nativeMapStorageOperationBusy());
        assertFalse(Framework.nativeTryBeginMapStorageMove());
        assertNull(app.organicmaps.sdk.downloader.RegionalMapExports.prepare(new String[]{region}));
        return null;
      });
      // Exercise the same local catalogue leaf expansion and
      // deduplication used by the interactive regional picker.
      owner(()->{
        var leaves=new java.util.ArrayList<String>();
        assertTrue(app.organicmaps.sdk.downloader.MapManager.nativeListWorkspaceMapLeaves(region,leaves));
        assertEquals(java.util.List.of(region),leaves);
        var selected=new ArchiveRegionSelection();
        selected.set(leaves,true);
        selected.set(java.util.List.of(region,"Tuvalu"),true);
        assertArrayEquals(new String[]{region,"Tuvalu"},selected.snapshot());
        return null;
      });
      var review=owner(session::reviewMaps);
      assertTrue(review.canExport());
      assertEquals(map.length,review.payloadBytes());
      assertEquals(1L,review.missingMaps());
      assertNull(review.fine());
      assertNull(review.coarse());
      assertThrows(IllegalStateException.class,session::reviewMaps);
      var before=ResourceArchiveDocuments.inspect(context,occupied,true,()->false);
      try
      {
        ResourceArchiveDocuments.exportMaps(context,occupied,session,()->false);
        fail("Nonempty document must not be overwritten");
      }
      catch(java.io.IOException expected) {}
      assertEquals(before,ResourceArchiveDocuments.inspect(context,occupied,true,()->false));
      try
      {
        ResourceArchiveDocuments.exportMaps(context,uri,session,()->true);
        fail("Cancelled export");
      }
      catch(java.io.InterruptedIOException expected) {}
      assertEquals(0L,output.length());
      // The very first cancellation checkpoint is before provider open
      // and nativeWrite. The owner must still be unable to release.
      var checked=new java.util.concurrent.atomic.AtomicBoolean();
      var result=ResourceArchiveDocuments.exportMaps(context,uri,session,()->{
        if(checked.compareAndSet(false,true))
        {
          try
          {
            owner(()->{
              try {session.close();fail("Premature close released document lease");}
              catch(IllegalStateException expected) {}
              assertTrue(Framework.nativeMapStorageOperationBusy());
              return null;
            });
            try
            {
              ResourceArchiveDocuments.exportMaps(context,uri,session,()->false);
              fail("Concurrent document operation admitted");
            }
            catch(IllegalStateException expected) {}
          }
          catch(Exception error) {throw new AssertionError(error);}
        }
        return false;
      });
      assertTrue(checked.get());
      assertEquals(map.length,result.payloadBytes());
      assertEquals(java.util.List.of("Tuvalu"),result.missingMaps());
      var summary=ResourceArchiveDocuments.inspect(context,uri,true,()->false);
      assertEquals(result.manifestSha256(),summary.manifestSha256());
      assertEquals(1,summary.resourceCount());
      assertEquals(2,summary.regionCount());
      assertTrue(summary.payloadVerified());
      var regions=ResourceArchiveDocuments.regions(context,uri,summary.manifestSha256(),()->false);
      assertEquals(region,regions.get(0).id());
      assertEquals("Tuvalu",regions.get(1).id());
      var selection=ResourceArchiveDocuments.select(context,uri,summary.manifestSha256(),
          new int[]{0},true,false,false,()->false);
      assertEquals(map.length,selection.payloadBytes());
    }
    finally
    {
      try {owner(()->{session.close();return null;});}
      finally {if(!output.delete()) throw new java.io.IOException("Export document cleanup");}
    }
    assertFalse(owner(()->Framework.nativeMapStorageOperationBusy()));
  }

  private static void verifyMixedExport(Context context,String region,byte[] map) throws Exception
  {
    // Real Nauru MWM + synthetic native ESD4 for a known Latvia tile.
    // The test uses an isolated private root, not an official dataset.
    var root=java.nio.file.Files.createTempDirectory(context.getCacheDir().toPath(),"es-mixed-");
    try
    {
      var dem=java.nio.file.Files.createDirectory(root.resolve("dem")).toFile();
      var input=root.resolve("input.tif").toFile();
      var output=java.nio.file.Files.createFile(root.resolve("mixed.espack")).toFile();
      var store=CopernicusStore.create(dem,new CopernicusStore.Description(
          CopernicusDged.Product.GLO90,"mixed test","synthetic fixture",64L*1024*1024,
          CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.Encoding.UINT16_BLOCKS));
      var key=new TerrainTileKey(56,24);
      CopernicusTiffFixture.writeFixture(input,key,false,true,true,java.nio.ByteOrder.LITTLE_ENDIAN,false,0);
      assertTrue(store.importTile(key,input));
      var source=new app.organicmaps.sdk.downloader.RegionalMapExports.DemSource(
          dem.getCanonicalFile(),"Synthetic test only","Synthetic fixture");
      var uri=androidx.core.content.FileProvider.getUriForFile(context,context.getPackageName()+".provider",output);
      var session=owner(()->app.organicmaps.sdk.downloader.RegionalMapExports.prepareMixed(
          new String[]{region,"Latvia"},true));
      assertNotNull(session);
      try
      {
        assertThrows(IllegalStateException.class,()->session.exportDocument(context,uri,()->false));
        assertEquals(0L,output.length());
        assertThrows(java.io.InterruptedIOException.class,()->session.reviewDem(null,source,()->true));
        var review=session.reviewDem(null,source,()->false);
        assertTrue(review.canExport());
        owner(()->{
          assertThrows(IllegalStateException.class,session::reviewMaps);
          return null;
        });
        assertNull(review.fine());
        assertNotNull(review.coarse());
        assertEquals(map.length,review.mapBytes());
        assertEquals(1L,review.missingMaps());
        assertEquals(1L,review.coarse().records());
        assertTrue(review.coarse().missingPrimary()>0);
        // Mutate the inventory only between review and export. The
        // previous approval must not authorize even an unrelated new tile.
        var unrelated=new TerrainTileKey(0,0);
        CopernicusTiffFixture.writeFixture(input,unrelated,false,true,true,
            java.nio.ByteOrder.LITTLE_ENDIAN,false,0);
        assertTrue(store.importTile(unrelated,input));
        assertThrows(java.io.IOException.class,()->session.exportDocument(context,uri,()->false));
        assertEquals(0L,output.length());
        review=session.reviewDem(null,source,()->false);
        assertEquals(1L,review.coarse().records());
        var result=session.exportDocument(context,uri,()->false);
        assertEquals(review.payloadBytes(),result.payloadBytes());
        assertEquals(java.util.List.of("Latvia"),result.missingMaps());
        var summary=ResourceArchiveDocuments.inspect(context,uri,true,()->false);
        assertTrue(summary.payloadVerified());
        assertEquals(3,summary.resourceCount());
        assertEquals(result.manifestSha256(),summary.manifestSha256());
        var regions=ResourceArchiveDocuments.regions(context,uri,summary.manifestSha256(),()->false);
        assertEquals("Latvia",regions.get(0).id());
        assertEquals(region,regions.get(1).id());
        var selected=ResourceArchiveDocuments.select(context,uri,summary.manifestSha256(),
            new int[]{0,1},true,false,true,()->false);
        assertEquals(review.payloadBytes(),selected.payloadBytes());
      }
      finally {owner(()->{session.close();return null;});}
      assertFalse(owner(()->Framework.nativeMapStorageOperationBusy()));
    }
    finally
    {
      try(var walk=java.nio.file.Files.walk(root))
      {
        for(var path:walk.sorted(java.util.Comparator.reverseOrder()).toList())
          java.nio.file.Files.delete(path);
      }
    }
  }

  private static void verifyManagedDemExport(Context context) throws Exception
  {
    // Test-only provider identity in a disposable private catalog. Never
    // write synthetic elevations into the live official dataset.
    var root=java.nio.file.Files.createTempDirectory(context.getCacheDir().toPath(),"es-managed-export-");
    Context isolated=new android.content.ContextWrapper(context)
    {
      @Override public File getFilesDir() {return root.toFile();}
    };
    var catalogRoot=root.resolve("terrain-datasets");
    var provider=TerrainDownload.Provider.GLO90;
    var description=provider.description(64L*1024*1024);
    long revision=TerrainData.renderRevision();
    var session=owner(()->ManagedRegionalExport.prepare(new String[]{"Latvia"},false,false,true));
    assertNotNull(session);
    try
    {
      assertThrows(java.io.IOException.class,()->session.review(isolated,()->false));
      assertFalse(java.nio.file.Files.exists(catalogRoot));
      java.nio.file.Files.createDirectory(catalogRoot);
      var catalog=TerrainCatalog.production(catalogRoot.toFile());
      catalog.createCopernicus(provider.id(),description);
      var input=root.resolve("input.tif").toFile();
      var key=new TerrainTileKey(56,24);
      CopernicusTiffFixture.writeFixture(input,key,true,true,true,java.nio.ByteOrder.LITTLE_ENDIAN,false,0);
      assertTrue(catalog.importCopernicus(provider.id(),key,input));
      var output=java.nio.file.Files.createFile(root.resolve("dem.espack")).toFile();
      var uri=androidx.core.content.FileProvider.getUriForFile(context,context.getPackageName()+".provider",output);
      assertThrows(IllegalStateException.class,()->session.export(isolated,uri,()->false));
      var checks=new java.util.concurrent.atomic.AtomicInteger();
      var review=session.review(isolated,()->{
        if(checks.incrementAndGet()==2)
        {
          assertThrows(IllegalStateException.class,()->TerrainData.createCopernicus(isolated,"blocked",description));
          assertThrows(IllegalStateException.class,()->catalog.createCopernicus("blocked",description));
          try
          {
            owner(()->{
              assertThrows(IllegalStateException.class,session::close);
              assertTrue(Framework.nativeMapStorageOperationBusy());
              return null;
            });
          }
          catch(Exception error) {throw new AssertionError(error);}
        }
        return false;
      });
      assertTrue(checks.get()>=2);
      assertTrue(review.canExport());
      assertEquals(0L,review.mapBytes());
      assertEquals(0L,review.missingMaps());
      assertNull(review.fine());
      assertNotNull(review.coarse());
      assertEquals(1L,review.coarse().records());
      assertEquals(revision,TerrainData.renderRevision());
      assertFalse(java.nio.file.Files.exists(catalogRoot.resolve("blocked")));
      // An equally identified provider in another managed root must not
      // authorize native reads from the previously reviewed root.
      var otherRoot=java.nio.file.Files.createDirectory(root.resolve("other"));
      Context other=new android.content.ContextWrapper(context)
      {
        @Override public File getFilesDir() {return otherRoot.toFile();}
      };
      var otherCatalog=TerrainCatalog.production(java.nio.file.Files.createDirectory(
          otherRoot.resolve("terrain-datasets")).toFile());
      otherCatalog.createCopernicus(provider.id(),description);
      assertThrows(java.io.IOException.class,()->session.export(other,uri,()->false));
      assertEquals(0L,output.length());
      assertThrows(IllegalStateException.class,()->session.export(isolated,uri,()->false));
      review=session.review(isolated,()->false);
      // A cancelled write consumes the approval without opening output.
      assertThrows(java.io.InterruptedIOException.class,()->session.export(isolated,uri,()->true));
      assertEquals(0L,output.length());
      assertThrows(IllegalStateException.class,()->session.export(isolated,uri,()->false));
      review=session.review(isolated,()->false);
      var result=session.export(isolated,uri,()->false);
      assertEquals(review.payloadBytes(),result.payloadBytes());
      assertTrue(result.missingMaps().isEmpty());
      var summary=ResourceArchiveDocuments.inspect(context,uri,true,()->false);
      assertTrue(summary.payloadVerified());
      assertEquals(2,summary.resourceCount());
      assertEquals(result.manifestSha256(),summary.manifestSha256());
      assertEquals(revision,TerrainData.renderRevision());
      // Read reservations must be gone even while the owner still holds
      // the map capability; this is a different, isolated DEM dataset.
      TerrainData.createCopernicus(isolated,"after",description);
      assertTrue(java.nio.file.Files.isDirectory(catalogRoot.resolve("after")));
    }
    finally
    {
      try {owner(()->{session.close();return null;});}
      finally
      {
        try(var walk=java.nio.file.Files.walk(root))
        {
          for(var path:walk.sorted(java.util.Comparator.reverseOrder()).toList())
            java.nio.file.Files.delete(path);
        }
      }
    }
    assertFalse(owner(()->Framework.nativeMapStorageOperationBusy()));
  }

  @Test public void ownerLeaseAndRejectedDocumentTask() throws Exception
  {
    Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
    var app=(MwmApplication)context.getApplicationContext();
    var loaded=new CountDownLatch(1);
    owner(()->{
      if(!app.initOrganicMaps(loaded::countDown)) loaded.countDown();
      return null;
    });
    assertTrue("Framework map load timed out",loaded.await(60,TimeUnit.SECONDS));
    String region="Latvia",pin="0".repeat(64);
    assertTrue(owner(()->MapManager.nativeIsWorkspaceMapLeaf(region)));
    int before=owner(()->MapManager.nativeGetStatus(region));
    verifyNonDestructiveCopy(context);
    verifyMapAuthority(context);
    File file=File.createTempFile("es-ci-map-task-",".espack",context.getCacheDir());
    try
    {
      java.nio.file.Files.write(file.toPath(),new byte[]{1,2,3,4});
      var uri=androidx.core.content.FileProvider.getUriForFile(context,context.getPackageName()+".provider",file);
      try(var descriptor=ResourceArchiveDocuments.openMapImportSource(context,uri))
      {
        owner(()->{
          assertTrue(Framework.nativeTryBeginMapStorageMove());
          try
          {
            assertTrue(Framework.nativeMapStorageOperationBusy());
            assertFalse(Framework.nativeTryBeginMapStorageMove());
            assertEquals(0L,RegionalMapImports.start(descriptor,region,pin,0));
          }
          finally {Framework.nativeEndMapStorageMove();}
          assertFalse(Framework.nativeMapStorageOperationBusy());
          return null;
        });
      }
      long failed;
      try(var descriptor=ResourceArchiveDocuments.openMapImportSource(context,uri))
      {
        failed=owner(()->{
          long id=RegionalMapImports.start(descriptor,region,pin,0);
          assertTrue(id>0);
          assertTrue(Framework.nativeMapStorageOperationBusy());
          assertFalse(Framework.nativeTryBeginMapStorageMove());
          assertFalse(RegionalMapImports.forget(id));
          return id;
        });
      }
      assertEquals(RegionalMapImports.State.FAILED,await(failed).state());
      assertTrue(owner(()->RegionalMapImports.forget(failed)));
      long cancelled;
      try(var descriptor=ResourceArchiveDocuments.openMapImportSource(context,uri))
      {
        cancelled=owner(()->{
          long id=RegionalMapImports.start(descriptor,region,pin,0);
          assertTrue(id>0);
          assertTrue(RegionalMapImports.cancel(id));
          assertTrue(Framework.nativeMapStorageOperationBusy());
          assertFalse(Framework.nativeTryBeginMapStorageMove());
          return id;
        });
      }
      assertEquals(RegionalMapImports.State.CANCELLED,await(cancelled).state());
      owner(()->{
        assertTrue(RegionalMapImports.forget(cancelled));
        assertFalse(Framework.nativeMapStorageOperationBusy());
        assertEquals(before,MapManager.nativeGetStatus(region));
        assertTrue(Framework.nativeTryBeginMapStorageMove());
        Framework.nativeEndMapStorageMove();
        return null;
      });
    }
    finally
    {
      if(file.exists() && !file.delete()) throw new java.io.IOException("Map document fixture cleanup");
    }
  }
}
