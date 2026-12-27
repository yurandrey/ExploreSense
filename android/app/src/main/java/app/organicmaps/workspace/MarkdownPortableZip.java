package app.organicmaps.workspace;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Portable Markdown tree: original source bytes, managed note filenames,
 * and canonical attachments relative to each note's own directory.
 * Only explicit package imports use this format; never extract ZIP paths. */
public final class MarkdownPortableZip
{
  private MarkdownPortableZip() {}
  private static final String ROOT="notes/";
  private static final byte[] FORMAT="ExploreSense-markdown-v1\n".getBytes(StandardCharsets.US_ASCII);
  public static final long MAX_ARCHIVE=256L*1024*1024;
  private static final long MAX_IMAGES=128L*1024*1024;
  private static final int MAX_IMAGE_ENTRIES=4096;

  public record Plan(MarkdownImportPlan notes,Map<String,String> images)
  {
    public Plan { images=Map.copyOf(images); }
    public boolean sameSource(Plan other)
    {
      return other!=null && notes.sameSource(other.notes) && images.equals(other.images);
    }
  }

  private static String path(String folder,String name)
  { return folder.isEmpty()?name:folder+"/"+name; }

  /** Every path component, including implicit parent directories, has one
   * case-exact spelling and cannot be both a file and a directory. */
  private static final class Paths
  {
    final Map<String,String> names=new HashMap<>();
    final Set<String> files=new HashSet<>();
    void add(String path,boolean directory) throws IOException
    {
      String[] parts=path.split("/",-1);
      if(parts.length>35 || path.length()>2500) throw new IOException("Package path limit");
      String current="";
      for(int i=0;i<parts.length;i++)
      {
        WorkspaceMarkdownFile.requireComponent(parts[i]);
        current=MarkdownPortableZip.path(current,parts[i]);
        String previous=names.putIfAbsent(current.toLowerCase(Locale.ROOT),current);
        if(previous!=null && !previous.equals(current)) throw new IOException("Case-ambiguous package path");
        boolean file=i==parts.length-1 && !directory;
        if(file)
        {
          if(previous!=null || !files.add(current)) throw new IOException("Duplicate package file");
        }
        else if(files.contains(current)) throw new IOException("Package file/directory collision");
      }
    }
  }

  private static Map<String,String> images(List<WorkspaceNote> notes) throws IOException
  {
    // Validate the aggregate source/reference limits as well as each note.
    MarkdownAttachmentArchive.references(notes.stream().map(n->n.text).toList());
    Map<String,String> result=new TreeMap<>();
    for(WorkspaceNote note:notes)
      for(String ref:MarkdownAttachmentArchive.references(List.of(note.text)))
      {
        result.put(ROOT+path(note.folder,ref),ref);
        if(result.size()>MAX_IMAGE_ENTRIES) throw new IOException("Portable image entry limit");
      }
    return result;
  }

  private static void write(ZipOutputStream zip,String name,byte[] bytes) throws IOException
  {
    zip.putNextEntry(new ZipEntry(name));
    zip.write(bytes);
    zip.closeEntry();
  }

  /** Copies an image once per directory that references it. No rewrite of
   * Markdown syntax, including code, links, reference definitions and CRLF. */
  public static void write(ZipOutputStream zip,List<WorkspaceNote> notes,List<String> folders,
      MarkdownImageStore store) throws IOException
  {
    if(notes.size()>MarkdownImportPlan.MAX_FILES || folders.size()>10000)
      throw new IOException("Package count limit");
    Paths paths=new Paths();
    paths.add("format.txt",false);
    Set<String> seenFolders=new TreeSet<>();
    for(String folder:folders)
    {
      WorkspaceMarkdownFile.requireFolder(folder);
      if(folder.isEmpty() || !seenFolders.add(folder)) throw new IOException("Duplicate package folder");
      paths.add(ROOT+folder,true);
    }
    Map<String,byte[]> bodies=new TreeMap<>();
    Set<java.util.UUID> ids=new HashSet<>();
    long total=0;
    for(WorkspaceNote note:notes)
    {
      if(!ids.add(note.id)) throw new IOException("Duplicate note identity");
      String name=WorkspaceMarkdownFile.filename(note);
      byte[] body=note.text.getBytes(StandardCharsets.UTF_8);
      // Verify that filename convention preserves the exact title and UUID.
      if(!Arrays.equals(note.encode(),WorkspaceMarkdownFile.decode(note.folder,name,body).encode()))
        throw new IOException("Nonportable note name");
      if(!note.folder.isEmpty() && !seenFolders.contains(note.folder))
        throw new IOException("Missing package folder");
      String entry=ROOT+path(note.folder,name);
      paths.add(entry,false);
      if(body.length>MarkdownImportPlan.MAX_TOTAL_BYTES-total) throw new IOException("Package note size limit");
      total+=body.length;
      bodies.put(entry,body);
    }
    var refs=images(notes);
    for(String name:refs.keySet()) paths.add(name,false);
    write(zip,"format.txt",FORMAT);
    write(zip,ROOT,new byte[0]);
    for(String folder:seenFolders) write(zip,ROOT+folder+"/",new byte[0]);
    for(var body:bodies.entrySet()) write(zip,body.getKey(),body.getValue());
    total=0;
    for(var entry:refs.entrySet())
    {
      byte[] bytes=store.read(entry.getValue());
      if(bytes.length>MAX_IMAGES-total) throw new IOException("Portable image size limit");
      total+=bytes.length;
      write(zip,entry.getKey(),bytes);
    }
  }

