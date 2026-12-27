package app.organicmaps.settings;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import app.organicmaps.backup.LocalBackupDocuments;
import app.organicmaps.workspace.MarkdownImportPlan;
import app.organicmaps.workspace.MarkdownFolderImages;
import app.organicmaps.workspace.MarkdownImageStore;
import app.organicmaps.workspace.WorkspaceMarkdownFile;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.TreeSet;

/** Read-only, bounded import from a user-selected local SAF folder.
 * Reads Markdown and explicitly referenced local images; editor metadata directories are ignored. */
public final class MarkdownFolderImport
{
  private static final String[] COLUMNS = {
      Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE
  };

  private MarkdownFolderImport() {}

  private static final class Child
  {
    final String id, name, mime;
    Child(String id, String name, String mime)
    {
      this.id = id;
      this.name = name;
      this.mime = mime;
    }
  }

  private static final class Scan
  {
    final Set<String> documentIds = new HashSet<>();
    final List<String> folders = new ArrayList<>();
    final List<MarkdownImportPlan.SourceFile> files = new ArrayList<>();
    final Map<String,String> imageIds=new TreeMap<>();
    int entries;
    long bytes;
  }

  private record ImageFile(String documentId,String reference) {}

  public static final class Review
  {
    public final MarkdownImportPlan original,notes;
    private final Map<String,ImageFile> images;
    public final int converted,unresolved;
    private Review(MarkdownImportPlan original,MarkdownImportPlan notes,Map<String,ImageFile> images,
        int converted,int unresolved)
    {
      this.original=original; this.notes=notes; this.images=Map.copyOf(images);
      this.converted=converted; this.unresolved=unresolved;
    }

    public int imageCount()
    { return (int)images.values().stream().map(ImageFile::reference).distinct().count(); }

    public boolean sameSource(Review other)
    {
      return other!=null && original.sameSource(other.original) && notes.sameSource(other.notes) &&
          images.equals(other.images) && converted==other.converted && unresolved==other.unresolved;
    }
  }

  public static Review scan(Context context, Uri tree, String destinationFolder)
      throws IOException
  {
    if (!LocalBackupDocuments.isLocal(tree) || !DocumentsContract.isTreeUri(tree))
      throw new IOException("Markdown import requires a local folder");
    String rootId;
    try { rootId = DocumentsContract.getTreeDocumentId(tree); }
    catch (IllegalArgumentException ex) { throw new IOException("Invalid Markdown import folder", ex); }
    if (rootId == null || rootId.isEmpty()) throw new IOException("Invalid Markdown import folder");

    ContentResolver resolver = context.getContentResolver();
    Uri root = DocumentsContract.buildDocumentUriUsingTree(tree, rootId);
    verifyRoot(resolver, root, rootId);
    Scan scan = new Scan();
    scan.documentIds.add(rootId);
    walk(resolver, tree, root, "", 0, scan);
    var original=MarkdownImportPlan.prepare(tree.toString(),destinationFolder,scan.folders,scan.files);
    Map<String,ImageFile> images=new TreeMap<>();
    List<MarkdownImportPlan.SourceFile> convertedFiles=new ArrayList<>();
    long[] imageBytes={0};
    int converted=0,unresolved=0;
    for(var file:scan.files)
    {
      String body=WorkspaceMarkdownFile.decodeBody(file.data());
      var result=MarkdownFolderImages.convert(file.folder,body,path->{
        String id=scan.imageIds.get(path);
        if(id==null) return null;
        var old=images.get(path);
        if(old!=null) return old.reference();
        if(images.size()>=1024) throw new IOException("Image import count limit");
        byte[] bytes=read(resolver,DocumentsContract.buildDocumentUriUsingTree(tree,id),
            Math.min(MarkdownImageStore.MAX_BYTES,128L*1024*1024-imageBytes[0]));
        String ref=MarkdownImageStore.reference(bytes);
        MarkdownImages.validate(bytes);
        imageBytes[0]+=bytes.length;
        images.put(path,new ImageFile(id,ref));
        return ref;
      });
      converted+=result.converted();
      unresolved+=result.unresolved();
      convertedFiles.add(new MarkdownImportPlan.SourceFile(file.folder,file.name,file.documentId,
          result.source().getBytes(StandardCharsets.UTF_8)));
    }
    verifyRoot(resolver,root,rootId);
    var notes=MarkdownImportPlan.prepare(tree.toString(),destinationFolder,scan.folders,convertedFiles);
    return new Review(original,notes,images,converted,unresolved);
  }

