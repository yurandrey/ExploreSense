package app.organicmaps.workspace;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Image;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;

/** Portable backup members for actual canonical image references in saved Markdown.
 * The caller supplies the exact archived note snapshot, not a second catalog read.
 * Unreferenced local files, URLs and arbitrary filesystem paths are never exported. */
public final class MarkdownAttachmentArchive
{
  private MarkdownAttachmentArchive() {}
  private static final long MAX_TOTAL=128L*1024*1024;
  private static final int MAX_FILES=1024;
  private static final long MAX_SOURCE=16L*1024*1024;

  public static Set<String> references(List<String> bodies) throws IOException
  {
    if(bodies.size()>10000) throw new IOException("Note count limit");
    var parser=Parser.builder().extensions(
        List.of(TablesExtension.create(),StrikethroughExtension.create())).build();
    Set<String> refs=new TreeSet<>();
    long chars=0;
    try
    {
      for(String body:bodies)
      {
        if(body==null || body.length()>WorkspaceNote.MAX_CHARS || body.length()>MAX_SOURCE-chars)
          throw new IOException("Attachment reference scan limit");
        chars+=body.length();
        for(Node node=parser.parse(body);node!=null;)
        {
          if(node instanceof Image image && MarkdownImageStore.validReference(image.getDestination()))
          {
            refs.add(image.getDestination());
            if(refs.size()>MAX_FILES) throw new IOException("Attachment count limit");
          }
          if(node.getFirstChild()!=null) node=node.getFirstChild();
          else
          {
            while(node!=null && node.getNext()==null) node=node.getParent();
            if(node!=null) node=node.getNext();
          }
        }
      }
    }
    catch(RuntimeException | StackOverflowError ex)
    { throw new IOException("Cannot scan note attachment references",ex); }
    return java.util.Collections.unmodifiableSet(refs);
  }

  private static void validateNames(Set<String> names) throws IOException
  {
    if(names.size()>MAX_FILES) throw new IOException("Attachment count limit");
    for(String name:names)
      if(!MarkdownImageStore.validReference(name)) throw new IOException("Invalid attachment member");
  }

  /** Writes only referenced bytes, and fails if a referenced image is missing
   * or corrupt. The outer export deletes its unpublished staging ZIP on failure. */
  public static void write(ZipOutputStream zip,MarkdownImageStore store,Set<String> refs) throws IOException
  {
    validateNames(refs);
    long total=0;
    for(String name:new TreeSet<>(refs))
    {
      byte[] data=store.read(name);
      if(data.length>MAX_TOTAL-total) throw new IOException("Attachment total size limit");
      total+=data.length;
      zip.putNextEntry(new ZipEntry(name));
      zip.write(data);
      zip.closeEntry();
    }
  }

  private static byte[] read(ZipFile zip,ZipEntry entry,long remaining) throws IOException
  {
    if(entry==null || entry.isDirectory() || entry.getSize()<0 || entry.getCrc()<0 ||
        entry.getSize()>Math.min(remaining,MarkdownImageStore.MAX_BYTES))
      throw new IOException("Invalid attachment ZIP member");
    CRC32 crc=new CRC32();
    ByteArrayOutputStream out=new ByteArrayOutputStream();
    try(InputStream in=zip.getInputStream(entry))
    {
      byte[] buffer=new byte[8192];
      int n;
      while((n=in.read(buffer))!=-1)
      {
        if(n>entry.getSize()-out.size()) throw new IOException("Attachment ZIP size mismatch");
        out.write(buffer,0,n);
        crc.update(buffer,0,n);
      }
    }
    if(out.size()!=entry.getSize() || crc.getValue()!=entry.getCrc())
      throw new IOException("Attachment ZIP checksum mismatch");
    byte[] data=out.toByteArray();
    if(!entry.getName().equals(MarkdownImageStore.reference(data)))
      throw new IOException("Attachment content identity mismatch");
    return data;
  }

  /** Validate all members before publishing any attachment. Never extract paths. */
  public static void verify(ZipFile zip,Set<String> refs) throws IOException
  {
    validateNames(refs);
    Set<String> actual=new HashSet<>();
    var entries=zip.entries();
    while(entries.hasMoreElements())
    {
      ZipEntry entry=entries.nextElement();
      String name=entry.getName();
      if(!name.startsWith("attachments/")) continue;
      if(entry.isDirectory() || !MarkdownImageStore.validReference(name) ||
          !actual.add(name) || actual.size()>MAX_FILES)
        throw new IOException("Invalid or duplicate attachment member");
    }
    if(!actual.equals(refs)) throw new IOException("Archive attachment inventory mismatch");
    long total=0;
    for(String name:new TreeSet<>(refs))
      total+=read(zip,zip.getEntry(name),MAX_TOTAL-total).length;
  }

  /** Immutable additions only. If storage fails mid-install, verified
   * unreferenced bytes may remain; no note/catalog commit is performed here. */
  public static void install(ZipFile zip,MarkdownImageStore store,Set<String> refs) throws IOException
  {
    verify(zip,refs);
    long total=0;
    for(String name:new TreeSet<>(refs))
    {
      byte[] data=read(zip,zip.getEntry(name),MAX_TOTAL-total);
      total+=data.length;
      if(!name.equals(store.put(data))) throw new IOException("Attachment installation mismatch");
    }
  }
}
