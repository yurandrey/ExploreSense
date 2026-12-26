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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Bounded, read-only scan of the selected workspace's editable notes tree.
 * No document IDs are interpreted as filesystem paths. No attachment reads
 * or writes, no automatic adoption and no absence-based deletion. */
public final class SafMarkdownVault
{
  private static final String[] COLUMNS = {
      Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE
  };
  private static final int MAX_ENTRIES = 30000;
  private static final long MAX_BYTES = 16L * 1024 * 1024;
  private final ContentResolver resolver;
  private final SafWorkspace workspace;
  private final Uri directory;

  SafMarkdownVault(Context context, SafWorkspace workspace, Uri directory)
  {
    resolver = context.getContentResolver();
    this.workspace = workspace;
    this.directory = directory;
  }

  private void verify() throws IOException
  {
    if (!directory.equals(workspace.markdownDirectory()))
      throw new IOException("Markdown directory changed");
  }

  private static final class Scan
  {
    final Set<String> documents = new HashSet<>();
    final List<WorkspaceMarkdownInventory.FileEntry> files = new ArrayList<>();
    int entries;
    long bytes;
  }

  private byte[] read(Uri uri, long remaining) throws IOException
  {
    long limit = Math.min(remaining, WorkspaceMarkdownFile.MAX_BYTES);
    try (InputStream in = resolver.openInputStream(uri))
    {
      if (in == null) throw new IOException("Cannot read Markdown document");
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int count;
      while ((count = in.read(buffer)) != -1)
      {
        if (count > limit - bytes.size()) throw new IOException("Markdown scan size limit");
        bytes.write(buffer, 0, count);
      }
      return bytes.toByteArray();
    }
    catch (RuntimeException ex) { throw new IOException("Markdown read failed", ex); }
  }

  private static final class Child
  {
    final String id, name, mime;
    Child(String id, String name, String mime) { this.id = id; this.name = name; this.mime = mime; }
  }

  private void walk(Uri parent, String folder, int depth, Scan scan) throws IOException
  {
    if (depth > 32 || folder.length() > 2048) throw new IOException("Markdown nesting limit");
    Uri tree = workspace.tree();
    Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent));
    List<Child> entries = new ArrayList<>();
    Set<String> names = new HashSet<>();
    try (Cursor cursor = resolver.query(children, COLUMNS, null, null, null))
    {
      if (cursor == null) throw new IOException("Cannot list Markdown folder");
      while (cursor.moveToNext())
      {
        if (++scan.entries > MAX_ENTRIES) throw new IOException("Markdown tree entry limit");
        String id = cursor.getString(0), name = cursor.getString(1), mime = cursor.getString(2);
        if (id == null || name == null || mime == null || !scan.documents.add(id) || !names.add(name))
          throw new IOException("Ambiguous Markdown tree");
        entries.add(new Child(id, name, mime));
      }
    }
    catch (RuntimeException ex) { throw new IOException("Markdown listing failed", ex); }
    // Close the parent cursor before recursive provider calls.
    for (Child child : entries)
    {
      Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, child.id);
      if (Document.MIME_TYPE_DIR.equals(child.mime))
      {
        // Editor metadata is not a user note subtree.
        if (WorkspaceMarkdownFile.editorDirectory(child.name)) continue;
        WorkspaceMarkdownFile.requireFolder(folder.isEmpty() ? child.name : folder + "/" + child.name);
        walk(uri, folder.isEmpty() ? child.name : folder + "/" + child.name, depth + 1, scan);
      }
      else if (WorkspaceMarkdownFile.markdown(child.name))
      {
        if (scan.files.size() >= 10000) throw new IOException("Markdown file count limit");
        WorkspaceMarkdownFile.requireComponent(child.name);
        byte[] bytes = read(uri, MAX_BYTES - scan.bytes);
        scan.bytes += bytes.length;
        scan.files.add(new WorkspaceMarkdownInventory.FileEntry(folder, child.name, bytes));
      }
    }
  }

  private WorkspaceMarkdownInventory scanOnce() throws IOException
  {
    verify();
    Scan scan = new Scan();
    scan.documents.add(DocumentsContract.getDocumentId(directory));
    walk(directory, "", 0, scan);
    verify();
    return new WorkspaceMarkdownInventory(scan.files);
  }

  /** Two matching observations detect many concurrent edits and renames.
   * A stable but partially synced file cannot be ruled out by this alone. */
  public WorkspaceMarkdownInventory scan() throws IOException
  {
    WorkspaceMarkdownInventory first = scanOnce();
    WorkspaceMarkdownInventory second = scanOnce();
    if (!first.sameFiles(second)) throw new IOException("Markdown files changed during scan");
    return second;
  }
}
