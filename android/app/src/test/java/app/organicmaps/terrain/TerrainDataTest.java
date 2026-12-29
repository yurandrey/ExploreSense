package app.organicmaps.terrain;

import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest=Config.NONE,application=Application.class,sdk=28)
public final class TerrainDataTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static final long BUDGET=64L*1024*1024;
  private static final TerrainTileKey KEY=new TerrainTileKey(47,38);

  private Context local(File files,File cache,String suffix)
  {
    return new ContextWrapper(RuntimeEnvironment.getApplication())
    {
      @Override public File getFilesDir() { return files; }
      @Override public File getCacheDir() { return cache; }
      @Override public SharedPreferences getSharedPreferences(String name,int mode)
      { return super.getSharedPreferences(name+suffix,mode); }
    };
  }

  private static TerrainStore.Description description()
  {
    return new TerrainStore.Description(new HgtTerrainSource.Metadata(
        "HGT fixture","1",TerrainGrid.Datum.EGM96,1201),"fixture",BUDGET);
  }

  @Test public void selectionSurvivesNewContextAndNeverFallsBack() throws Exception
  {
    File files=folder.newFolder(),cache=folder.newFolder();
    String suffix=java.util.UUID.randomUUID().toString();
    Context first=local(files,cache,suffix),second=local(files,cache,suffix);
    assertNull(TerrainData.selectedId(first));
    TerrainData.createHgt(first,"hgt",description());
    TerrainData.createCopernicus(first,"cop",new CopernicusStore.Description(
        CopernicusDged.Product.GLO90,"1","fixture",BUDGET));
    assertNull(TerrainData.selectedId(first));
    TerrainData.select(first,"hgt");
    assertEquals("hgt",TerrainData.selectedId(second));
    assertEquals(TerrainGrid.Datum.EGM96,TerrainData.calculate(second,0,TerrainSurface::info).datum());
    assertThrows(IOException.class,()->TerrainData.select(second,"absent"));
    assertEquals("hgt",TerrainData.selectedId(first));
    File root=new File(files,"terrain-datasets");
    assertTrue(new File(root,"hgt").renameTo(new File(root,"moved")));
    assertThrows(IOException.class,()->TerrainData.calculate(second,0,TerrainSurface::info));
    assertEquals("hgt",TerrainData.inventory(second).selected());
    TerrainData.select(second,null);
    assertNull(TerrainData.selectedId(first));
  }

  @Test public void explicitFileImportDoesNotChangeSelection() throws Exception
  {
    Context context=local(folder.newFolder(),folder.newFolder(),java.util.UUID.randomUUID().toString());
    TerrainData.createHgt(context,"hgt",description());
    File source=folder.newFile("tile.hgt");
    try(var out=new FileOutputStream(source)) { out.write(new byte[2*1201*1201]); }
    assertThrows(IOException.class,()->TerrainData.importTile(context,"hgt",TerrainCatalog.Format.COG,
        KEY,Uri.fromFile(source)));
    assertTrue(TerrainData.importTile(context,"hgt",TerrainCatalog.Format.HGT,KEY,Uri.fromFile(source)));
    assertNull(TerrainData.selectedId(context));
    TerrainData.select(context,"hgt");
    assertTrue(TerrainData.calculate(context,0,s->s.elevation(new TerrainGeometry.Point(47.5,38.5))).available());
    assertEquals(1,TerrainData.inventory(context).entries().get(0).dataset().tiles());
  }

  @Test public void callbackCannotClearPersistedSelection() throws Exception
  {
    Context context=local(folder.newFolder(),folder.newFolder(),java.util.UUID.randomUUID().toString());
    TerrainData.createHgt(context,"hgt",description());TerrainData.select(context,"hgt");
    assertThrows(IOException.class,()->TerrainData.calculate(context,0,s->{
      assertThrows(IllegalStateException.class,()->TerrainData.select(context,null));
      throw new IOException("cancelled");
    }));
    assertEquals("hgt",TerrainData.selectedId(context));
    TerrainData.select(context,null);
    assertNull(TerrainData.selectedId(context));
  }
  @Test public void mapDownloadPolicyPersistsIndependentlyOfActiveSource() throws Exception
  {
    File files=folder.newFolder(),cache=folder.newFolder();
    String suffix=java.util.UUID.randomUUID().toString();
    Context first=local(files,cache,suffix),second=local(files,cache,suffix);
    assertEquals(TerrainData.MapDownloadMode.OFF,TerrainData.mapDownloadMode(first));
    TerrainData.createHgt(first,"hgt",description());
    TerrainData.select(first,"hgt");
    TerrainData.setMapDownloadMode(first,TerrainData.MapDownloadMode.GLO30);
    assertEquals(TerrainData.MapDownloadMode.GLO30,TerrainData.mapDownloadMode(second));
    assertEquals(TerrainDownload.Provider.GLO30,TerrainData.mapDownloadMode(second).provider());
    TerrainData.setMapDownloadMode(second,TerrainData.MapDownloadMode.GLO90);
    assertEquals(TerrainDownload.Provider.GLO90,TerrainData.mapDownloadMode(first).provider());
    TerrainData.setMapDownloadMode(second,TerrainData.MapDownloadMode.OFF);
    assertNull(TerrainData.mapDownloadMode(first).provider());
    assertEquals("hgt",TerrainData.selectedId(first));
    assertEquals(1,TerrainData.inventory(first).entries().size());
  }

  @Test public void unknownMapPolicyFailsClosedWithoutChangingData() throws Exception
  {
    Context context=local(folder.newFolder(),folder.newFolder(),java.util.UUID.randomUUID().toString());
    var prefs=context.getSharedPreferences("exploresense_terrain",Context.MODE_PRIVATE);
    assertTrue(prefs.edit().putString("map_download_mode","unknown").commit());
    assertEquals(TerrainData.MapDownloadMode.OFF,TerrainData.mapDownloadMode(context));
    assertTrue(prefs.edit().putInt("map_download_mode",123).commit());
    assertEquals(TerrainData.MapDownloadMode.OFF,TerrainData.mapDownloadMode(context));
    assertThrows(IllegalArgumentException.class,()->TerrainData.setMapDownloadMode(context,null));
    assertTrue(TerrainData.inventory(context).entries().isEmpty());
  }

}
