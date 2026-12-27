package app.organicmaps.workspace;

import android.content.ContentResolver;
import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/** Shared, local SAF revision directory. Requires a persisted read/write tree grant.
 * Use a dedicated directory, not arbitrary user files. No provider rename atomicity
 * is assumed; readers verify content hashes even after publication. */
public final class SafRevisionStore implements RevisionStore
{
  private static final String[] COLUMNS = {
      Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE
  };
  private static final String SUFFIX = ".esr";
  private final ContentResolver resolver;
  private final SafWorkspace workspace;
  private final Uri tree;
  private final Uri directory;

  SafRevisionStore(Context context, SafWorkspace workspace) throws IOException
  {
    this.resolver = context.getContentResolver();
    this.workspace = workspace;
    this.tree = workspace.tree();
    this.directory = workspace.revisionDirectory();
    workspace.verify();
    checkGrant();
    try (Cursor cursor = resolver.query(directory, COLUMNS, null, null, null))
    {
      SafWorkspace.requireCompleteCursor(cursor);
      if (!cursor.moveToFirst() || !DocumentsContract.getDocumentId(directory).equals(cursor.getString(0)) ||
          !Document.MIME_TYPE_DIR.equals(cursor.getString(2)) || cursor.moveToNext())
        throw new IOException("Revision directory unavailable");
      SafWorkspace.requireCompleteCursor(cursor);
    }
    catch (RuntimeException ex) { throw new IOException("Cannot open revision directory", ex); }
  }

  private void checkGrant() throws IOException
  {
    for (UriPermission permission : resolver.getPersistedUriPermissions())
      if (tree.equals(permission.getUri()) && permission.isReadPermission() && permission.isWritePermission())
        return;
    throw new IOException("Workspace access was not granted or has been revoked");
  }

  /** Each publication uses a random suffix so concurrent writers never overwrite
   * one another. A valid duplicate represents the same immutable revision. */
  private record Entry(Uri uri, String mime) {}

