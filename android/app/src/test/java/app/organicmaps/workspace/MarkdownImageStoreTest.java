package app.organicmaps.workspace;

import static org.junit.Assert.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class MarkdownImageStoreTest
{
  @Rule public TemporaryFolder directory = new TemporaryFolder();
  // Signature fixtures test storage only; Android validates decodability separately.
  private static byte[] png() { return new byte[]{(byte)137,80,78,71,13,10,26,10,1,2,3}; }
  private static byte[] jpg() { return new byte[]{(byte)255,(byte)216,(byte)255,1,2,3,4,5}; }

  @Test public void exactBytesDeduplicateAndSurviveReopen() throws Exception
  {
    File root = directory.getRoot();
    var store = new MarkdownImageStore(root);
    byte[] data = png();
    String path = store.put(data);
    assertEquals("attachments/"+WorkspaceRevision.sha256(data)+".png",path);
    assertEquals(path,store.put(data));
    assertEquals(1,new File(root,"attachments").list().length);
    assertArrayEquals(data,new MarkdownImageStore(root).read(path));
    String other = store.put(jpg());
    assertTrue(other.endsWith(".jpg"));
    assertArrayEquals(jpg(),store.read(other));
  }

  @Test public void corruptedExistingImageIsNeverOverwritten() throws Exception
  {
    File root = directory.getRoot();
    var store = new MarkdownImageStore(root);
    String path = store.put(png());
    File target = new File(root,path);
    Files.write(target.toPath(),jpg());
    try { store.read(path); fail(); } catch (IOException expected) {}
    try { store.put(png()); fail(); } catch (IOException expected) {}
    assertArrayEquals(jpg(),Files.readAllBytes(target.toPath()));
  }

  @Test public void rejectsUnknownFormatsSchemesAndTraversal() throws Exception
  {
    var store = new MarkdownImageStore(directory.getRoot());
    try { store.put(new byte[8]); fail(); } catch (IOException expected) {}
    for (String path : new String[]{"../secret.png","attachments/../secret.png","file:///secret.png",
        "content://other/image","https://example.com/image.png","attachments/"+ "a".repeat(64)+".svg"})
    {
      assertFalse(MarkdownImageStore.validReference(path));
      try { store.read(path); fail(); } catch (IOException expected) {}
    }
  }

  @Test public void rejectsOversizeBeforePublishing() throws Exception
  {
    File root = directory.getRoot();
    var store = new MarkdownImageStore(root);
    try { store.put(new byte[MarkdownImageStore.MAX_BYTES+1]); fail(); } catch (IOException expected) {}
    assertFalse(new File(root,"attachments").exists());
  }
}
