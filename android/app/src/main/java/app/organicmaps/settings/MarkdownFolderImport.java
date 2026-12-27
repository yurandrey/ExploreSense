package app.organicmaps.settings;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import app.organicmaps.backup.LocalBackupDocuments;
import app.organicmaps.workspace.MarkdownImportPlan;
import app.organicmaps.workspace.WorkspaceMarkdownFile;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/** Read-only, bounded import from a user-selected local SAF folder.
 * Only .md files are read; editor metadata directories are ignored. */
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
    int entries;
    long bytes;
  }

  public static MarkdownImportPlan scan(Context context, Uri tree, String destinationFolder)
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
    return MarkdownImportPlan.prepare(tree.toString(), destinationFolder, scan.folders, scan.files);
  }

  private static void verifyRoot(ContentResolver resolver, Uri root, String rootId) throws IOException
  {
    try (Cursor cursor = resolver.query(root, COLUMNS, null, null, null))
    {
      if (cursor == null || !cursor.moveToFirst() ||
          !rootId.equals(cursor.getString(0)) ||
          !Document.MIME_TYPE_DIR.equals(cursor.getString(2)) || cursor.moveToNext())
        throw new IOException("Selected Markdown source is not one directory");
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
      if (cursor == null) throw new IOException("Cannot list Markdown import folder");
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
    }
    catch (RuntimeException ex) { throw new IOException("Markdown folder listing failed", ex); }
    return result;
  }

  private static byte[] read(ContentResolver resolver, Uri document, long remaining)
      throws IOException
  {
    long limit = Math.min(WorkspaceMarkdownFile.MAX_BYTES, remaining);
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
            MarkdownImportPlan.MAX_TOTAL_BYTES - scan.bytes);
        scan.bytes += data.length;
        scan.files.add(new MarkdownImportPlan.SourceFile(folder, child.name, child.id, data));
      }
    }
  }
}
