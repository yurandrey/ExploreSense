package app.organicmaps.terrain;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class CopernicusStoreTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static final TerrainTileKey KEY=new TerrainTileKey(60,30);
  private static final CopernicusDged.Product PRODUCT=CopernicusDged.Product.GLO90;
  private static final long BYTES=4L*1201*601+76;

  private static CopernicusStore.Description description(long budget)
  { return new CopernicusStore.Description(PRODUCT,"synthetic","fixture",budget); }
  private File fixture(TerrainTileKey key,ByteOrder order,boolean missing) throws IOException
  { return CopernicusDgedTest.fixture(folder.newFolder(),key,order,missing); }
  private static File record(File root)
  { return new File(root,"N60E030.estf"); }

  @Test public void floatPrecisionAndMetadataSurviveReopen() throws IOException
  {
    File root=folder.newFolder();
    var store=CopernicusStore.create(root,description(4*BYTES));
    assertTrue(store.importTile(KEY,fixture(KEY,ByteOrder.LITTLE_ENDIAN,true)));
    var reopened=CopernicusStore.open(root);
    assertEquals(store.description(),reopened.description());
    assertEquals(List.of(KEY),reopened.coverage().tiles());
    assertEquals(BYTES,reopened.coverage().recordBytes());
    reopened.verifyAll();
    var source=reopened.source(BYTES);
    assertEquals(TerrainGrid.Datum.EGM2008,source.info().datum());
    assertEquals("fixture",source.info().attribution());
    assertEquals(-100.125,source.elevation(new TerrainGeometry.Point(61,30)).heightMeters(),0);
    assertEquals(199.875,source.elevation(new TerrainGeometry.Point(60.5,30.5)).heightMeters(),1e-8);
    assertEquals(TerrainSurface.Status.NO_DATA,
        source.elevation(new TerrainGeometry.Point(60,31)).status());
    assertEquals(TerrainSurface.Status.NO_TILE,
        source.elevation(new TerrainGeometry.Point(60.5,32)).status());
  }

  @Test public void normalizedSamplesAreIdempotentAcrossEndianOrders() throws IOException
  {
    var store=CopernicusStore.create(folder.newFolder(),description(2*BYTES));
    assertTrue(store.importTile(KEY,fixture(KEY,ByteOrder.LITTLE_ENDIAN,true)));
    assertFalse(store.importTile(KEY,fixture(KEY,ByteOrder.BIG_ENDIAN,true)));
    assertThrows(IOException.class,()->store.importTile(KEY,fixture(KEY,ByteOrder.BIG_ENDIAN,false)));
    assertEquals(1,store.coverage().tiles().size());
    assertEquals(TerrainSurface.Status.NO_DATA,
        store.source(0).elevation(new TerrainGeometry.Point(60,31)).status());
  }

  @Test public void variableRegionQuotaUsesNativeWidths() throws IOException
  {
    var store=CopernicusStore.create(folder.newFolder(),description(BYTES));
    var other=new TerrainTileKey(59,30);
    assertEquals(4L*1201*801+76,store.tileRecordBytes(other));
    assertTrue(store.importTile(KEY,fixture(KEY,ByteOrder.LITTLE_ENDIAN,false)));
    var plan=store.plan(new TerrainRegion(59,30,61,31));
    assertEquals(List.of(KEY),plan.installed());
    assertEquals(List.of(other),plan.missing());
    assertEquals(store.tileRecordBytes(other),plan.missingRecordBytes());
    assertFalse(plan.fitsBudget());
    assertThrows(IOException.class,()->store.importTile(other,fixture(other,ByteOrder.LITTLE_ENDIAN,false)));
    assertEquals(BYTES,store.coverage().recordBytes());
  }

  @Test public void payloadCorruptionAndWrongDatasetAreNotMissingTerrain() throws IOException
  {
    File root=folder.newFolder(),other=folder.newFolder();
    var store=CopernicusStore.create(root,description(2*BYTES));
    store.importTile(KEY,fixture(KEY,ByteOrder.LITTLE_ENDIAN,false));
    try(var out=new RandomAccessFile(record(root),"rw"))
    { out.seek(out.length()-1);out.writeByte(99); }
    assertThrows(IOException.class,store::verifyAll);
    assertThrows(IOException.class,()->store.source(0).elevation(new TerrainGeometry.Point(60.5,30.5)));
    var second=CopernicusStore.create(other,new CopernicusStore.Description(PRODUCT,"2","fixture",2*BYTES));
    assertTrue(record(root).renameTo(record(other)));
    assertThrows(IOException.class,second::coverage);
  }

  @Test public void invalidRegistrationAndInterruptedStagesNeverPublish() throws IOException
  {
    File root=folder.newFolder();
    var store=CopernicusStore.create(root,description(3*BYTES));
    File input=fixture(KEY,ByteOrder.LITTLE_ENDIAN,false);
    assertThrows(IOException.class,()->store.importTile(new TerrainTileKey(60,31),input));
    assertTrue(store.coverage().tiles().isEmpty());
    File interrupted=new File(root,".tile-interrupted.tmp");
    assertTrue(interrupted.createNewFile());
    assertEquals(1,store.coverage().interruptedImports());
    assertThrows(IOException.class,()->store.importTile(KEY,input));
    assertEquals(1,store.discardInterruptedImports());
    assertTrue(store.importTile(KEY,input));
    assertTrue(record(root).isFile());
  }

  @Test public void managedCacheRetainsNeighborWhenPrimaryMissing() throws IOException
  {
    var store=CopernicusStore.create(folder.newFolder(),description(3*BYTES));
    var west=new TerrainTileKey(60,29);
    store.importTile(west,fixture(west,ByteOrder.LITTLE_ENDIAN,false));
    var source=store.source(BYTES);
    assertTrue(source.elevation(new TerrainGeometry.Point(60.5,30)).available());
    assertEquals(BYTES-76,source.cachedSampleBytes());
    assertEquals(TerrainSurface.Status.NO_TILE,
        source.elevation(new TerrainGeometry.Point(62,34)).status());
    assertEquals(BYTES-76,source.cachedSampleBytes());
  }
}