  private Map<String, Entry> directoryEntries() throws IOException
  {
    workspace.verify();
    checkGrant();
    Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(directory));
    Map<String, Entry> result = new TreeMap<>();
    int count = 0;
    Set<String> names = new HashSet<>(), ids = new HashSet<>();
    try (Cursor cursor = resolver.query(children, COLUMNS, null, null, null))
    {
      SafWorkspace.requireCompleteCursor(cursor);
      while (cursor.moveToNext())
      {
        if (++count > 30000) throw new IOException("Directory entry limit");
        String name = cursor.getString(1), document = cursor.getString(0), mime = cursor.getString(2);
        if (name == null || document == null || mime == null ||
            document.equals(DocumentsContract.getDocumentId(directory)) ||
            !names.add(name) || !ids.add(document)) throw new IOException("Ambiguous shared revision entry");
        result.put(name, new Entry(DocumentsContract.buildDocumentUriUsingTree(tree, document), mime));
      }
      SafWorkspace.requireCompleteCursor(cursor);
    }
    catch (RuntimeException ex) { throw new IOException("Shared revision listing failed", ex); }
    return result;
  }

  private Map<String, List<Uri>> scan() throws IOException
  {
    Map<String, List<Uri>> result = new TreeMap<>();
    for (var item : directoryEntries().entrySet())
    {
      String name = item.getKey();
      if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(SUFFIX)) continue;
      if (Document.MIME_TYPE_DIR.equals(item.getValue().mime()) ||
          !name.matches("[0-9a-f]{64}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.esr"))
        throw new IOException("Unexpected shared revision filename");
      String id = name.substring(0, 64);
      List<Uri> copies = result.computeIfAbsent(id, key -> new ArrayList<>());
      if (copies.size() >= 16) throw new IOException("Too many revision copies");
      copies.add(item.getValue().uri());
      if (result.size() > 10000) throw new IOException("Revision count limit");
    }
    return result;
  }

  private WorkspaceRevision readDocument(Uri uri, String id) throws IOException
  {
    try (InputStream in = resolver.openInputStream(uri))
    {
      if (in == null) throw new IOException("Cannot open revision");
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int count;
      while ((count = in.read(buffer)) != -1)
      {
        if (count > WorkspaceRevision.MAX_ENCODED - bytes.size()) throw new IOException("Revision size limit");
        bytes.write(buffer, 0, count);
      }
      return WorkspaceRevision.decode(id, bytes.toByteArray());
    }
    catch (RuntimeException ex) { throw new IOException("Shared revision read failed", ex); }
  }

  private static Entry named(Map<String, Entry> entries, String name) throws IOException
  {
    Entry found = null;
    for (var item : entries.entrySet())
      if (item.getKey().equalsIgnoreCase(name))
      {
        if (found != null || !item.getKey().equals(name))
          throw new IOException("Ambiguous revision path");
        found = item.getValue();
      }
    return found;
  }

  private static void requireNew(Map<String, Entry> before, Map<String, Entry> after,
      String name, Uri uri) throws IOException
  {
    Entry entry = named(after, name);
    if (uri == null || named(before, name) != null || entry == null ||
        !uri.equals(entry.uri()) || Document.MIME_TYPE_DIR.equals(entry.mime()))
      throw new IOException("Revision creation identity mismatch");
    for (Entry old : before.values())
      if (uri.equals(old.uri())) throw new IOException("Provider reused existing revision document");
  }

  private void requireEmpty(Uri uri) throws IOException
  {
    try (InputStream in = resolver.openInputStream(uri))
    {
      if (in == null || in.read() != -1) throw new IOException("New revision stage is not empty");
    }
    catch (RuntimeException ex) { throw new IOException("Cannot inspect revision stage", ex); }
  }

  @Override public List<String> listIds() throws IOException { return new ArrayList<>(scan().keySet()); }

  @Override public WorkspaceRevision read(String id) throws IOException
  {
    if (!WorkspaceRevision.validHash(id)) throw new IOException("Invalid revision ID");
    List<Uri> copies = scan().get(id);
    if (copies == null) throw new IOException("Shared revision missing");
    return readCopies(id, copies);
  }

  @Override public void readListed(Set<String> ids, Reader reader) throws IOException
  {
    Map<String, List<Uri>> entries = scan();
    if (!entries.keySet().equals(ids)) throw new IOException("Shared inventory changed during scan");
    for (String id : ids) reader.accept(readCopies(id, entries.get(id)));
  }

  private WorkspaceRevision readCopies(String id, List<Uri> copies) throws IOException
  {
    WorkspaceRevision revision = null;
    // Do not ignore a corrupt duplicate. The user must be told the folder is
    // incomplete; do not treat a partially synchronized file as valid.
    for (Uri copy : copies) revision = readDocument(copy, id);
    return revision;
  }

  @Override public synchronized void publish(WorkspaceRevision revision) throws IOException
  {
    if (scan().containsKey(revision.id()))
    {
      read(revision.id());
      return;
    }
    String name = revision.id() + "-" + UUID.randomUUID() + SUFFIX;
    String stageName = name + ".part";
    try
    {
      Map<String, Entry> before = directoryEntries();
      if (named(before, stageName) != null || named(before, name) != null)
        throw new IOException("Revision destination occupied");
      Uri staged = DocumentsContract.createDocument(resolver, directory, "application/octet-stream", stageName);
      requireNew(before, directoryEntries(), stageName, staged);
      requireEmpty(staged);
      requireNew(before, directoryEntries(), stageName, staged);
      requireEmpty(staged);
      try (OutputStream out = resolver.openOutputStream(staged, "wt"))
      {
        if (out == null) throw new IOException("Cannot open staging file");
        out.write(revision.encode());
        out.flush();
      }
      readDocument(staged, revision.id());
      Map<String, Entry> preRename = directoryEntries();
      requireNew(before, preRename, stageName, staged);
      if (named(preRename, name) != null) throw new IOException("Revision destination occupied");
      Uri published = DocumentsContract.renameDocument(resolver, staged, name);
      Map<String, Entry> after = directoryEntries();
      Entry entry = named(after, name);
      if (published == null || entry == null || !published.equals(entry.uri()) ||
          Document.MIME_TYPE_DIR.equals(entry.mime()) || named(after, stageName) != null)
        throw new IOException("Revision publication identity mismatch");
      for (var old : preRename.entrySet())
        if (!old.getKey().equals(stageName) && old.getValue().uri().equals(published))
          throw new IOException("Provider reused existing revision document");
      // The old URI may now refer to the published file. Never delete it.
      readDocument(published, revision.id());
      read(revision.id());
      workspace.verify();
    }
    catch (RuntimeException ex) { throw new IOException("Shared revision publication failed", ex); }
    // Leave interrupted .part files untouched. They are never applied; the
    // private replica retains the record and may retry. No broad deletion.
  }
}
