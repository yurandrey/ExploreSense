package app.organicmaps.workspace;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import java.util.HashSet;
import java.util.Set;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import app.organicmaps.backup.LocalBackupDocuments;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Explicitly create or connect a local workspace. No implicit initialization
 * of an existing/nonempty folder and no recovery by guessing an identity. */
public final class SafWorkspace
{
  private static final String[] COLUMNS = {
      Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE
  };
  private static final String REVISIONS = "revisions";
  private final Context context;
  private final ContentResolver resolver;
  private final Uri tree, root;
  private final UUID id;
  private final Uri revisionDirectory;

  private static final class Entry
  {
    final Uri uri;
    final String name, mime;
    Entry(Uri uri, String name, String mime) { this.uri = uri; this.name = name; this.mime = mime; }
  }

  private SafWorkspace(Context context, Uri tree, UUID expected, boolean create) throws IOException
  {
    if (!LocalBackupDocuments.isLocal(tree) || !DocumentsContract.isTreeUri(tree))
      throw new IOException("Select a local document tree");
    this.context = context.getApplicationContext();
    resolver = this.context.getContentResolver();
    this.tree = tree;
    root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
    checkGrant();
    UUID initialized = create ? initializeEmpty() : expected;
    List<Entry> entries = children();
    id = marker(entries).id();
    if (initialized != null && !initialized.equals(id)) throw new IOException("Wrong workspace folder");
    revisionDirectory = revisionDirectory(entries);
    verify();
  }

  /** Called only after an explicit Android folder picker selection. */
  public static void takeGrant(Context context, Uri tree, int returnedFlags) throws IOException
  {
    int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    if (!LocalBackupDocuments.isLocal(tree) || !DocumentsContract.isTreeUri(tree) ||
        (returnedFlags & flags) != flags)
      throw new IOException("Local read/write folder required");
    try { context.getContentResolver().takePersistableUriPermission(tree, flags); }
    catch (RuntimeException ex) { throw new IOException("Cannot retain workspace permission", ex); }
  }

  public static SafWorkspace create(Context context, Uri tree) throws IOException
  {
    return new SafWorkspace(context, tree, null, true);
  }

  public static SafWorkspace open(Context context, Uri tree, UUID expected) throws IOException
  {
    return new SafWorkspace(context, tree, expected, false);
  }

  public UUID id() { return id; }
  public Uri tree() { return tree; }
  Uri revisionDirectory() { return revisionDirectory; }

  private void checkGrant() throws IOException
  {
    for (UriPermission permission : resolver.getPersistedUriPermissions())
      if (tree.equals(permission.getUri()) && permission.isReadPermission() && permission.isWritePermission())
        return;
    throw new IOException("Workspace folder permission missing");
  }

  /** A provider may return a non-null cursor containing only a partial list.
   * Never infer absence or authorize a write from such a response. */
  public static void requireCompleteCursor(Cursor cursor) throws IOException
  {
    if (cursor == null) throw new IOException("Missing provider result");
    Bundle extras = cursor.getExtras();
    if (extras != null &&
        (extras.getBoolean(DocumentsContract.EXTRA_LOADING, false) ||
         extras.containsKey(DocumentsContract.EXTRA_ERROR)))
      throw new IOException("Incomplete provider result");
  }

