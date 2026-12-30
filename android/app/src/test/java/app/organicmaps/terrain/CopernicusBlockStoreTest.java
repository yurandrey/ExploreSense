package app.organicmaps.terrain;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteOrder;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class CopernicusBlockStoreTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static final CopernicusDged.Product PRODUCT=CopernicusDged.Product.GLO90;
  private static final CopernicusStore.Encoding BLOCKS=CopernicusStore.Encoding.UINT16_BLOCKS;
  private static final TerrainTileKey KEY=new TerrainTileKey(84,30);
  private static final long BUDGET=64L*1024*1024;

  private CopernicusStore.Description description(boolean cropped,long budget)
  {
    return new CopernicusStore.Description(PRODUCT,"fixture","fixture",budget,
        cropped?CopernicusStore.Layout.CROPPED_COG:CopernicusStore.Layout.CLOSED_DGED,BLOCKS);
  }

  private File tile(TerrainTileKey key,boolean cropped,ByteOrder order) throws IOException
  {
    return CopernicusCompressedTest.writeFixture(folder.newFile(),key,cropped,true,true,order,false,0);
  }

  private static double z(int row,int column)
  { return TerrainHeightCodec.decode(TerrainHeightCodec.encode(-100.125+row*.25+column*.5)); }

  private static TerrainSurface.Reading at(CopernicusTerrainSource s,double lat,double lon) throws IOException
  { return s.elevation(new TerrainGeometry.Point(lat,lon)); }

  @Test public void nativeManifestGoldenVector() throws IOException
  {
    File root=folder.newFolder();
    var description=new CopernicusStore.Description(PRODUCT,"2026"+(char)0+"\u00e9",
        "\u00a9 DEM \ud83d\uddfa",10000000L,CopernicusStore.Layout.CROPPED_COG,BLOCKS);
    CopernicusStore.create(root,description);
    byte[] expected=java.util.HexFormat.of().parseHex(
        "45534434000b43524f505045445f434f470005474c4f3930000832303236c080c3a9000745474d32303038"
        +"000dc2a92044454d20eda0bdedb7ba0000000000989680171c8cf6c34fabaa36d44159c03b84b91f81d9b1b8867d0a8aa169fa897c5bc8");
    assertArrayEquals(expected,java.nio.file.Files.readAllBytes(new File(root,"dataset.esd").toPath()));
    assertEquals(description,CopernicusStore.open(root).description());
  }

  @Test public void compressedImportReopenAndActualQuota() throws IOException
  {
    File root=folder.newFolder();
    var store=CopernicusStore.create(root,description(false,BUDGET));
    assertTrue(store.importTile(KEY,tile(KEY,false,ByteOrder.LITTLE_ENDIAN)));
    assertFalse(store.importTile(KEY,tile(KEY,false,ByteOrder.BIG_ENDIAN)));
    var reopened=CopernicusStore.open(root);
    assertEquals(description(false,BUDGET),reopened.description());
    File record=new File(root,"N84E030.estb");
    assertTrue(record.isFile());
    assertEquals(record.length(),reopened.coverage().recordBytes());
    assertTrue(record.length()<reopened.tileRecordBytes(KEY));
    assertTrue(record.length()<2L*1201*241);
    reopened.verifyAll();
    var plan=reopened.plan(new TerrainRegion(84.1,30.1,84.9,30.9));
    assertEquals(0,plan.missingRecordBytes());
    var source=reopened.source(65536);
    assertEquals(z(128,128),at(source,85-128.0/1200,30+128.0/240).heightMeters(),1e-8);
  }

  @Test public void cacheContainsOnlyRequestedBlocksAndCrossesBlockEdges() throws IOException
  {
    var store=CopernicusStore.create(folder.newFolder(),description(false,BUDGET));
    store.importTile(KEY,tile(KEY,false,ByteOrder.LITTLE_ENDIAN));
    var source=store.source(65536);
    assertEquals(z(0,0),at(source,85,30).heightMeters(),0);
    assertEquals(32768,source.cachedSampleBytes());
    double expected=(z(127,127)+z(127,128)+z(128,127)+z(128,128))/4;
    assertEquals(expected,at(source,85-127.5/1200,30+127.5/240).heightMeters(),1e-8);
    assertTrue(source.cachedSampleBytes()<=65536);
    assertTrue(source.cachedSampleBytes()>0);
    assertEquals(TerrainSurface.Status.NO_DATA,at(source,85,30+1.0/240).status());
    assertEquals(TerrainSurface.Status.NO_TILE,at(source,82.5,35).status());
    source.clearCache();assertEquals(0,source.cachedSampleBytes());
    var noCache=store.source(0);
    assertEquals(expected,at(noCache,85-127.5/1200,30+127.5/240).heightMeters(),1e-8);
    assertEquals(0,noCache.cachedSampleBytes());
  }

  @Test public void croppedSeamUsesQuantizedOwnersAtDifferentWidths() throws IOException
  {
    var store=CopernicusStore.create(folder.newFolder(),description(true,BUDGET));
    var north=new TerrainTileKey(85,30);
    store.importTile(north,tile(north,true,ByteOrder.LITTLE_ENDIAN));
    var source=store.source(65536);
    assertEquals(TerrainSurface.Status.NO_TILE,at(source,85+.5/1200,30.25).status());
    store.importTile(KEY,tile(KEY,true,ByteOrder.LITTLE_ENDIAN));
    assertEquals((z(1199,30)+z(0,60))/2,at(source,85+.5/1200,30.25).heightMeters(),1e-8);
    assertEquals(z(0,60),at(source,85,30.25).heightMeters(),1e-8);
    var contour=source.contours(north,1199,1200,29,30,10,100,()->false);
    assertEquals(1,contour.validCells());
    assertFalse(contour.segments().isEmpty());
    store.verifyAll();
  }

  @Test public void damagedUnrequestedBlockIsNotReadUntilNeeded() throws IOException
  {
    File root=folder.newFolder();
    var store=CopernicusStore.create(root,description(true,BUDGET));
    store.importTile(KEY,tile(KEY,true,ByteOrder.LITTLE_ENDIAN));
    File record=new File(root,"N84E030.estb");
    try(var out=new RandomAccessFile(record,"rw"))
    {
      long offset=out.length()-1;
      out.seek(offset);int value=out.readUnsignedByte();
      out.seek(offset);out.writeByte(value^1);
    }
    var source=store.source(32768);
    assertEquals(z(0,0),at(source,85,30).heightMeters(),0);
    assertThrows(IOException.class,()->at(source,85-1199.0/1200,30+239.0/240));
    assertThrows(IOException.class,store::verifyAll);
    assertThrows(IOException.class,()->store.importTile(KEY,tile(KEY,true,ByteOrder.LITTLE_ENDIAN)));
  }

  @Test public void differentDatasetBindingRejectedAndLegacyRemainsReadable() throws IOException
  {
    File root=folder.newFolder(),other=folder.newFolder(),legacyRoot=folder.newFolder();
    var store=CopernicusStore.create(root,description(false,BUDGET));
    store.importTile(KEY,tile(KEY,false,ByteOrder.LITTLE_ENDIAN));
    var different=CopernicusStore.create(other,new CopernicusStore.Description(PRODUCT,"other","fixture",
        BUDGET,CopernicusStore.Layout.CLOSED_DGED,BLOCKS));
    assertTrue(new File(root,"N84E030.estb").renameTo(new File(other,"N84E030.estb")));
    assertThrows(IOException.class,different::coverage);
    var legacy=CopernicusStore.create(legacyRoot,new CopernicusStore.Description(PRODUCT,"fixture",
        "fixture",BUDGET,CopernicusStore.Layout.CLOSED_DGED));
    legacy.importTile(KEY,tile(KEY,false,ByteOrder.LITTLE_ENDIAN));
    assertEquals(CopernicusStore.Encoding.FLOAT32,CopernicusStore.open(legacyRoot).description().encoding());
    assertEquals(-100.125,at(legacy.source(BUDGET),85,30).heightMeters(),0);
  }
}
