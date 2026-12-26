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
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Bounded scan and explicit first creation in the selected workspace's
 * editable notes tree. No document IDs are interpreted as filesystem paths.
 * No existing document updates, attachment writes or absence-based deletion. */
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

  private List<Child> directChildren(Uri parent) throws IOException
  {
    Uri tree = workspace.tree();
    Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent));
    List<Child> result = new ArrayList<>();
    Set<String> names = new HashSet<>(), ids = new HashSet<>();
    try (Cursor cursor = resolver.query(children, COLUMNS, null, null, null))
    {
      if (cursor == null) throw new IOException("Cannot list Markdown folder");
      while (cursor.moveToNext())
      {
        if (result.size() >= MAX_ENTRIES) throw new IOException("Markdown directory limit");
        String id = cursor.getString(0), name = cursor.getString(1), mime = cursor.getString(2);
        if (id == null || name == null || mime == null || !ids.add(id) || !names.add(name))
          throw new IOException("Ambiguous Markdown directory");
        result.add(new Child(id, name, mime));
      }
    }
    catch (RuntimeException ex) { throw new IOException("Markdown listing failed", ex); }
    return result;
  }

  private static Child named(List<Child> entries, String name) throws IOException
  {
    Child found = null;
    for (Child child : entries)
      if (child.name.equalsIgnoreCase(name))
      {
        if (found != null || !child.name.equals(name))
          throw new IOException("Ambiguous Markdown path");
        found = child;
      }
    return found;
  }

  private Uri uri(Child child)
  {
    return DocumentsContract.buildDocumentUriUsingTree(workspace.tree(), child.id);
  }

  /** Only a newly created child, not an existing file returned by lookup, is
   * eligible for the subsequent initial write. Provider-renamed and partial
   * files are deliberately retained for explicit recovery. */
  private Uri createChild(Uri parent, String name, String mime) throws IOException
  {
    WorkspaceMarkdownFile.requireComponent(name);
    verify();
    List<Child> before = directChildren(parent);
    if (named(before, name) != null) throw new IOException("Markdown path occupied");
    try
    {
      Uri created = DocumentsContract.createDocument(resolver, parent, mime, name);
      if (created == null) throw new IOException("Cannot create Markdown document");
      Child after = named(directChildren(parent), name);
      if (after == null || !after.id.equals(DocumentsContract.getDocumentId(created)) ||
          Document.MIME_TYPE_DIR.equals(after.mime) != Document.MIME_TYPE_DIR.equals(mime))
        throw new IOException("Markdown creation not verified");
      for (Child previous : before)
        if (previous.id.equals(after.id)) throw new IOException("Provider reused existing document");
      verify();
      return uri(after);
    }
    catch (RuntimeException ex) { throw new IOException("Markdown creation failed", ex); }
  }

  private Uri folder(String path, boolean create) throws IOException
  {
    WorkspaceMarkdownFile.requireFolder(path);
    Uri parent = directory;
    if (path.isEmpty()) return parent;
    for (String part : path.split("/", -1))
    {
      Child child = named(directChildren(parent), part);
      if (child == null)
      {
        if (!create) throw new IOException("Markdown folder missing");
        parent = createChild(parent, part, Document.MIME_TYPE_DIR);
      }
      else
      {
        if (!Document.MIME_TYPE_DIR.equals(child.mime)) throw new IOException("Markdown folder occupied");
        parent = uri(child);
      }
    }
    return parent;
  }

  /** Explicit first creation only, with a matching reviewed inventory. No
   * overwrite or provider rename is attempted. An interrupted write may
   * leave an unacknowledged partial file; the immutable revision retains
   * the desired bytes and subsequent scans must not adopt the partial file. */
  WorkspaceMarkdownInventory createNew(WorkspaceNote note, WorkspaceMarkdownInventory expected)
      throws IOException
  {
    String name = WorkspaceMarkdownFile.filename(note);
    if (!expected.sameFiles(scan())) throw new IOException("Markdown inventory changed");
    for (WorkspaceMarkdownInventory.FileEntry file : expected.files)
      if (file.note != null && file.note.id.equals(note.id) ||
          file.folder.equalsIgnoreCase(note.folder) && file.name.equalsIgnoreCase(name))
        throw new IOException("Markdown note already exists");
    byte[] bytes = note.text.getBytes(StandardCharsets.UTF_8);
    List<WorkspaceMarkdownInventory.FileEntry> desired = new ArrayList<>(expected.files);
    desired.add(new WorkspaceMarkdownInventory.FileEntry(note.folder, name, bytes));
    WorkspaceMarkdownInventory wanted = new WorkspaceMarkdownInventory(desired);
    long total = bytes.length;
    for (WorkspaceMarkdownInventory.FileEntry file : expected.files)
      if (file.note != null) total += file.note.text.getBytes(StandardCharsets.UTF_8).length;
    if (total > MAX_BYTES) throw new IOException("Markdown scan size limit");
    Uri parent = folder(note.folder, true);
    if (!expected.sameFiles(scan()) || !parent.equals(folder(note.folder, false)))
      throw new IOException("Markdown inventory changed");
    Uri created = createChild(parent, name, "text/markdown");
    if (read(created, WorkspaceMarkdownFile.MAX_BYTES).length != 0)
      throw new IOException("New Markdown document is not empty");
    verify();
    if (!parent.equals(folder(note.folder, false)))
      throw new IOException("Markdown folder changed");
    Child current = named(directChildren(parent), name);
    if (current == null || !created.equals(uri(current)) || Document.MIME_TYPE_DIR.equals(current.mime))
      throw new IOException("New Markdown document changed");
    try (OutputStream out = resolver.openOutputStream(created, "wt"))
    {
      if (out == null) throw new IOException("Cannot write Markdown document");
      out.write(bytes);
      out.flush();
    }
    catch (RuntimeException ex) { throw new IOException("Markdown write failed", ex); }
    if (!Arrays.equals(bytes, read(created, WorkspaceMarkdownFile.MAX_BYTES)))
      throw new IOException("Markdown creation not verified");
    WorkspaceMarkdownInventory verified = scan();
    if (!wanted.sameFiles(verified)) throw new IOException("Markdown inventory changed after creation");
    return verified;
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