  private List<Entry> children() throws IOException
  {
    checkGrant();
    Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(root));
    List<Entry> result = new ArrayList<>();
    Set<String> names = new HashSet<>(), ids = new HashSet<>();
    try (Cursor cursor = resolver.query(children, COLUMNS, null, null, null))
    {
      requireCompleteCursor(cursor);
      while (cursor.moveToNext())
      {
        if (result.size() >= 30000) throw new IOException("Workspace directory limit");
        String name = cursor.getString(1), document = cursor.getString(0), mime = cursor.getString(2);
        if (name == null || document == null || mime == null ||
            document.equals(DocumentsContract.getDocumentId(root)) ||
            !names.add(name) || !ids.add(document))
          throw new IOException("Ambiguous workspace entry");
        result.add(new Entry(DocumentsContract.buildDocumentUriUsingTree(tree, document), name, mime));
      }
      requireCompleteCursor(cursor);
    }
    catch (RuntimeException ex) { throw new IOException("Cannot access workspace folder", ex); }
    return result;
  }

  private WorkspaceManifest marker(List<Entry> entries) throws IOException
  {
    Entry found = null;
    for (Entry entry : entries)
      if (WorkspaceManifest.looksLikeMarker(entry.name))
      {
        // An interrupted marker or duplicate cannot be guessed away.
        if (found != null || Document.MIME_TYPE_DIR.equals(entry.mime))
          throw new IOException("Ambiguous workspace identity");
        found = entry;
      }
    if (found == null) throw new IOException("Workspace identity missing");
    try (InputStream in = resolver.openInputStream(found.uri))
    {
      if (in == null) throw new IOException("Cannot read workspace identity");
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      byte[] buffer = new byte[128];
      int count;
      while ((count = in.read(buffer)) != -1)
      {
        if (count > 128 - bytes.size()) throw new IOException("Workspace identity too large");
        bytes.write(buffer, 0, count);
      }
      return WorkspaceManifest.decode(found.name, bytes.toByteArray());
    }
    catch (RuntimeException ex) { throw new IOException("Workspace identity read failed", ex); }
  }

  private Uri revisionDirectory(List<Entry> entries) throws IOException
  {
    Uri found = null;
    for (Entry entry : entries)
      if (REVISIONS.equalsIgnoreCase(entry.name))
      {
        if (!REVISIONS.equals(entry.name) || found != null || !Document.MIME_TYPE_DIR.equals(entry.mime))
          throw new IOException("Ambiguous revision directory");
        found = entry.uri;
      }
    if (found == null) throw new IOException("Workspace revision directory missing");
    return found;
  }

  private static Entry exactEntry(List<Entry> entries, String name) throws IOException
  {
    Entry found = null;
    for (Entry entry : entries)
      if (name.equalsIgnoreCase(entry.name))
      {
        if (found != null || !name.equals(entry.name))
          throw new IOException("Ambiguous workspace path");
        found = entry;
      }
    return found;
  }

  private static Entry requireNew(List<Entry> before, List<Entry> after,
      String name, Uri created, boolean directory) throws IOException
  {
    Entry entry = exactEntry(after, name);
    if (created == null || exactEntry(before, name) != null || entry == null ||
        !created.equals(entry.uri) || directory != Document.MIME_TYPE_DIR.equals(entry.mime))
      throw new IOException("Workspace creation identity mismatch");
    for (Entry old : before)
      if (created.equals(old.uri)) throw new IOException("Provider reused existing workspace document");
    return entry;
  }

  private void requireEmpty(Uri uri) throws IOException
  {
    try (InputStream in = resolver.openInputStream(uri))
    {
      if (in == null || in.read() != -1) throw new IOException("New workspace file is not empty");
    }
    catch (RuntimeException ex) { throw new IOException("Cannot inspect new workspace file", ex); }
  }

  private UUID initializeEmpty() throws IOException
  {
    if (!children().isEmpty()) throw new IOException("Create workspace in an empty folder");
    WorkspaceManifest manifest = new WorkspaceManifest(UUID.randomUUID());
    try
    {
      List<Entry> empty = children();
      if (!empty.isEmpty()) throw new IOException("Workspace folder changed");
      Uri directory = DocumentsContract.createDocument(resolver, root, Document.MIME_TYPE_DIR, REVISIONS);
      List<Entry> before = children();
      requireNew(empty, before, REVISIONS, directory, true);
      if (before.size() != 1) throw new IOException("Workspace folder changed");
      Uri file = DocumentsContract.createDocument(resolver, root, "application/octet-stream", manifest.filename());
      List<Entry> after = children();
      requireNew(before, after, manifest.filename(), file, false);
      if (after.size() != 2 || !directory.equals(revisionDirectory(after)))
        throw new IOException("Workspace folder changed");
      requireEmpty(file);
      after = children();
      requireNew(before, after, manifest.filename(), file, false);
      if (after.size() != 2 || !directory.equals(revisionDirectory(after)))
        throw new IOException("Workspace folder changed");
      requireEmpty(file);
      try (OutputStream out = resolver.openOutputStream(file, "wt"))
      {
        if (out == null) throw new IOException("Cannot write workspace identity");
        out.write(manifest.encode());
        out.flush();
      }
      after = children();
      requireNew(before, after, manifest.filename(), file, false);
      if (after.size() != 2 || !directory.equals(revisionDirectory(after)) ||
          !manifest.id().equals(marker(after).id())) throw new IOException("Workspace creation not verified");
    }
    catch (RuntimeException ex) { throw new IOException("Workspace creation failed", ex); }
    // Never delete files on failure; interrupted creation requires explicit recovery.
    return manifest.id();
  }

  /** Revalidate binding before each shared scan/publication. Never follow a
   * replaced root to a different workspace or redirect a cached history. */
  void verify() throws IOException
  {
    List<Entry> entries = children();
    if (!id.equals(marker(entries).id()) || !revisionDirectory.equals(revisionDirectory(entries)))
      throw new IOException("Workspace binding changed");
  }

  private Entry availabilityFile(List<Entry> entries, UUID device) throws IOException
  {
    String name = AvailabilityReport.filename(device);
    Entry found = null;
    for (Entry entry : entries)
      if (entry.name.startsWith("availability-" + device))
      {
        if (found != null || !name.equals(entry.name) || Document.MIME_TYPE_DIR.equals(entry.mime))
          throw new IOException("Ambiguous availability file");
        found = entry;
      }
    return found;
  }

  private AvailabilityReport readAvailabilityFile(Entry entry, UUID device) throws IOException
  {
    if (entry == null) return null;
    try (InputStream in = resolver.openInputStream(entry.uri))
    {
      if (in == null) throw new IOException("Cannot read availability");
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      byte[] buffer = new byte[4096];
      int count;
      while ((count = in.read(buffer)) != -1)
      {
        if (count > AvailabilityReport.MAX_BYTES - bytes.size()) throw new IOException("Availability size limit");
        bytes.write(buffer, 0, count);
      }
      return AvailabilityReport.decode(bytes.toByteArray(), id, device);
    }
    catch (RuntimeException ex) { throw new IOException("Availability read failed", ex); }
  }

  /** Read bounded advisory reports. An unavailable or corrupt report is unknown,
   * not a missing map, and never blocks the authoritative revision history. */
  public java.util.Map<UUID, AvailabilityReport> readAvailability(List<WorkspaceDeviceRecord.Entry> devices)
      throws IOException
  {
    verify();
    List<Entry> files = children();
    java.util.Map<UUID, AvailabilityReport> reports = new java.util.HashMap<>();
    int inspected = 0, total = 0;
    for (WorkspaceDeviceRecord.Entry device : devices)
    {
      if (device.state != WorkspaceHistory.State.LIVE) continue;
      if (++inspected > 128) break;
      try
      {
        AvailabilityReport report = readAvailabilityFile(availabilityFile(files, device.id), device.id);
        if (report != null && total + report.entries.size() <= 100000)
        {
          reports.put(device.id, report);
          total += report.entries.size();
        }
      }
      catch (IOException ignored) {}
    }
    verify();
    return java.util.Collections.unmodifiableMap(reports);
  }

  /** Only the local registered device may write its advisory snapshot.
   * In-place provider writes can be observed partially; checksum rejects them.
   * No history or user data is replaced, and no removal depends on these files. */
  public void publishAvailability(AvailabilityReport report) throws IOException
  {
    verify();
    if (!id.equals(report.workspace) || !device("Device").id().equals(report.device))
      throw new IOException("Wrong availability owner");
    List<Entry> before = children();
    Entry entry = availabilityFile(before, report.device);
    AvailabilityReport previous = null;
    try { previous = readAvailabilityFile(entry, report.device); }
    catch (IOException ignored) {}
    if (!report.shouldPublish(previous)) return;
    try
    {
      if (entry == null)
      {
        Uri created = DocumentsContract.createDocument(resolver, root, "application/octet-stream",
            AvailabilityReport.filename(report.device));
        entry = requireNew(before, children(), AvailabilityReport.filename(report.device), created, false);
        requireEmpty(entry.uri);
      }
      verify();
      Entry current = availabilityFile(children(), report.device);
      if (current == null || !entry.uri.equals(current.uri))
        throw new IOException("Availability document changed");
      byte[] encoded = report.encode();
      try (OutputStream out = resolver.openOutputStream(entry.uri, "wt"))
      {
        if (out == null) throw new IOException("Cannot publish availability");
        out.write(encoded);
        out.flush();
      }
      current = availabilityFile(children(), report.device);
      if (current == null || !entry.uri.equals(current.uri))
        throw new IOException("Availability document changed");
      AvailabilityReport checked = readAvailabilityFile(current, report.device);
      if (checked == null || !java.util.Arrays.equals(encoded, checked.encode()))
        throw new IOException("Availability publication not verified");
      verify();
    }
    catch (RuntimeException ex) { throw new IOException("Availability publication failed", ex); }
  }

  private Uri findMarkdownDirectory(List<Entry> entries) throws IOException
  {
    Uri found = null;
    for (Entry entry : entries)
      if ("notes".equalsIgnoreCase(entry.name))
      {
        if (!"notes".equals(entry.name) || found != null || !Document.MIME_TYPE_DIR.equals(entry.mime))
          throw new IOException("Ambiguous Markdown directory");
        found = entry.uri;
      }
    return found;
  }

  /** Read-only check; wrong type or case-ambiguous directory is an error. */
  public boolean hasMarkdownVault() throws IOException
  {
    verify();
    Uri first = findMarkdownDirectory(children());
    verify();
    if (!java.util.Objects.equals(first, findMarkdownDirectory(children())))
      throw new IOException("Markdown directory changed");
    return first != null;
  }

  Uri markdownDirectory() throws IOException
  {
    verify();
    Uri found = findMarkdownDirectory(children());
    if (found == null) throw new IOException("Markdown directory missing");
    return found;
  }

  /** Explicit setup only. Never replace an existing file or adopt its notes. */
  public SafMarkdownVault createMarkdownVault() throws IOException
  {
    verify();
    List<Entry> before = children();
    if (findMarkdownDirectory(before) == null)
    {
      try
      {
        Uri created = DocumentsContract.createDocument(resolver, root, Document.MIME_TYPE_DIR, "notes");
        requireNew(before, children(), "notes", created, true);
        if (!created.equals(markdownDirectory()))
          throw new IOException("Markdown directory creation not verified");
      }
      catch (RuntimeException ex) { throw new IOException("Cannot create Markdown directory", ex); }
    }
    return openMarkdownVault();
  }

  public SafMarkdownVault openMarkdownVault() throws IOException
  {
    return new SafMarkdownVault(context, this, markdownDirectory());
  }

  private Uri findImageDirectory(List<Entry> entries) throws IOException
  {
    Uri found=null;
    for(Entry entry:entries)
      if("note-images".equalsIgnoreCase(entry.name))
      {
        if(!"note-images".equals(entry.name) || found!=null ||
            !Document.MIME_TYPE_DIR.equals(entry.mime) || entry.uri.equals(root) ||
            entry.uri.equals(revisionDirectory))
          throw new IOException("Ambiguous workspace image directory");
        found=entry.uri;
      }
    if(found!=null)
      for(Entry entry:entries)
        if(found.equals(entry.uri) && !"note-images".equals(entry.name))
          throw new IOException("Image directory aliases another document");
    return found;
  }

  /** Dedicated immutable image transport, separate from editable notes. */
  Uri imageDirectory(boolean create) throws IOException
  {
    verify();
    List<Entry> before=children();
    Uri found=findImageDirectory(before);
    if(found==null && create)
    {
      try
      {
        Uri created=DocumentsContract.createDocument(resolver,root,Document.MIME_TYPE_DIR,"note-images");
        found=findImageDirectory(children());
        if(created==null || !created.equals(found))
          throw new IOException("Image directory creation not verified");
        for(Entry entry:before)
          if(entry.uri.equals(created)) throw new IOException("Provider reused existing document");
      }
      catch(RuntimeException ex) { throw new IOException("Cannot create image directory",ex); }
    }
    verify();
    if(!java.util.Objects.equals(found,findImageDirectory(children())))
      throw new IOException("Image directory changed");
    return found;
  }

  public WorkspaceReplica replica() throws IOException
  {
    verify();
    File root = new File(context.getNoBackupFilesDir(), "exploresense-workspaces");
    File local = new File(new File(root, id.toString()), "known");
    return new WorkspaceReplica(new PrivateRevisionStore(local), new SafRevisionStore(context, this));
  }

  public WorkspaceDeviceIdentity device(String initialName) throws IOException
  {
    verify();
    return WorkspaceDeviceIdentity.open(context, id, initialName);
  }

  public void registerDevice(String initialName) throws IOException
  {
    WorkspaceDeviceIdentity device = device(initialName);
    WorkspaceReplica replica = replica();
    WorkspaceRevision registration = WorkspaceDeviceRecord.registration(replica.refresh(), device.id(), device.name());
    if (registration != null) replica.publish(registration);
  }

  /** Rename privately first; publication failure retains the name for explicit retry. */
  public void renameDevice(String name) throws IOException
  {
    verify();
    WorkspaceDeviceIdentity.rename(context, id, name);
    registerDevice(name);
  }
}
