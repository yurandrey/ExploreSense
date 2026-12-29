package app.organicmaps.terrain;

import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.File;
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

  private static void createCop(Context context,String id) throws IOException
  {
    TerrainData.createCopernicus(context,id,new CopernicusStore.Description(
        CopernicusDged.Product.GLO90,"1","fixture",BUDGET));
  }

  @Test public void selectionSurvivesNewContextAndNeverFallsBack() throws Exception
  {
    File files=folder.newFolder(),cache=folder.newFolder();
    String suffix=java.util.UUID.randomUUID().toString();
    Context first=local(files,cache,suffix),second=local(files,cache,suffix);
    assertNull(TerrainData.selectedId(first));
    createCop(first,"cop");
    createCop(first,"other");
    assertNull(TerrainData.selectedId(first));
    TerrainData.select(first,"cop");
    assertEquals("cop",TerrainData.selectedId(second));
    assertEquals(TerrainGrid.Datum.EGM2008,TerrainData.calculate(second,0,TerrainSurface::info).datum());
    assertThrows(IOException.class,()->TerrainData.select(second,"absent"));
    assertEquals("cop",TerrainData.selectedId(first));
    File root=new File(files,"terrain-datasets");
    assertTrue(new File(root,"cop").renameTo(new File(root,"moved")));
    assertThrows(IOException.class,()->TerrainData.calculate(second,0,TerrainSurface::info));
    assertEquals("cop",TerrainData.inventory(second).selected());
    TerrainData.select(second,null);
    assertNull(TerrainData.selectedId(first));
  }

  @Test public void copernicusFileImportPreservesSelectionAndChecksTileOrigin() throws Exception
  {
    Context context=local(folder.newFolder(),folder.newFolder(),java.util.UUID.randomUUID().toString());
    createCop(context,"other");
    TerrainData.createCopernicus(context,"cop",new CopernicusStore.Description(
        CopernicusDged.Product.GLO90,"1","fixture",BUDGET,CopernicusStore.Layout.CLOSED_DGED,
        CopernicusStore.Encoding.UINT16_BLOCKS));
    TerrainData.select(context,"other");
    var key=new TerrainTileKey(60,30);
    File source=CopernicusDgedTest.fixture(folder.newFolder(),key,java.nio.ByteOrder.LITTLE_ENDIAN,false);
    assertThrows(IOException.class,()->TerrainData.importTile(context,"cop",TerrainCatalog.Format.DGED,
        new TerrainTileKey(60,31),Uri.fromFile(source)));
    assertTrue(TerrainData.importTile(context,"cop",TerrainCatalog.Format.DGED,key,Uri.fromFile(source)));
    assertFalse(TerrainData.importTile(context,"cop",TerrainCatalog.Format.DGED,key,Uri.fromFile(source)));
    assertEquals("other",TerrainData.selectedId(context));
    TerrainData.select(context,"cop");
    var value=TerrainData.calculate(context,0,s->s.elevation(new TerrainGeometry.Point(60.5,30.5)));
    assertTrue(value.available());
    assertEquals(199.875,value.heightMeters(),.101);
  }

  @Test public void oldHgtSelectionAndImportAreRejectedWithoutDataLoss() throws Exception
  {
    Context context=local(folder.newFolder(),folder.newFolder(),java.util.UUID.randomUUID().toString());
    File root=new File(context.getFilesDir(),"terrain-datasets");
    assertTrue(root.mkdir());
    var fixture=new TerrainCatalog(root);
    fixture.createHgt("hgt",description());
    fixture.importHgt("hgt",KEY.fileName(),new java.io.ByteArrayInputStream(new byte[2*1201*1201]));
    var prefs=context.getSharedPreferences("exploresense_terrain",Context.MODE_PRIVATE);
    assertTrue(prefs.edit().putString("selected_dataset","hgt").commit());
    assertThrows(IOException.class,()->TerrainData.calculate(context,0,TerrainSurface::info));
    assertThrows(IOException.class,()->TerrainData.select(context,"hgt"));
    File source=folder.newFile("tile.hgt");
    assertThrows(IOException.class,()->TerrainData.importTile(context,"hgt",TerrainCatalog.Format.COG,
        KEY,Uri.fromFile(source)));
    assertThrows(IOException.class,()->TerrainData.importTile(context,"hgt",TerrainCatalog.Format.HGT,
        KEY,Uri.fromFile(source)));
    assertEquals("hgt",TerrainData.selectedId(context));
    var old=TerrainData.inventory(context).entries().get(0).dataset();
    assertFalse(old.usableForTerrain());
    assertEquals(1,old.tiles());
    TerrainData.verify(context,"hgt");
    createCop(context,"cop");
    TerrainData.select(context,"cop");
    assertEquals(TerrainGrid.Datum.EGM2008,TerrainData.calculate(context,0,TerrainSurface::info).datum());
  }

  @Test public void callbackCannotClearPersistedSelection() throws Exception
  {
    Context context=local(folder.newFolder(),folder.newFolder(),java.util.UUID.randomUUID().toString());
    createCop(context,"cop");TerrainData.select(context,"cop");
    assertThrows(IOException.class,()->TerrainData.calculate(context,0,s->{
      assertThrows(IllegalStateException.class,()->TerrainData.select(context,null));
      throw new IOException("cancelled");
    }));
    assertEquals("cop",TerrainData.selectedId(context));
    TerrainData.select(context,null);
    assertNull(TerrainData.selectedId(context));
  }
  @Test public void mapDownloadPolicyPersistsIndependentlyOfActiveSource() throws Exception
  {
    File files=folder.newFolder(),cache=folder.newFolder();
    String suffix=java.util.UUID.randomUUID().toString();
    Context first=local(files,cache,suffix),second=local(files,cache,suffix);
    assertEquals(TerrainData.MapDownloadMode.OFF,TerrainData.mapDownloadMode(first));
    createCop(first,"cop");
    TerrainData.select(first,"cop");
    TerrainData.setMapDownloadMode(first,TerrainData.MapDownloadMode.GLO30);
    assertEquals(TerrainData.MapDownloadMode.GLO30,TerrainData.mapDownloadMode(second));
    assertEquals(TerrainDownload.Provider.GLO30,TerrainData.mapDownloadMode(second).provider());
    TerrainData.setMapDownloadMode(second,TerrainData.MapDownloadMode.GLO90);
    assertEquals(TerrainDownload.Provider.GLO90,TerrainData.mapDownloadMode(first).provider());
    TerrainData.setMapDownloadMode(second,TerrainData.MapDownloadMode.OFF);
    assertNull(TerrainData.mapDownloadMode(first).provider());
    assertEquals("cop",TerrainData.selectedId(first));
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
