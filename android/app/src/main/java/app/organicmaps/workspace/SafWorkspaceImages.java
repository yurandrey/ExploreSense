package app.organicmaps.workspace;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Dedicated shared image store. A random publication suffix avoids
 * overwriting another device's file. Partial staging files are never read. */
final class SafWorkspaceImages implements WorkspaceImageSync.Store
{
  private static final String[] COLUMNS={Document.COLUMN_DOCUMENT_ID,
      Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE};
  private static final String SUFFIX=".esimage";
  private final ContentResolver resolver;
  private final SafWorkspace workspace;
  private final WorkspaceImageSync.Guard guard;
  private Uri directory;
  private Map<String,Entry> entries;

  private record Entry(Uri uri,String mime) {}
  SafWorkspaceImages(Context context,SafWorkspace workspace,WorkspaceImageSync.Guard guard)
      throws IOException
  {
    resolver=context.getContentResolver();
    this.workspace=workspace;
    this.guard=guard;
    directory=workspace.imageDirectory(false);
    entries=scan();
  }

  private void verify() throws IOException
  {
    guard.check();
    if(!java.util.Objects.equals(directory,workspace.imageDirectory(false)))
      throw new IOException("Image directory changed");
  }

  private Map<String,Entry> scan() throws IOException
  {
    verify();
    Map<String,Entry> result=new HashMap<>();
    Set<Uri> ids=new HashSet<>();
    if(directory==null) return result;
    Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(workspace.tree(),
        DocumentsContract.getDocumentId(directory));
    try(Cursor cursor=resolver.query(children,COLUMNS,null,null,null))
    {
      SafWorkspace.requireCompleteCursor(cursor);
      while(cursor.moveToNext())
      {
        if(result.size()>=4096) throw new IOException("Shared image directory limit");
        String id=cursor.getString(0),name=cursor.getString(1),mime=cursor.getString(2);
        if(id==null || name==null || mime==null) throw new IOException("Invalid image entry");
        Uri uri=DocumentsContract.buildDocumentUriUsingTree(workspace.tree(),id);
        if(uri.equals(directory) || !ids.add(uri) || result.put(name,new Entry(uri,mime))!=null)
          throw new IOException("Ambiguous shared image entry");
      }
      SafWorkspace.requireCompleteCursor(cursor);
    }
    catch(RuntimeException ex) { throw new IOException("Cannot list shared images",ex); }
    return result;
  }

  private static String prefix(String ref) throws IOException
  {
    if(!MarkdownImageStore.validReference(ref)) throw new IOException("Invalid image reference");
    return ref.substring("attachments/".length())+"-";
  }

  private List<Uri> copies(String ref) throws IOException
  {
    String prefix=prefix(ref);
    List<Uri> result=new ArrayList<>();
    for(var item:entries.entrySet())
    {
      String name=item.getKey();
      if(!name.regionMatches(true,0,prefix,0,prefix.length()) ||
          !name.toLowerCase(java.util.Locale.ROOT).endsWith(SUFFIX)) continue;
      if(!name.startsWith(prefix) ||
          !name.substring(prefix.length()).matches(
              "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.esimage") ||
          Document.MIME_TYPE_DIR.equals(item.getValue().mime()) || result.size()>=8)
        throw new IOException("Invalid shared image copy");
      result.add(item.getValue().uri());
    }
    return result;
  }

  private byte[] readBytes(Uri uri) throws IOException
  {
    try(InputStream in=resolver.openInputStream(uri))
    {
      if(in==null) throw new IOException("Cannot open shared image");
      ByteArrayOutputStream out=new ByteArrayOutputStream();
      byte[] buffer=new byte[8192];
      int n;
      while((n=in.read(buffer))!=-1)
      {
        if(n>MarkdownImageStore.MAX_BYTES-out.size()) throw new IOException("Shared image size limit");
        out.write(buffer,0,n);
      }
      return out.toByteArray();
    }
    catch(RuntimeException ex) { throw new IOException("Shared image read failed",ex); }
  }

