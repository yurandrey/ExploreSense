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

/** Bounded scan, explicit first creation and reviewed staged body replacement
 * in the selected workspace's editable notes tree. No document IDs are
 * interpreted as filesystem paths. No attachment writes or deletion. */
public final class SafMarkdownVault
{
  private static final String[] COLUMNS = {
      Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE
  };
  private static final int MAX_ENTRIES = 30000;
  private static final long MAX_BYTES = WorkspaceMarkdownInventory.MAX_BYTES;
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
      SafWorkspace.requireCompleteCursor(cursor);
      while (cursor.moveToNext())
      {
        if (++scan.entries > MAX_ENTRIES) throw new IOException("Markdown tree entry limit");
        String id = cursor.getString(0), name = cursor.getString(1), mime = cursor.getString(2);
        if (id == null || name == null || mime == null ||
            id.equals(DocumentsContract.getDocumentId(parent)) || !scan.documents.add(id) || !names.add(name))
          throw new IOException("Ambiguous Markdown tree");
        entries.add(new Child(id, name, mime));
      }
      SafWorkspace.requireCompleteCursor(cursor);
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
      SafWorkspace.requireCompleteCursor(cursor);
      while (cursor.moveToNext())
      {
        if (result.size() >= MAX_ENTRIES) throw new IOException("Markdown directory limit");
        String id = cursor.getString(0), name = cursor.getString(1), mime = cursor.getString(2);
        if (id == null || name == null || mime == null ||
            id.equals(DocumentsContract.getDocumentId(parent)) || !ids.add(id) || !names.add(name))
          throw new IOException("Ambiguous Markdown directory");
        result.add(new Child(id, name, mime));
      }
      SafWorkspace.requireCompleteCursor(cursor);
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
    return folder(path, create, false);
  }

  private Uri folder(String path, boolean create, boolean allowAbsent) throws IOException
  {
    WorkspaceMarkdownFile.requireFolder(path);
    Uri parent = directory;
    Set<Uri> visited = new HashSet<>();
    visited.add(parent);
    if (path.isEmpty()) return parent;
    for (String part : path.split("/", -1))
    {
      Child child = named(directChildren(parent), part);
      if (child == null)
      {
        if (!create)
        {
          if (allowAbsent) return null;
          throw new IOException("Markdown folder missing");
        }
        parent = createChild(parent, part, Document.MIME_TYPE_DIR);
      }
      else
      {
        if (!Document.MIME_TYPE_DIR.equals(child.mime)) throw new IOException("Markdown folder occupied");
        parent = uri(child);
      }
      if (!visited.add(parent)) throw new IOException("Markdown folder cycle");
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
    if (read(created, WorkspaceMarkdownFile.MAX_BYTES).length != 0)
      throw new IOException("New Markdown document changed before write");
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

  private byte[] readNamed(Uri parent, String name) throws IOException
  {
    Child child = named(directChildren(parent), name);
    if (child == null) return null;
    if (Document.MIME_TYPE_DIR.equals(child.mime)) throw new IOException("Markdown artifact is a directory");
    return read(uri(child), WorkspaceMarkdownFile.MAX_BYTES);
  }

  /** Read every known outstanding intent's artifacts without modifying any.
   * Unexpected provider-renamed siblings in the expected folder block review. */
  java.util.Map<String, WorkspaceMarkdownPendingRecovery.Observation> observePendingArtifacts(
      WorkspaceMarkdownPendingRecovery.Plan plan) throws IOException
  {
    verify();
    var result = new java.util.TreeMap<String, WorkspaceMarkdownPendingRecovery.Observation>();
    for (var artifact : plan.artifacts)
    {
      Uri source = folder(artifact.folder, false, true);
      Uri destination = folder(artifact.stageFolder, false, true);
      for (Uri parent : new Uri[] {source, destination})
        if (parent != null)
          for (Child child : directChildren(parent))
            if (child.name.toLowerCase(java.util.Locale.ROOT).contains(artifact.intent.id()) &&
                !(parent.equals(destination) && child.name.equals(artifact.stage)) &&
                !(parent.equals(source) && child.name.equals(artifact.backup)))
              throw new IOException("Unexpected pending Markdown artifact name");
      // A non-Markdown directory with a managed filename is also occupied;
      // the Markdown inventory alone cannot exclude that collision.
      if ((artifact.oldPathAbsent && source != null &&
           named(directChildren(source), artifact.oldName) != null) ||
          (artifact.newPathAbsent && destination != null &&
           named(directChildren(destination), artifact.newName) != null))
        throw new IOException("Pending relocation path occupied");
      byte[] stage = destination == null ? null : readNamed(destination, artifact.stage);
      byte[] backup = source == null ? null : readNamed(source, artifact.backup);
      if (!java.util.Objects.equals(source, folder(artifact.folder, false, true)) ||
          !java.util.Objects.equals(destination, folder(artifact.stageFolder, false, true)))
        throw new IOException("Pending Markdown artifact folder changed");
      result.put(artifact.intent.id(), new WorkspaceMarkdownPendingRecovery.Observation(stage, backup));
    }
    verify();
    return java.util.Collections.unmodifiableMap(result);
  }

  private WorkspaceMarkdownRestore.Phase readRestorePhase(Uri parent,
      WorkspaceMarkdownRestore.Plan plan, WorkspaceRevision intent) throws IOException
  {
    for (Child child : directChildren(parent))
      if (child.name.toLowerCase(java.util.Locale.ROOT).contains(intent.id()) &&
          !child.name.equals(WorkspaceMarkdownUpdateJournal.stageName(intent)) &&
          !child.name.equals(WorkspaceMarkdownUpdateJournal.backupName(intent)))
        throw new IOException("Unexpected Markdown restore artifact name");
    return WorkspaceMarkdownRestore.phase(readNamed(parent, plan.name),
        readNamed(parent, WorkspaceMarkdownUpdateJournal.stageName(intent)),
        readNamed(parent, WorkspaceMarkdownUpdateJournal.backupName(intent)), plan.note);
  }

  WorkspaceMarkdownRestore.Phase restorePhase(WorkspaceMarkdownRestore.Plan plan,
      WorkspaceRevision intent) throws IOException
  {
    verify();
    Uri parent = folder(plan.note.folder, false, true);
    var phase = parent == null ? WorkspaceMarkdownRestore.Phase.ABSENT : readRestorePhase(parent, plan, intent);
    var files = scan();
    Uri after = folder(plan.note.folder, false, true);
    if (!java.util.Objects.equals(parent, after) ||
        (after != null && phase != readRestorePhase(after, plan, intent)))
      throw new IOException("Markdown restore artifacts changed");
    if (phase == WorkspaceMarkdownRestore.Phase.RESTORED && !plan.after.sameFiles(files) ||
        WorkspaceMarkdownRestore.canCancel(phase) && !plan.before.sameFiles(files))
      throw new IOException("Markdown restore inventory changed");
    verify();
    return phase;
  }

  /** Stage first and promote only to an observed empty destination.
   * Recovery never truncates an existing stage or managed document. */
  WorkspaceMarkdownInventory restoreMissing(WorkspaceMarkdownRestore.Plan plan, WorkspaceRevision intent,
      WorkspaceMarkdownRestore.Phase reviewedPhase, ActiveWorkspace.CheckedAction guard) throws IOException
  {
    if (reviewedPhase != WorkspaceMarkdownRestore.Phase.ABSENT &&
        reviewedPhase != WorkspaceMarkdownRestore.Phase.STAGED)
      throw new IOException("Markdown restore phase cannot be resumed");
    guard.run();
    if (restorePhase(plan, intent) != reviewedPhase) throw new IOException("Markdown restore review changed");
    Uri parent = folder(plan.note.folder, reviewedPhase == WorkspaceMarkdownRestore.Phase.ABSENT);
    if (restorePhase(plan, intent) != reviewedPhase) throw new IOException("Markdown restore review changed");
    String stage = WorkspaceMarkdownUpdateJournal.stageName(intent);
    byte[] expected = plan.note.text.getBytes(StandardCharsets.UTF_8);
    if (reviewedPhase == WorkspaceMarkdownRestore.Phase.ABSENT)
    {
      guard.run();
      if (restorePhase(plan, intent) != reviewedPhase) throw new IOException("Markdown restore source changed");
      Uri created = createChild(parent, stage, "application/octet-stream");
      guard.run();
      Child current = named(directChildren(parent), stage);
      if (!parent.equals(folder(plan.note.folder, false)) || current == null ||
          !created.equals(uri(current)) || read(created, WorkspaceMarkdownFile.MAX_BYTES).length != 0)
        throw new IOException("Markdown restore stage changed");
      try (OutputStream out = resolver.openOutputStream(created, "wt"))
      {
        if (out == null) throw new IOException("Cannot write Markdown restore stage");
        out.write(expected);
        out.flush();
      }
      catch (RuntimeException ex) { throw new IOException("Markdown restore write failed", ex); }
    }
    guard.run();
    if (restorePhase(plan, intent) != WorkspaceMarkdownRestore.Phase.STAGED ||
        !parent.equals(folder(plan.note.folder, false)))
      throw new IOException("Markdown restore stage not verified");
    renameChild(parent, stage, plan.name, expected);
    return verifyRestored(plan, intent);
  }

  WorkspaceMarkdownInventory verifyRestored(WorkspaceMarkdownRestore.Plan plan,
      WorkspaceRevision intent) throws IOException
  {
    if (restorePhase(plan, intent) != WorkspaceMarkdownRestore.Phase.RESTORED)
      throw new IOException("Markdown restore not verified");
    var files = scan();
    if (!plan.after.sameFiles(files) || restorePhase(plan, intent) != WorkspaceMarkdownRestore.Phase.RESTORED)
      throw new IOException("Markdown restored file changed");
    return files;
  }

  private WorkspaceMarkdownUpdate.Phase readMovePhase(Uri source, Uri destination,
      WorkspaceMarkdownMove.Plan plan, WorkspaceRevision intent) throws IOException
  {
    String stage = WorkspaceMarkdownUpdateJournal.stageName(intent);
    String backup = WorkspaceMarkdownUpdateJournal.backupName(intent);
    for (Uri parent : new Uri[] {source, destination})
      if (parent != null)
        for (Child child : directChildren(parent))
          if (child.name.toLowerCase(java.util.Locale.ROOT).contains(intent.id()) &&
              !(parent.equals(source) && child.name.equals(backup)) &&
              !(parent.equals(destination) && child.name.equals(stage)))
            throw new IOException("Unexpected Markdown move artifact");
    return WorkspaceMarkdownMove.phase(readNamed(source, plan.oldName),
        destination == null ? null : readNamed(destination, plan.newName),
        destination == null ? null : readNamed(destination, stage), readNamed(source, backup), plan);
  }

  WorkspaceMarkdownUpdate.Phase movePhase(WorkspaceMarkdownMove.Plan plan,
      WorkspaceRevision intent) throws IOException
  {
    verify();
    Uri source = folder(plan.previous.folder, false);
    Uri destination = folder(plan.desired.folder, false, true);
    var phase = readMovePhase(source, destination, plan, intent);
    var files = scan();
    if (!source.equals(folder(plan.previous.folder, false)) ||
        !java.util.Objects.equals(destination, folder(plan.desired.folder, false, true)) ||
        phase != readMovePhase(source, destination, plan, intent))
      throw new IOException("Markdown move artifacts changed");
    switch (phase)
    {
      case INITIAL:
      case STAGED:
      case STAGE_INCOMPLETE:
        if (!plan.before.sameFiles(files)) throw new IOException("Markdown move inventory changed");
        break;
      case BACKED_UP:
      case BACKUP_ONLY:
        if (!plan.withoutOriginal.sameFiles(files)) throw new IOException("Markdown move inventory changed");
        break;
      case PROMOTED:
        if (!plan.after.sameFiles(files)) throw new IOException("Markdown move inventory changed");
        break;
      default: break;
    }
    verify();
    return phase;
  }

  /** Stage in the destination folder; retain the old document in its
   * original folder. No provider cross-folder move or document deletion. */
  WorkspaceMarkdownInventory resumeMove(WorkspaceMarkdownMove.Plan plan, WorkspaceRevision intent,
      WorkspaceMarkdownUpdate.Phase reviewedPhase, ActiveWorkspace.CheckedAction guard) throws IOException
  {
    if (!WorkspaceMarkdownUpdate.recoveryActions(reviewedPhase).contains(
        WorkspaceMarkdownUpdate.RecoveryAction.RESUME))
      throw new IOException("Markdown move cannot be resumed");
    guard.run();
    if (movePhase(plan, intent) != reviewedPhase) throw new IOException("Markdown move review changed");
    Uri source = folder(plan.previous.folder, false);
    Uri destination = folder(plan.desired.folder, reviewedPhase == WorkspaceMarkdownUpdate.Phase.INITIAL);
    if (movePhase(plan, intent) != reviewedPhase) throw new IOException("Markdown move paths changed");
    String stage = WorkspaceMarkdownUpdateJournal.stageName(intent);
    String backup = WorkspaceMarkdownUpdateJournal.backupName(intent);
    byte[] old = plan.previous.text.getBytes(StandardCharsets.UTF_8);
    byte[] next = plan.desired.text.getBytes(StandardCharsets.UTF_8);
    if (reviewedPhase == WorkspaceMarkdownUpdate.Phase.INITIAL)
    {
      guard.run();
      if (movePhase(plan, intent) != reviewedPhase ||
          !destination.equals(folder(plan.desired.folder, false)))
        throw new IOException("Markdown move staging changed");
      Uri staged = createChild(destination, stage, "application/octet-stream");
      guard.run();
      Child current = named(directChildren(destination), stage);
      if (!destination.equals(folder(plan.desired.folder, false)) || current == null ||
          !staged.equals(uri(current)) || read(staged, WorkspaceMarkdownFile.MAX_BYTES).length != 0)
        throw new IOException("Markdown move stage identity changed");
      try (OutputStream out = resolver.openOutputStream(staged, "wt"))
      {
        if (out == null) throw new IOException("Cannot write Markdown move stage");
        out.write(next);
        out.flush();
      }
      catch (RuntimeException ex) { throw new IOException("Markdown move write failed", ex); }
    }
    if (reviewedPhase != WorkspaceMarkdownUpdate.Phase.BACKED_UP)
    {
      guard.run();
      if (movePhase(plan, intent) != WorkspaceMarkdownUpdate.Phase.STAGED ||
          !source.equals(folder(plan.previous.folder, false)) ||
          !destination.equals(folder(plan.desired.folder, false)))
        throw new IOException("Markdown move backup source changed");
      renameChild(source, plan.oldName, backup, old);
    }
    guard.run();
    if (movePhase(plan, intent) != WorkspaceMarkdownUpdate.Phase.BACKED_UP ||
        !source.equals(folder(plan.previous.folder, false)) ||
        !destination.equals(folder(plan.desired.folder, false)))
      throw new IOException("Markdown move promotion source changed");
    renameChild(destination, stage, plan.newName, next);
    return verifyMoved(plan, intent);
  }

  WorkspaceMarkdownInventory verifyMoved(WorkspaceMarkdownMove.Plan plan, WorkspaceRevision intent)
      throws IOException
  {
    if (movePhase(plan, intent) != WorkspaceMarkdownUpdate.Phase.PROMOTED)
      throw new IOException("Markdown move not verified");
    var files = scan();
    if (!plan.after.sameFiles(files) || movePhase(plan, intent) != WorkspaceMarkdownUpdate.Phase.PROMOTED)
      throw new IOException("Markdown moved file changed");
    return files;
  }

  WorkspaceMarkdownInventory cancelMove(WorkspaceMarkdownMove.Plan plan, WorkspaceRevision intent,
      WorkspaceMarkdownUpdate.Phase reviewedPhase, ActiveWorkspace.CheckedAction guard) throws IOException
  {
    if (!WorkspaceMarkdownUpdate.recoveryActions(reviewedPhase).contains(
        WorkspaceMarkdownUpdate.RecoveryAction.CANCEL))
      throw new IOException("Markdown move cannot be cancelled");
    guard.run();
    if (movePhase(plan, intent) != reviewedPhase) throw new IOException("Markdown move review changed");
    Uri source = folder(plan.previous.folder, false);
    if (reviewedPhase == WorkspaceMarkdownUpdate.Phase.BACKED_UP ||
        reviewedPhase == WorkspaceMarkdownUpdate.Phase.BACKUP_ONLY)
    {
      guard.run();
      if (movePhase(plan, intent) != reviewedPhase || !source.equals(folder(plan.previous.folder, false)))
        throw new IOException("Markdown move backup changed");
      renameChild(source, WorkspaceMarkdownUpdateJournal.backupName(intent), plan.oldName,
          plan.previous.text.getBytes(StandardCharsets.UTF_8));
    }
    return verifyMoveCancelled(plan, intent);
  }

  WorkspaceMarkdownInventory verifyMoveCancelled(WorkspaceMarkdownMove.Plan plan, WorkspaceRevision intent)
      throws IOException
  {
    var phase = movePhase(plan, intent);
    if (phase != WorkspaceMarkdownUpdate.Phase.INITIAL && phase != WorkspaceMarkdownUpdate.Phase.STAGED &&
        phase != WorkspaceMarkdownUpdate.Phase.STAGE_INCOMPLETE)
      throw new IOException("Markdown move original not restored");
    var files = scan();
    if (!plan.before.sameFiles(files) || movePhase(plan, intent) != phase)
      throw new IOException("Markdown move cancellation changed");
    return files;
  }

  /** Observe every deletion intent referenced by the reviewed branches.
   * The original path must agree with the reviewed state, including
   * directory-name collisions not represented in the Markdown scan. */
  java.util.Map<String, WorkspaceMarkdownPendingRecovery.Observation> observeDeletionConflict(
      WorkspaceMarkdownDelete.ConflictPlan review) throws IOException
  {
    verify();
    var plan = review.plan;
    Uri parent = folder(plan.previous.folder, false);
    byte[] original = readNamed(parent, plan.name);
    byte[] expected = plan.previous.text.getBytes(StandardCharsets.UTF_8);
    if (review.retired ? original != null : !Arrays.equals(original, expected))
      throw new IOException("Deletion conflict original changed");
    var result = new java.util.TreeMap<String, WorkspaceMarkdownPendingRecovery.Observation>();
    var children = directChildren(parent);
    for (var intent : review.intents)
    {
      String stage = WorkspaceMarkdownUpdateJournal.stageName(intent);
      String backup = WorkspaceMarkdownUpdateJournal.backupName(intent);
      for (Child child : children)
        if (child.name.toLowerCase(java.util.Locale.ROOT).contains(intent.id()) &&
            !child.name.equals(stage) && !child.name.equals(backup))
          throw new IOException("Unexpected deletion artifact name");
      result.put(intent.id(), new WorkspaceMarkdownPendingRecovery.Observation(
          readNamed(parent, stage), readNamed(parent, backup)));
    }
    if (!parent.equals(folder(plan.previous.folder, false)) ||
        !Arrays.equals(original, readNamed(parent, plan.name)))
      throw new IOException("Deletion conflict folder or original changed");
    verify();
    return java.util.Collections.unmodifiableMap(result);
  }

  private WorkspaceMarkdownDelete.Phase readDeletePhase(Uri parent,
      WorkspaceMarkdownDelete.Plan plan, WorkspaceRevision intent) throws IOException
  {
    String backup = WorkspaceMarkdownUpdateJournal.backupName(intent);
    String stage = WorkspaceMarkdownUpdateJournal.stageName(intent);
    for (Child child : directChildren(parent))
      if (child.name.toLowerCase(java.util.Locale.ROOT).contains(intent.id()) &&
          !child.name.equals(backup) && !child.name.equals(stage))
        throw new IOException("Unexpected Markdown deletion artifact");
    return WorkspaceMarkdownDelete.phase(readNamed(parent, plan.name),
        readNamed(parent, backup), readNamed(parent, stage), plan.previous);
  }

  WorkspaceMarkdownDelete.Phase deletePhase(WorkspaceMarkdownDelete.Plan plan,
      WorkspaceRevision intent) throws IOException
  {
    verify();
    Uri parent = folder(plan.previous.folder, false);
    var phase = readDeletePhase(parent, plan, intent);
    var files = scan();
    if (!parent.equals(folder(plan.previous.folder, false)) ||
        phase != readDeletePhase(parent, plan, intent))
      throw new IOException("Markdown deletion artifacts changed");
    if (phase == WorkspaceMarkdownDelete.Phase.ORIGINAL && !plan.before.sameFiles(files) ||
        phase == WorkspaceMarkdownDelete.Phase.RETIRED && !plan.after.sameFiles(files))
      throw new IOException("Markdown deletion inventory changed");
    verify();
    return phase;
  }

  /** Retirement is a rename to an unused backup name, not a document
   * deletion. Never repeat a rename after an interrupted promotion. */
  WorkspaceMarkdownInventory retireMarkdown(WorkspaceMarkdownDelete.Plan plan,
      WorkspaceRevision intent, ActiveWorkspace.CheckedAction guard) throws IOException
  {
    guard.run();
    Uri parent = folder(plan.previous.folder, false);
    if (deletePhase(plan, intent) != WorkspaceMarkdownDelete.Phase.ORIGINAL ||
        !parent.equals(folder(plan.previous.folder, false)))
      throw new IOException("Markdown deletion source changed");
    guard.run();
    if (!parent.equals(folder(plan.previous.folder, false)) ||
        readDeletePhase(parent, plan, intent) != WorkspaceMarkdownDelete.Phase.ORIGINAL)
      throw new IOException("Markdown deletion source changed");
    renameChild(parent, plan.name, WorkspaceMarkdownUpdateJournal.backupName(intent),
        plan.previous.text.getBytes(StandardCharsets.UTF_8));
    return verifyRetiredMarkdown(plan, intent);
  }

  WorkspaceMarkdownInventory verifyRetiredMarkdown(WorkspaceMarkdownDelete.Plan plan,
      WorkspaceRevision intent) throws IOException
  {
    if (deletePhase(plan, intent) != WorkspaceMarkdownDelete.Phase.RETIRED)
      throw new IOException("Markdown deletion backup not verified");
    var files = scan();
    if (!plan.after.sameFiles(files) || deletePhase(plan, intent) != WorkspaceMarkdownDelete.Phase.RETIRED)
      throw new IOException("Markdown deletion changed");
    return files;
  }

  WorkspaceMarkdownInventory verifyDeleteCancelled(WorkspaceMarkdownDelete.Plan plan,
      WorkspaceRevision intent) throws IOException
  {
    if (deletePhase(plan, intent) != WorkspaceMarkdownDelete.Phase.ORIGINAL)
      throw new IOException("Markdown deletion cannot be cancelled");
    var files = scan();
    if (!plan.before.sameFiles(files) || deletePhase(plan, intent) != WorkspaceMarkdownDelete.Phase.ORIGINAL)
      throw new IOException("Markdown deletion cancellation changed");
    return files;
  }

  private void requirePhase(Uri parent, WorkspaceMarkdownUpdate.Plan plan,
      WorkspaceRevision intent, WorkspaceMarkdownUpdate.Phase required) throws IOException
  {
    verify();
    if (!parent.equals(folder(plan.previous.folder, false))) throw new IOException("Markdown folder changed");
    if (readPhase(parent, plan, intent) != required)
      throw new IOException("Unexpected Markdown replacement phase");
  }

  private WorkspaceMarkdownUpdate.Phase readPhase(Uri parent, WorkspaceMarkdownUpdate.Plan plan,
      WorkspaceRevision intent) throws IOException
  {
    return WorkspaceMarkdownUpdate.phase(readNamed(parent, plan.name),
        readNamed(parent, WorkspaceMarkdownUpdateJournal.stageName(intent)),
        readNamed(parent, WorkspaceMarkdownUpdateJournal.backupName(intent)), plan.previous, plan.desired);
  }

  /** Double observation of both managed inventory and named artifacts. */
  WorkspaceMarkdownUpdate.Phase replacementPhase(WorkspaceMarkdownUpdate.Plan plan,
      WorkspaceRevision intent) throws IOException
  {
    verify();
    Uri parent = folder(plan.previous.folder, false);
    var first = readPhase(parent, plan, intent);
    var inventory = scan();
    if (!parent.equals(folder(plan.previous.folder, false)) || first != readPhase(parent, plan, intent))
      throw new IOException("Markdown recovery artifacts changed");
    verify();
    switch (first)
    {
      case INITIAL:
      case STAGED:
      case STAGE_INCOMPLETE:
        if (!plan.before.sameFiles(inventory)) throw new IOException("Markdown recovery inventory changed");
        break;
      case BACKED_UP:
      case BACKUP_ONLY:
        if (!plan.withoutOriginal.sameFiles(inventory)) throw new IOException("Markdown recovery inventory changed");
        break;
      case PROMOTED:
        if (!plan.after.sameFiles(inventory)) throw new IOException("Markdown recovery inventory changed");
        break;
      default: break;
    }
    return first;
  }

  /** Verify both source and unoccupied destination by child identity. The
   * provider's rename is not assumed atomic or guaranteed to preserve IDs. */
  private void renameChild(Uri parent, String from, String to, byte[] expected) throws IOException
  {
    verify();
    var entries = directChildren(parent);
    Child source = named(entries, from);
    if (source == null || Document.MIME_TYPE_DIR.equals(source.mime) || named(entries, to) != null ||
        !Arrays.equals(expected, read(uri(source), WorkspaceMarkdownFile.MAX_BYTES)))
      throw new IOException("Markdown rename source or destination changed");
    try
    {
      Uri renamed = DocumentsContract.renameDocument(resolver, uri(source), to);
      if (renamed == null) throw new IOException("Provider could not rename Markdown document");
      var after = directChildren(parent);
      Child result = named(after, to);
      if (named(after, from) != null || result == null ||
          !result.id.equals(DocumentsContract.getDocumentId(renamed)) ||
          Document.MIME_TYPE_DIR.equals(result.mime) ||
          !Arrays.equals(expected, read(uri(result), WorkspaceMarkdownFile.MAX_BYTES)))
        throw new IOException("Markdown rename not verified");
      for (Child old : entries)
        if (!old.id.equals(source.id) && old.id.equals(result.id))
          throw new IOException("Provider reused an existing Markdown document");
      verify();
    }
    catch (RuntimeException ex) { throw new IOException("Markdown rename failed", ex); }
  }

  /** Stage and read back new bytes first; rename the old document to a
   * retained backup, then promote the staged document. Never truncate the
   * original document and never delete any artifact. Only a fresh intent
   * in the same live operation permits mutation; recovery must be reviewed. */
  WorkspaceMarkdownInventory replaceBody(WorkspaceMarkdownUpdate.Plan plan, WorkspaceRevision intent,
      ActiveWorkspace.CheckedAction guard) throws IOException
  {
    return resumeBody(plan, intent, WorkspaceMarkdownUpdate.Phase.INITIAL, guard);
  }

  /** Resume only an explicitly reviewed, exact phase. Never overwrite an
   * existing stage or discard any unknown/partial artifact. */
  WorkspaceMarkdownInventory resumeBody(WorkspaceMarkdownUpdate.Plan plan, WorkspaceRevision intent,
      WorkspaceMarkdownUpdate.Phase reviewedPhase, ActiveWorkspace.CheckedAction guard) throws IOException
  {
    if (!WorkspaceMarkdownUpdate.recoveryActions(reviewedPhase).contains(
        WorkspaceMarkdownUpdate.RecoveryAction.RESUME))
      throw new IOException("Markdown recovery phase cannot be resumed");
    if (replacementPhase(plan, intent) != reviewedPhase)
      throw new IOException("Markdown recovery review changed");
    String stage = WorkspaceMarkdownUpdateJournal.stageName(intent);
    String backup = WorkspaceMarkdownUpdateJournal.backupName(intent);
    byte[] old = plan.previous.text.getBytes(StandardCharsets.UTF_8);
    byte[] next = plan.desired.text.getBytes(StandardCharsets.UTF_8);
    Uri parent = folder(plan.previous.folder, false);
    if (reviewedPhase == WorkspaceMarkdownUpdate.Phase.INITIAL)
    {
      if (!plan.before.sameFiles(scan())) throw new IOException("Markdown inventory changed");
      guard.run();
      requirePhase(parent, plan, intent, WorkspaceMarkdownUpdate.Phase.INITIAL);
      Uri staged = createChild(parent, stage, "application/octet-stream");
      if (read(staged, WorkspaceMarkdownFile.MAX_BYTES).length != 0)
        throw new IOException("Markdown staging document not empty");
      guard.run();
      if (!parent.equals(folder(plan.previous.folder, false))) throw new IOException("Markdown folder changed");
      Child current = named(directChildren(parent), stage);
      if (current == null || !staged.equals(uri(current)) ||
          read(staged, WorkspaceMarkdownFile.MAX_BYTES).length != 0)
        throw new IOException("Markdown staging identity changed");
      try (OutputStream out = resolver.openOutputStream(staged, "wt"))
      {
        if (out == null) throw new IOException("Cannot write Markdown staging document");
        out.write(next);
        out.flush();
      }
      catch (RuntimeException ex) { throw new IOException("Markdown staging write failed", ex); }
    }
    if (reviewedPhase != WorkspaceMarkdownUpdate.Phase.BACKED_UP)
    {
      if (!plan.before.sameFiles(scan())) throw new IOException("Markdown inventory changed before backup");
      guard.run();
      requirePhase(parent, plan, intent, WorkspaceMarkdownUpdate.Phase.STAGED);
      renameChild(parent, plan.name, backup, old);
    }
    if (!plan.withoutOriginal.sameFiles(scan())) throw new IOException("Markdown inventory changed after backup");
    guard.run();
    requirePhase(parent, plan, intent, WorkspaceMarkdownUpdate.Phase.BACKED_UP);
    renameChild(parent, stage, plan.name, next);
    return verifyReplacement(plan, intent);
  }

  /** Restore only an exactly backed-up original, or leave an already
   * intact original untouched. Preserve the staged bytes for inspection. */
  WorkspaceMarkdownInventory cancelBody(WorkspaceMarkdownUpdate.Plan plan, WorkspaceRevision intent,
      WorkspaceMarkdownUpdate.Phase reviewedPhase, ActiveWorkspace.CheckedAction guard) throws IOException
  {
    if (!WorkspaceMarkdownUpdate.recoveryActions(reviewedPhase).contains(
        WorkspaceMarkdownUpdate.RecoveryAction.CANCEL) || replacementPhase(plan, intent) != reviewedPhase)
      throw new IOException("Markdown cancellation review changed");
    Uri parent = folder(plan.previous.folder, false);
    guard.run();
    requirePhase(parent, plan, intent, reviewedPhase);
    if (reviewedPhase == WorkspaceMarkdownUpdate.Phase.BACKED_UP ||
        reviewedPhase == WorkspaceMarkdownUpdate.Phase.BACKUP_ONLY)
      renameChild(parent, WorkspaceMarkdownUpdateJournal.backupName(intent), plan.name,
          plan.previous.text.getBytes(StandardCharsets.UTF_8));
    return verifyCancelled(plan, intent);
  }

  WorkspaceMarkdownInventory verifyCancelled(WorkspaceMarkdownUpdate.Plan plan, WorkspaceRevision intent)
      throws IOException
  {
    var phase = replacementPhase(plan, intent);
    if (phase != WorkspaceMarkdownUpdate.Phase.INITIAL && phase != WorkspaceMarkdownUpdate.Phase.STAGED &&
        phase != WorkspaceMarkdownUpdate.Phase.STAGE_INCOMPLETE)
      throw new IOException("Original Markdown file not restored");
    var files = scan();
    if (!plan.before.sameFiles(files) || replacementPhase(plan, intent) != phase)
      throw new IOException("Markdown cancellation artifacts changed");
    return files;
  }

  /** Verify the promoted document, absence of the staging artifact and
   * retained exact original bytes. No cleanup is performed. */
  WorkspaceMarkdownInventory verifyReplacement(WorkspaceMarkdownUpdate.Plan plan, WorkspaceRevision intent)
      throws IOException
  {
    Uri parent = folder(plan.previous.folder, false);
    requirePhase(parent, plan, intent, WorkspaceMarkdownUpdate.Phase.PROMOTED);
    var observed = scan();
    if (!plan.after.sameFiles(observed)) throw new IOException("Markdown replacement inventory mismatch");
    requirePhase(parent, plan, intent, WorkspaceMarkdownUpdate.Phase.PROMOTED);
    return observed;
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
