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

/** Real Android Framework owner and FileProvider transport. The invalid
 * document must never install a map. Valid MWM integration is separate. */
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
