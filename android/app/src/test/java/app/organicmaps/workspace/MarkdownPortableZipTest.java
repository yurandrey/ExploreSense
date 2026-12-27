package app.organicmaps.workspace;

import static org.junit.Assert.*;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class MarkdownPortableZipTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static final UUID A=new UUID(0,1),B=new UUID(0,2),C=new UUID(0,3);
  private static final byte[] FORMAT="ExploreSense-markdown-v1\n".getBytes(StandardCharsets.US_ASCII);
  private static byte[] png(int n)
  { return new byte[]{(byte)137,80,78,71,13,10,26,10,(byte)n,2,3}; }

  private File exported(List<WorkspaceNote> notes,List<String> dirs,MarkdownImageStore store) throws IOException
  {
    File file=folder.newFile();
    try(var zip=new ZipOutputStream(new FileOutputStream(file)))
    { MarkdownPortableZip.write(zip,notes,dirs,store); }
    return file;
  }

  private static byte[] read(ZipFile zip,String path) throws IOException
  {
    try(var in=zip.getInputStream(zip.getEntry(path))) { return in.readAllBytes(); }
  }

  private File crafted(Map<String,byte[]> members) throws IOException
  {
    File file=folder.newFile();
    try(var zip=new ZipOutputStream(new FileOutputStream(file)))
    {
      var all=new java.util.LinkedHashMap<String,byte[]>();
      all.put("format.txt",FORMAT); all.put("notes/",new byte[0]); all.putAll(members);
      for(var entry:all.entrySet())
      {
        zip.putNextEntry(new ZipEntry(entry.getKey()));
        zip.write(entry.getValue()); zip.closeEntry();
      }
    }
    return file;
  }

  private static String name(WorkspaceNote note) throws IOException
  { return "notes/"+(note.folder.isEmpty()?"":note.folder+"/")+WorkspaceMarkdownFile.filename(note); }

  @Test public void exportPreservesExactSourceAndPerFolderRelativeAttachments() throws Exception
  {
    var from=new MarkdownImageStore(folder.newFolder());
    var to=new MarkdownImageStore(folder.newFolder());
    String ref=from.put(png(1)),orphan=from.put(png(2));
    String body="# Маршрут\r\n![Карта]("+ref+")\r\n";
    var a=new WorkspaceNote(A,"","Root",body);
    var b=new WorkspaceNote(B,"Поход/Day","Camp",body);
    var c=new WorkspaceNote(C,"Поход/Day","Next",body);
    try(var zip=new ZipFile(exported(List.of(a,b,c),List.of("Поход","Поход/Day","Empty"),from)))
    {
      assertArrayEquals(body.getBytes(StandardCharsets.UTF_8),read(zip,name(a)));
      assertArrayEquals(body.getBytes(StandardCharsets.UTF_8),read(zip,name(b)));
      assertArrayEquals(png(1),read(zip,"notes/"+ref));
      assertArrayEquals(png(1),read(zip,"notes/Поход/Day/"+ref));
      assertNull(zip.getEntry("notes/"+orphan));
      assertNotNull(zip.getEntry("notes/Empty/"));
      var plan=MarkdownPortableZip.inspect(zip,"");
      assertEquals(2,plan.images().size());
      assertEquals(3,plan.notes().notes.size());
      for(var note:plan.notes().notes)
      {
        var original=List.of(a,b,c).stream().filter(n->n.id.equals(note.id)).findFirst().orElseThrow();
        assertArrayEquals(original.encode(),note.encode());
      }
      assertTrue(plan.notes().folders.contains("Empty"));
      MarkdownPortableZip.install(zip,plan,to);
      MarkdownPortableZip.install(zip,plan,to);
      assertArrayEquals(png(1),to.read(ref));
      assertNull(to.readIfPresent(orphan));
    }
  }

  @Test public void importDestinationDoesNotChangeSourceRelativeImageIdentity() throws Exception
  {
    var store=new MarkdownImageStore(folder.newFolder());
    String ref=store.put(png(1));
    var note=new WorkspaceNote(A,"Trip","Map","![]("+ref+")");
    try(var zip=new ZipFile(exported(List.of(note),List.of("Trip"),store)))
    {
      var plan=MarkdownPortableZip.inspect(zip,"Imported");
      assertEquals("Imported/Trip",plan.notes().notes.get(0).folder);
      assertEquals(note.id,plan.notes().notes.get(0).id);
      assertEquals(note.text,plan.notes().notes.get(0).text);
      assertEquals(Map.of("notes/Trip/"+ref,ref),plan.images());
    }
  }

  @Test public void missingOrCorruptImageAndUnexpectedMemberRejectBeforeInstall() throws Exception
  {
    String ref=MarkdownImageStore.reference(png(1));
    var note=new WorkspaceNote(A,"","Map","![]("+ref+")");
    byte[] body=note.text.getBytes(StandardCharsets.UTF_8);
    var store=new MarkdownImageStore(folder.newFolder());
    for(var members:List.of(Map.of(name(note),body),
        Map.of(name(note),body,"notes/"+ref,png(2)),
        Map.of(name(note),body,"notes/"+ref,png(1),"notes/other.txt",new byte[0])))
    {
      try(var zip=new ZipFile(crafted(members)))
      {
        try { MarkdownPortableZip.inspect(zip,""); fail(); }
        catch(IOException expected) {}
      }
    }
    assertNull(store.readIfPresent(ref));
    try { exported(List.of(note),List.of(),store); fail(); }
    catch(IOException expected) {}
  }

  @Test public void traversalCaseAliasesAndFileDirectoryCollisionsAreRejected() throws Exception
  {
    var note=new WorkspaceNote(A,"","Map","body");
    for(var members:List.of(
        Map.of("notes/../outside.md",new byte[0]),
        Map.of("notes/Trip/",new byte[0],"notes/trip/",new byte[0]),
        Map.of(name(note),new byte[0],name(note)+"/nested/",new byte[0]),
        Map.of("notes/a.md",new byte[0])))
    {
      try(var zip=new ZipFile(crafted(members)))
      {
        try { MarkdownPortableZip.inspect(zip,""); fail(); }
        catch(IOException expected) {}
      }
    }
  }

  @Test public void changedPackageCannotInstallImagesAfterReview() throws Exception
  {
    var store=new MarkdownImageStore(folder.newFolder());
    String ref=store.put(png(1));
    var a=new WorkspaceNote(A,"","Map","![]("+ref+")");
    var b=new WorkspaceNote(A,"","Map","changed\n![]("+ref+")");
    var target=new MarkdownImageStore(folder.newFolder());
    MarkdownPortableZip.Plan plan;
    try(var zip=new ZipFile(exported(List.of(a),List.of(),store)))
    { plan=MarkdownPortableZip.inspect(zip,""); }
    try(var zip=new ZipFile(exported(List.of(b),List.of(),store)))
    {
      try { MarkdownPortableZip.install(zip,plan,target); fail(); }
      catch(IOException expected) {}
    }
    assertNull(target.readIfPresent(ref));
  }

  @Test public void emptyFoldersAndExistingAttachmentNamedFolderRemainLogicalFolders() throws Exception
  {
    var store=new MarkdownImageStore(folder.newFolder());
    String ref=store.put(png(1));
    var a=new WorkspaceNote(A,"","Map","![]("+ref+")");
    var b=new WorkspaceNote(B,"attachments","Notes","ordinary");
    try(var zip=new ZipFile(exported(List.of(a,b),List.of("attachments","Empty"),store)))
    {
      var plan=MarkdownPortableZip.inspect(zip,"");
      assertEquals(List.of("Empty","attachments"),plan.notes().folders);
      assertEquals(2,plan.notes().notes.size());
      assertEquals(1,plan.images().size());
    }
    try(var zip=new ZipFile(exported(List.of(),List.of("Empty"),store)))
    {
      var plan=MarkdownPortableZip.inspect(zip,"");
      assertTrue(plan.notes().notes.isEmpty());
      assertEquals(List.of("Empty"),plan.notes().folders);
    }
  }
}
