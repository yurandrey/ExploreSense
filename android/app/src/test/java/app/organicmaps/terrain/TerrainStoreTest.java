package app.organicmaps.terrain;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class TerrainStoreTest
{
  private static final int SIDE=1201, BYTES=2*SIDE*SIDE;
  private static final TerrainTileKey KEY=new TerrainTileKey(47,38);
  private static final String NAME=KEY.fileName();
  @Rule public TemporaryFolder folder=new TemporaryFolder();

  private static TerrainStore.Description description(String release,long budget)
  {
    return new TerrainStore.Description(new HgtTerrainSource.Metadata(
        "synthetic",release,TerrainGrid.Datum.EGM96,SIDE),"Synthetic test fixture",budget);
  }

  private static TerrainStore.Description description()
  { return description("1",4L*(BYTES+1000)); }

  private static byte[] heights(short value)
  {
    byte[] data=new byte[BYTES];
    for(int i=0;i<data.length;i+=2)
    {
      data[i]=(byte)(value>>>8);
      data[i+1]=(byte)value;
    }
    return data;
  }

  private static boolean put(TerrainStore store,String name,short value) throws IOException
  { return store.importTile(name,new ByteArrayInputStream(heights(value))); }

  private static File record(File root,String name)
  { return new File(root,name+".est"); }

  @Test public void persistedMetadataCoverageAndReadback() throws IOException
  {
    File root=folder.newFolder();
    var store=TerrainStore.create(root,description());
    assertEquals(0,store.coverage().recordBytes());
    assertTrue(put(store,"n47e038.HGT",(short)-23));
    assertTrue(put(store,"N46E037.hgt",(short)0));
    var reopened=TerrainStore.open(root);
    assertEquals(description(),reopened.description());
    assertEquals(List.of(new TerrainTileKey(46,37),KEY),reopened.coverage().tiles());
    assertEquals(2L*(BYTES+76),reopened.coverage().recordBytes());
    reopened.verifyAll();
    var source=reopened.source(3L*BYTES);
    var sample=source.sample(47.5,38.5);
    assertEquals(-23,sample.heightMeters(),0);
    assertEquals(description().metadata(),sample.metadata());
    assertEquals(0,source.sample(46.5,37.5).heightMeters(),0);
    assertEquals(HgtTerrainSource.Status.NO_TILE,source.sample(60,40).status());
  }

  @Test public void duplicateIsIdempotentAndConflictPreservesRecord() throws IOException
  {
    File root=folder.newFolder();
    var store=TerrainStore.create(root,description());
    assertTrue(put(store,NAME,(short)123));
    long length=record(root,NAME).length();
    assertFalse(put(store,NAME,(short)123));
    assertThrows(IOException.class,()->put(store,NAME,(short)124));
    assertEquals(length,record(root,NAME).length());
    assertEquals(123,store.source(0).sample(47.5,38.5).heightMeters(),0);
    assertEquals(1,store.coverage().tiles().size());
    assertEquals(0,store.coverage().interruptedImports());
  }

  @Test public void budgetRejectsNewTileButAllowsIdenticalImport() throws IOException
  {
    var store=TerrainStore.create(folder.newFolder(),description("1",BYTES+1000L));
    assertTrue(put(store,NAME,(short)5));
    assertFalse(put(store,NAME,(short)5));
    assertThrows(IOException.class,()->put(store,"N48E038.hgt",(short)6));
    assertEquals(List.of(KEY),store.coverage().tiles());
  }

  @Test public void shortTrailingAndFailedInputNeverPublish() throws IOException
  {
    var store=TerrainStore.create(folder.newFolder(),description());
    assertThrows(IOException.class,()->store.importTile(NAME,new ByteArrayInputStream(new byte[BYTES-1])));
    assertThrows(IOException.class,()->store.importTile(NAME,new ByteArrayInputStream(new byte[BYTES+1])));
    InputStream failed=new InputStream()
    {
      int remaining=40000;
      @Override public int read() throws IOException
      {
        if(remaining--<=0) throw new IOException("simulated source failure");
        return 0;
      }
    };
    assertThrows(IOException.class,()->store.importTile(NAME,failed));
    assertTrue(store.coverage().tiles().isEmpty());
    assertEquals(0,store.coverage().interruptedImports());
    assertTrue(put(store,NAME,(short)1));
  }

  @Test public void corruptedPayloadIsNotAValidHeightOrMissingTile() throws IOException
  {
    File root=folder.newFolder();
    var store=TerrainStore.create(root,description());
    put(store,NAME,(short)17);
    try(var file=new RandomAccessFile(record(root,NAME),"rw"))
    {
      file.seek(file.length()-1);
      file.writeByte(18);
    }
    assertEquals(List.of(KEY),store.coverage().tiles()); // inventory is not payload verification
    assertThrows(IOException.class,store::verifyAll);
    assertThrows(IOException.class,()->store.source(0).sample(47.5,38.5));
    assertThrows(IOException.class,()->put(store,NAME,(short)17));
  }

  @Test public void manifestAndTileIdentityAreBound() throws IOException
  {
    File root=folder.newFolder(), other=folder.newFolder();
    var store=TerrainStore.create(root,description());
    var second=TerrainStore.create(other,description("2",4L*(BYTES+1000)));
    put(store,NAME,(short)17);
    assertTrue(record(root,NAME).renameTo(record(other,NAME)));
    assertThrows(IOException.class,second::coverage);
    assertThrows(IOException.class,()->second.source(0).sample(47.5,38.5));
    try(var file=new RandomAccessFile(new File(root,"dataset.esd"),"rw"))
    {
      file.seek(0);
      file.writeByte(0);
    }
    assertThrows(IOException.class,()->TerrainStore.open(root));
    assertThrows(IOException.class,store::coverage);
  }

  @Test public void interruptedStageIsVisibleButNeverQueriedOrAutomaticallyRemoved() throws IOException
  {
    File root=folder.newFolder();
    var store=TerrainStore.create(root,description());
    put(store,NAME,(short)2);
    File interrupted=new File(root,".tile-interrupted.tmp");
    try(var out=new FileOutputStream(interrupted)) { out.write(1); }
    assertEquals(1,TerrainStore.open(root).coverage().interruptedImports());
    assertEquals(2,store.source(0).sample(47.5,38.5).heightMeters(),0);
    assertThrows(IOException.class,()->put(store,"N48E038.hgt",(short)3));
    assertTrue(interrupted.exists());
    assertEquals(1,store.discardInterruptedImports());
    assertFalse(interrupted.exists());
    assertTrue(record(root,NAME).exists());
    assertTrue(put(store,"N48E038.hgt",(short)3));
  }

  @Test public void existingUnknownDirectoryIsNeverInitialized() throws IOException
  {
    File root=folder.newFolder();
    File unrelated=new File(root,"keep.txt");
    try(var out=new FileOutputStream(unrelated)) { out.write(42); }
    assertThrows(IOException.class,()->TerrainStore.create(root,description()));
    assertTrue(unrelated.isFile());
    assertThrows(IOException.class,()->TerrainStore.open(root));
    assertThrows(IllegalArgumentException.class,()->new TerrainStore.Description(
        new HgtTerrainSource.Metadata("unknown","1",TerrainGrid.Datum.UNKNOWN,SIDE),
        "test",4L*BYTES));
  }

  @Test public void managedSharedEdgeKeepsCacheAndNewPrimaryTakesPrecedence() throws IOException
  {
    var store=TerrainStore.create(folder.newFolder(),description());
    put(store,"N47E037.hgt",(short)11);
    var source=store.source(BYTES);
    assertEquals(11,source.sample(47.5,38).heightMeters(),0);
    assertEquals(1,source.cachedTiles());
    assertEquals(HgtTerrainSource.Status.NO_TILE,source.sample(60,40).status());
    assertEquals(1,source.cachedTiles());
    put(store,NAME,TerrainGrid.NO_DATA);
    assertEquals(HgtTerrainSource.Status.NO_DATA,source.sample(47.5,38).status());
    assertEquals(1,source.cachedTiles());
  }
}