  private byte[] verified(Uri uri,String ref) throws IOException
  {
    byte[] data=readBytes(uri);
    if(!ref.equals(MarkdownImageStore.reference(data))) throw new IOException("Shared image digest mismatch");
    return data;
  }

  @Override public byte[] read(String ref) throws IOException
  {
    guard.check();
    byte[] data=null;
    for(Uri uri:copies(ref))
    {
      byte[] candidate=verified(uri,ref);
      if(data!=null && !Arrays.equals(data,candidate)) throw new IOException("Shared image collision");
      data=candidate;
    }
    return data;
  }

  void verifyInventory() throws IOException
  {
    if(!entries.equals(scan())) throw new IOException("Shared image inventory changed");
  }

  private Entry exactNew(Map<String,Entry> before,Map<String,Entry> after,String name,Uri uri)
      throws IOException
  {
    Entry entry=after.get(name);
    if(uri==null || entry==null || !entry.uri().equals(uri) ||
        Document.MIME_TYPE_DIR.equals(entry.mime()) || before.containsKey(name))
      throw new IOException("Image creation identity mismatch");
    for(Entry old:before.values())
      if(old.uri().equals(uri)) throw new IOException("Provider reused image document");
    return entry;
  }

  @Override public void put(String ref,byte[] bytes) throws IOException
  {
    guard.check();
    if(!ref.equals(MarkdownImageStore.reference(bytes))) throw new IOException("Image publication identity mismatch");
    verify();
    if(directory==null)
    {
      directory=workspace.imageDirectory(true);
      if(directory==null) throw new IOException("Missing image directory");
    }
    entries=scan();
    byte[] existing=read(ref);
    if(existing!=null)
    {
      if(!Arrays.equals(existing,bytes)) throw new IOException("Shared image collision");
      return;
    }
    String name=prefix(ref)+UUID.randomUUID()+SUFFIX, stage=name+".part";
    Map<String,Entry> before=entries;
    try
    {
      guard.check();
      Uri staged=DocumentsContract.createDocument(resolver,directory,"application/octet-stream",stage);
      entries=scan();
      exactNew(before,entries,stage,staged);
      if(readBytes(staged).length!=0) throw new IOException("New image stage is not empty");
      verify();
      entries=scan();
      exactNew(before,entries,stage,staged);
      if(readBytes(staged).length!=0) throw new IOException("Image stage changed");
      guard.check();
      try(OutputStream out=resolver.openOutputStream(staged,"wt"))
      {
        if(out==null) throw new IOException("Cannot open image stage");
        out.write(bytes);
        out.flush();
      }
      if(!Arrays.equals(bytes,verified(staged,ref))) throw new IOException("Image staging failed");
      entries=scan();
      exactNew(before,entries,stage,staged);
      for(String other:entries.keySet())
        if(other.equalsIgnoreCase(name)) throw new IOException("Image destination exists");
      Map<String,Entry> preRename=entries;
      verify();
      guard.check();
      Uri published=DocumentsContract.renameDocument(resolver,staged,name);
      entries=scan();
      Entry entry=entries.get(name);
      if(published==null || entry==null || !published.equals(entry.uri()) ||
          entries.containsKey(stage) || Document.MIME_TYPE_DIR.equals(entry.mime()))
        throw new IOException("Image publication identity mismatch");
      for(var other:preRename.entrySet())
        if(!other.getKey().equals(stage) && other.getValue().uri().equals(published))
          throw new IOException("Provider reused existing image document");
      if(!Arrays.equals(bytes,verified(published,ref)) || !Arrays.equals(bytes,read(ref)))
        throw new IOException("Image publication not verified");
      verify();
    }
    catch(RuntimeException ex) { throw new IOException("Shared image publication failed",ex); }
    // Preserve interrupted stages and all existing copies. No cleanup/deletion.
  }
}