  static int commit(Context context,Uri tree,Review reviewed,NotesStore.WorkspaceSnapshot expected)
      throws IOException
  {
    Review current=scan(context,tree,reviewed.notes.destinationFolder);
    if(!reviewed.sameSource(current)) throw new IOException("Markdown source changed after review");
    var store=new MarkdownImageStore(new File(context.getNoBackupFilesDir(),"exploresense-notes"));
    var resolver=context.getContentResolver();
    for(var image:current.images.values())
    {
      byte[] bytes=read(resolver,DocumentsContract.buildDocumentUriUsingTree(tree,image.documentId()),
          MarkdownImageStore.MAX_BYTES);
      if(!image.reference().equals(MarkdownImageStore.reference(bytes)))
        throw new IOException("Reviewed image changed");
      if(!image.reference().equals(store.put(bytes))) throw new IOException("Image import failed");
    }
    return NotesStore.applyMarkdownImport(context,expected,current.notes);
  }

  private static void verifyRoot(ContentResolver resolver, Uri root, String rootId) throws IOException
  {
    try (Cursor cursor = resolver.query(root, COLUMNS, null, null, null))
    {
      app.organicmaps.workspace.SafWorkspace.requireCompleteCursor(cursor);
      if (!cursor.moveToFirst() ||
          !rootId.equals(cursor.getString(0)) ||
          !Document.MIME_TYPE_DIR.equals(cursor.getString(2)) || cursor.moveToNext())
        throw new IOException("Selected Markdown source is not one directory");
      app.organicmaps.workspace.SafWorkspace.requireCompleteCursor(cursor);
    }
    catch (RuntimeException ex) { throw new IOException("Cannot inspect Markdown import folder", ex); }
  }

  private static List<Child> children(ContentResolver resolver, Uri tree, Uri parent, Scan scan)
      throws IOException
  {
    Uri query = DocumentsContract.buildChildDocumentsUriUsingTree(
        tree, DocumentsContract.getDocumentId(parent));
    List<Child> result = new ArrayList<>();
    Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    try (Cursor cursor = resolver.query(query, COLUMNS, null, null, null))
    {
      app.organicmaps.workspace.SafWorkspace.requireCompleteCursor(cursor);
      while (cursor.moveToNext())
      {
        if (++scan.entries > MarkdownImportPlan.MAX_ENTRIES)
          throw new IOException("Markdown import entry limit");
        String id = cursor.getString(0), name = cursor.getString(1), mime = cursor.getString(2);
        if (id == null || id.isEmpty() || name == null || mime == null ||
            !scan.documentIds.add(id) || !names.add(name))
          throw new IOException("Ambiguous Markdown import directory");
        result.add(new Child(id, name, mime));
      }
      app.organicmaps.workspace.SafWorkspace.requireCompleteCursor(cursor);
    }
    catch (RuntimeException ex) { throw new IOException("Markdown folder listing failed", ex); }
    return result;
  }

  private static byte[] read(ContentResolver resolver, Uri document, long remaining)
      throws IOException
  {
    long limit = remaining;
    if (limit < 0) throw new IOException("Markdown import size limit");
    try (InputStream input = resolver.openInputStream(document))
    {
      if (input == null) throw new IOException("Cannot read Markdown import file");
      ByteArrayOutputStream output = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int count;
      while ((count = input.read(buffer)) != -1)
      {
        if (count > limit - output.size()) throw new IOException("Markdown import size limit");
        output.write(buffer, 0, count);
      }
      return output.toByteArray();
    }
    catch (RuntimeException ex) { throw new IOException("Markdown import read failed", ex); }
  }

  private static void walk(ContentResolver resolver, Uri tree, Uri parent, String folder,
      int depth, Scan scan) throws IOException
  {
    if (depth > 32 || folder.length() > 2048) throw new IOException("Markdown import nesting limit");
    for (Child child : children(resolver, tree, parent, scan))
    {
      Uri document = DocumentsContract.buildDocumentUriUsingTree(tree, child.id);
      if (Document.MIME_TYPE_DIR.equals(child.mime))
      {
        if (WorkspaceMarkdownFile.editorDirectory(child.name)) continue;
        WorkspaceMarkdownFile.requireComponent(child.name);
        String nested = folder.isEmpty() ? child.name : folder + "/" + child.name;
        WorkspaceMarkdownFile.requireFolder(nested);
        scan.folders.add(nested);
        walk(resolver, tree, document, nested, depth + 1, scan);
      }
      else if (WorkspaceMarkdownFile.markdown(child.name))
      {
        if (scan.files.size() >= MarkdownImportPlan.MAX_FILES)
          throw new IOException("Markdown import file limit");
        WorkspaceMarkdownFile.requireComponent(child.name);
        byte[] data = read(resolver, document,
            Math.min(WorkspaceMarkdownFile.MAX_BYTES,MarkdownImportPlan.MAX_TOTAL_BYTES - scan.bytes));
        scan.bytes += data.length;
        scan.files.add(new MarkdownImportPlan.SourceFile(folder, child.name, child.id, data));
      }
      else if(MarkdownFolderImages.imageName(child.name))
      {
        WorkspaceMarkdownFile.requireComponent(child.name);
        String path=folder.isEmpty()?child.name:folder+"/"+child.name;
        if(scan.imageIds.put(path,child.id)!=null) throw new IOException("Duplicate image path");
      }
    }
  }
}
