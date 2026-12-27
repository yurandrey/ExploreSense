package app.organicmaps.workspace;

import static org.junit.Assert.*;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class MarkdownAttachmentArchiveTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static byte[] png(int value)
  {
    return new byte[]{(byte)137,80,78,71,13,10,26,10,(byte)value,2,3};
  }

  private File archive(String name,byte[] data) throws IOException
  {
    File file=folder.newFile();
    try(var zip=new ZipOutputStream(new FileOutputStream(file)))
    {
      zip.putNextEntry(new ZipEntry(name));
      zip.write(data);
      zip.closeEntry();
    }
    return file;
  }

  @Test public void actualImageNodesOnlyIncludingReferenceAndTableImages() throws Exception
  {
    String a=MarkdownImageStore.reference(png(1)),b=MarkdownImageStore.reference(png(2));
    String c=MarkdownImageStore.reference(png(3));
    String body="![]("+a+")\n\n[image]: "+b+"\n\n![alt][image]\n\n"+
        "| Image |\n| --- |\n| ![]("+a+") |\n\n"+
        "\u0060![]("+c+")\u0060\n\n\u0060\u0060\u0060md\n![]("+c+")\n\u0060\u0060\u0060\n\n"+
        "[not image]("+c+") ![](https://example.com/image.png) ![](../secret.png)";
    assertEquals(Set.of(a,b),MarkdownAttachmentArchive.references(List.of(body,body)));
  }

  @Test public void roundTripDeduplicatesAndExcludesUnreferencedBytes() throws Exception
  {
    var from=new MarkdownImageStore(folder.newFolder());
    File target=folder.newFolder();
    var to=new MarkdownImageStore(target);
    String a=from.put(png(1)),b=from.put(png(2)),orphan=from.put(png(3));
    Set<String> refs=Set.of(a,b);
    File file=folder.newFile();
    try(var zip=new ZipOutputStream(new FileOutputStream(file)))
    { MarkdownAttachmentArchive.write(zip,from,refs); }
    try(var zip=new ZipFile(file))
    {
      assertEquals(2,zip.size());
      assertNull(zip.getEntry(orphan));
      MarkdownAttachmentArchive.verify(zip,refs);
      MarkdownAttachmentArchive.install(zip,to,refs);
      MarkdownAttachmentArchive.install(zip,to,refs);
    }
    assertArrayEquals(png(1),to.read(a));
    assertArrayEquals(png(2),to.read(b));
    assertEquals(2,new File(target,"attachments").list().length);
  }

  @Test public void missingLocalImageFailsExport() throws Exception
  {
    var store=new MarkdownImageStore(folder.newFolder());
    try(var zip=new ZipOutputStream(new FileOutputStream(folder.newFile())))
    {
      try { MarkdownAttachmentArchive.write(zip,store,Set.of(MarkdownImageStore.reference(png(1)))); fail(); }
      catch(IOException expected) {}
    }
  }

  @Test public void alteredPayloadWithValidZipCrcIsRejectedBeforeInstall() throws Exception
  {
    String ref=MarkdownImageStore.reference(png(1));
    File root=folder.newFolder();
    var store=new MarkdownImageStore(root);
    try(var zip=new ZipFile(archive(ref,png(2))))
    {
      try { MarkdownAttachmentArchive.install(zip,store,Set.of(ref)); fail(); }
      catch(IOException expected) {}
    }
    assertFalse(new File(root,"attachments").exists());
  }

  @Test public void unexpectedMissingAndTraversalMembersAreRejected() throws Exception
  {
    String a=MarkdownImageStore.reference(png(1)),b=MarkdownImageStore.reference(png(2));
    try(var zip=new ZipFile(archive(a,png(1))))
    {
      for(var refs:List.of(Set.<String>of(),Set.of(a,b)))
        try { MarkdownAttachmentArchive.verify(zip,refs); fail(); }
        catch(IOException expected) {}
    }
    try(var zip=new ZipFile(archive("attachments/../outside.png",png(1))))
    {
      try { MarkdownAttachmentArchive.verify(zip,Set.of()); fail(); }
      catch(IOException expected) {}
    }
  }

  @Test public void corruptedExistingLocalImageIsNotOverwritten() throws Exception
  {
    File root=folder.newFolder();
    var store=new MarkdownImageStore(root);
    String ref=store.put(png(1));
    File existing=new File(root,ref);
    Files.write(existing.toPath(),png(2));
    try(var zip=new ZipFile(archive(ref,png(1))))
    {
      try { MarkdownAttachmentArchive.install(zip,store,Set.of(ref)); fail(); }
      catch(IOException expected) {}
    }
    assertArrayEquals(png(2),Files.readAllBytes(existing.toPath()));
  }

  @Test public void sourceAndAttachmentCountLimitsFailClosed() throws Exception
  {
    try { MarkdownAttachmentArchive.references(List.of("x".repeat(WorkspaceNote.MAX_CHARS+1))); fail(); }
    catch(IOException expected) {}
    StringBuilder body=new StringBuilder();
    for(int i=0;i<1025;i++)
      body.append("![](attachments/").append(String.format(java.util.Locale.ROOT,"%064x",i)).append(".png)\n");
    try { MarkdownAttachmentArchive.references(List.of(body.toString())); fail(); }
    catch(IOException expected) {}
  }
}
