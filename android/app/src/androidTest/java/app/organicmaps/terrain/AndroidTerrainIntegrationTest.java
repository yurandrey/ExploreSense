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
 * ContentResolver and ART/JNI. Uses only synthetic offline data. */
@RunWith(AndroidJUnit4.class)
public final class AndroidTerrainIntegrationTest
{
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
      assertEquals(id,TerrainData.createCopernicus(context,id,description).id());
      assertTrue(TerrainData.importTile(context,id,TerrainCatalog.Format.DGED,key,Uri.fromFile(input)));
      TerrainData.select(context,id);
      assertEquals(id,TerrainData.selectedId(context));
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