  private static byte[] read(ZipFile zip,ZipEntry entry,long limit) throws IOException
  {
    if(entry==null || entry.getSize()<0 || entry.getSize()>limit || entry.getCrc()<0)
      throw new IOException("Invalid package member size");
    ByteArrayOutputStream out=new ByteArrayOutputStream();
    CRC32 crc=new CRC32();
    try(InputStream in=zip.getInputStream(entry))
    {
      byte[] buffer=new byte[8192];
      int n;
      while((n=in.read(buffer))!=-1)
      {
        if(n>entry.getSize()-out.size()) throw new IOException("Package member size mismatch");
        out.write(buffer,0,n);
        crc.update(buffer,0,n);
      }
    }
    if(out.size()!=entry.getSize() || crc.getValue()!=entry.getCrc())
      throw new IOException("Package member checksum mismatch");
    return out.toByteArray();
  }

  /** Read only this explicit portable format. Validate all member names and
   * bytes, including images, before any private store or catalog mutation. */
  public static Plan inspect(ZipFile zip,String destination) throws IOException
  {
    if(zip.size()>MarkdownImportPlan.MAX_ENTRIES || zip.size()<2)
      throw new IOException("Package member count");
    Paths paths=new Paths();
    Set<String> names=new HashSet<>();
    List<String> folders=new ArrayList<>();
    List<MarkdownImportPlan.SourceFile> files=new ArrayList<>();
    Map<String,String> actualImages=new TreeMap<>();
    long bodyBytes=0,imageBytes=0;
    var entries=zip.entries();
    while(entries.hasMoreElements())
    {
      ZipEntry entry=entries.nextElement();
      String name=entry.getName();
      if(!names.add(name)) throw new IOException("Duplicate package member");
      if(name.equals("format.txt"))
      {
        paths.add(name,false);
        if(!Arrays.equals(FORMAT,read(zip,entry,FORMAT.length)))
          throw new IOException("Unknown Markdown package");
        continue;
      }
      if(!name.startsWith(ROOT)) throw new IOException("Unknown package member");
      if(entry.isDirectory())
      {
        paths.add(name.substring(0,name.length()-1),true);
        read(zip,entry,0);
        if(!name.equals(ROOT))
        {
          String folder=name.substring(ROOT.length(),name.length()-1);
          WorkspaceMarkdownFile.requireFolder(folder);
          folders.add(folder);
        }
        continue;
      }
      paths.add(name,false);
      String relative=name.substring(ROOT.length());
      int slash=relative.lastIndexOf('/');
      String folder=slash<0?"":relative.substring(0,slash);
      String leaf=relative.substring(slash+1);
      if(WorkspaceMarkdownFile.markdown(leaf))
      {
        if(files.size()>=MarkdownImportPlan.MAX_FILES || WorkspaceMarkdownFile.identity(leaf)==null)
          throw new IOException("Invalid managed Markdown package note");
        byte[] bytes=read(zip,entry,Math.min(WorkspaceMarkdownFile.MAX_BYTES,
            MarkdownImportPlan.MAX_TOTAL_BYTES-bodyBytes));
        bodyBytes+=bytes.length;
        files.add(new MarkdownImportPlan.SourceFile(folder,leaf,name,bytes));
      }
      else
      {
        if(actualImages.size()>=MAX_IMAGE_ENTRIES ||
            !(folder.equals("attachments") || folder.endsWith("/attachments")))
          throw new IOException("Unknown package attachment");
        String ref="attachments/"+leaf;
        if(!MarkdownImageStore.validReference(ref)) throw new IOException("Invalid package attachment name");
        byte[] bytes=read(zip,entry,Math.min(MarkdownImageStore.MAX_BYTES,MAX_IMAGES-imageBytes));
        imageBytes+=bytes.length;
        if(!ref.equals(MarkdownImageStore.reference(bytes))) throw new IOException("Package attachment digest mismatch");
        actualImages.put(name,ref);
      }
    }
    if(!names.contains("format.txt") || !names.contains(ROOT)) throw new IOException("Package marker missing");
    // Match image members against source-relative paths before applying destination.
    var original=MarkdownImportPlan.prepare("ExploreSense-portable-v1","",folders,files);
    if(!images(original.notes).equals(actualImages)) throw new IOException("Package image inventory mismatch");
    var plan=MarkdownImportPlan.prepare("ExploreSense-portable-v1",destination,folders,files);
    return new Plan(plan,actualImages);
  }

  /** Install only the exact reviewed package. All members were checked before
   * any write; an interruption may leave unreferenced immutable bytes. */
  public static void install(ZipFile zip,Plan reviewed,MarkdownImageStore store) throws IOException
  {
    Plan current=inspect(zip,reviewed.notes.destinationFolder);
    if(!reviewed.sameSource(current)) throw new IOException("Markdown package changed");
    Set<String> installed=new HashSet<>();
    for(var entry:new TreeMap<>(current.images).entrySet())
    {
      if(!installed.add(entry.getValue())) continue;
      byte[] data=read(zip,zip.getEntry(entry.getKey()),MarkdownImageStore.MAX_BYTES);
      if(!entry.getValue().equals(MarkdownImageStore.reference(data)) ||
          !entry.getValue().equals(store.put(data))) throw new IOException("Image installation failed");
    }
  }
}
