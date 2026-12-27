package app.organicmaps.workspace;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/** Read-only vault inventory and three-way classification. A projection
 * baseline is the exact revision actually materialized to the vault, not
 * the ordinary device note checkpoint. This class never publishes or deletes. */
public final class WorkspaceMarkdownInventory
{
  static final long MAX_BYTES = 16L * 1024 * 1024;
  public static final class FileEntry
  {
    public final String folder, name, hash;
    public final int size;
    public final WorkspaceNote note;

    public FileEntry(String folder, String name, byte[] bytes) throws IOException
    {
      WorkspaceMarkdownFile.requireComponent(name);
      if (!WorkspaceMarkdownFile.markdown(name)) throw new IOException("Invalid Markdown path");
      WorkspaceMarkdownFile.requireFolder(folder);
      WorkspaceMarkdownFile.decodeBody(bytes);
      this.folder = folder;
      this.name = name;
      hash = WorkspaceRevision.sha256(bytes);
      size = bytes.length;
      note = WorkspaceMarkdownFile.identity(name) == null ? null :
          WorkspaceMarkdownFile.decode(folder, name, bytes);
    }

    public String path() { return folder.isEmpty() ? name : folder + "/" + name; }
  }

  public enum Action
  {
    UNCHANGED, EXTERNAL_CHANGE, SHARED_CHANGE, CONVERGED, CONFLICT,
    MISSING, UNTRACKED, DUPLICATE, SHARED_DELETED, NEW_SHARED, RESERVED, RECOVERABLE, RETIRED
  }

  public static final class Review
  {
    public final UUID id;
    public final Action action;
    public final List<FileEntry> files;
    public final WorkspaceRevision head;

    private Review(UUID id, Action action, List<FileEntry> files, WorkspaceRevision head)
    {
      this.id = id;
      this.action = action;
      this.files = List.copyOf(files);
      this.head = head;
    }
  }

  public final List<FileEntry> files;
  public final List<FileEntry> unmanaged;
  private final Map<UUID, List<FileEntry>> managed;

  public WorkspaceMarkdownInventory(List<FileEntry> input) throws IOException
  {
    if (input.size() > 10000) throw new IOException("Markdown file count limit");
    Map<String, FileEntry> paths = new TreeMap<>();
    Map<UUID, List<FileEntry>> ids = new TreeMap<>();
    List<FileEntry> ordinary = new ArrayList<>();
    long total = 0;
    for (FileEntry file : input)
    {
      total += file.size;
      if (total > MAX_BYTES) throw new IOException("Markdown inventory size limit");
      if (paths.put(file.path(), file) != null) throw new IOException("Duplicate Markdown path");
      if (file.note == null) ordinary.add(file);
      else ids.computeIfAbsent(file.note.id, unused -> new ArrayList<>()).add(file);
    }
    ids.replaceAll((id, entries) -> List.copyOf(entries));
    managed = Collections.unmodifiableMap(ids);
    files = List.copyOf(paths.values());
    unmanaged = List.copyOf(ordinary);
  }

  /** Content and relative paths must agree across independent scans. */
  public boolean sameFiles(WorkspaceMarkdownInventory other)
  {
    if (files.size() != other.files.size()) return false;
    for (int i = 0; i < files.size(); i++)
    {
      FileEntry a = files.get(i), b = other.files.get(i);
      if (!a.path().equals(b.path()) || !a.hash.equals(b.hash)) return false;
    }
    return true;
  }

  /** Advance only specifically requested projection checkpoints after a
   * verified file observation and a complete revision scan. Initial adoption
   * must be explicitly requested by the caller; matching an unknown filename
   * or a mere absence is never sufficient. No file is changed here. */
  public Map<UUID, String> acknowledgeExact(WorkspaceReplica.Snapshot snapshot,
      Map<UUID, String> projected, Map<UUID, String> requested) throws IOException
  {
    if (requested.size() > 10000) throw new IOException("Markdown checkpoint limit");
    Map<UUID, Review> reviews = new TreeMap<>();
    for (Review item : review(snapshot, projected)) reviews.put(item.id, item);
    Map<UUID, String> next = new TreeMap<>(projected);
    for (Map.Entry<UUID, String> request : requested.entrySet())
    {
      UUID id = request.getKey();
      String revision = request.getValue();
      if (id == null || !WorkspaceRevision.validHash(revision))
        throw new IOException("Invalid Markdown checkpoint request");
      Review item = reviews.get(id);
      if (item == null || item.files.size() != 1 || item.head == null || item.head.deleted() ||
          !item.head.id().equals(revision) ||
          !Arrays.equals(item.files.get(0).note.encode(), item.head.payload()))
        throw new IOException("Markdown projection not verified");
      // A known baseline must advance only along an intact causal history.
      // An unknown UUID can only be acknowledged by an explicit first
      // projection/adoption request with exact bytes and a sole live head.
      if (projected.containsKey(id) && item.action != Action.UNCHANGED && item.action != Action.CONVERGED)
        throw new IOException("Markdown projection baseline diverged");
      if (!projected.containsKey(id) && item.action != Action.UNTRACKED && item.action != Action.RECOVERABLE)
        throw new IOException("Markdown projection not eligible");
      next.put(id, revision);
    }
    if (next.size() > 10000) throw new IOException("Markdown checkpoint limit");
    return Collections.unmodifiableMap(next);
  }

  /** Explicit first materialization of a new shared note. A missing
   * previously projected file must never be recreated by this operation. */
  public WorkspaceNote creationCandidate(WorkspaceReplica.Snapshot snapshot,
      Map<UUID, String> projected, UUID target, String reviewedHead) throws IOException
  {
    return creationCandidate(snapshot, projected, target, reviewedHead, null);
  }

  WorkspaceNote creationCandidate(WorkspaceReplica.Snapshot snapshot, Map<UUID, String> projected,
      UUID target, String reviewedHead, WorkspaceRevision reservation) throws IOException
  {
    if (target == null || !WorkspaceRevision.validHash(reviewedHead))
      throw new IOException("Invalid Markdown creation request");
    if (reservation != null)
      WorkspaceMarkdownProvenance.requireReservation(snapshot, target, reservation, reviewedHead);
    Action required = reservation == null ? Action.NEW_SHARED : Action.RESERVED;
    for (Review item : review(snapshot, projected))
      if (item.id.equals(target) && item.action == required && item.head != null &&
          !item.head.deleted() && item.head.id().equals(reviewedHead))
      {
        WorkspaceNote note = WorkspaceNote.decode(item.head);
        String name = WorkspaceMarkdownFile.filename(note);
        for (FileEntry file : files)
          if (file.folder.equalsIgnoreCase(note.folder) && file.name.equalsIgnoreCase(name))
            throw new IOException("Markdown path occupied");
        return note;
      }
    throw new IOException("Markdown creation no longer eligible");
  }

  /** Conservative candidates for foreground two-way synchronization.
   * The caller must revalidate before any publication, file mutation or
   * acknowledgement; this list never authorizes creation or path changes. */
  public List<Review> automaticCandidates(WorkspaceReplica.Snapshot snapshot,
      Map<UUID, String> projected, Map<UUID, String> localBaseline, List<WorkspaceNote> local)
      throws IOException
  {
    if (local.size() > 10000) throw new IOException("Local note count limit");
    Map<UUID, WorkspaceNote> saved = new TreeMap<>();
    for (WorkspaceNote note : local)
      if (saved.put(note.id, note) != null) throw new IOException("Duplicate local note");
    Map<String, Integer> pathCounts = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    for (FileEntry file : files) pathCounts.merge(file.path(), 1, Integer::sum);
    List<Review> result = new ArrayList<>();
    for (Review row : review(snapshot, projected))
    {
      if (row.action != Action.CONVERGED && row.action != Action.RECOVERABLE &&
          row.action != Action.EXTERNAL_CHANGE && row.action != Action.SHARED_CHANGE) continue;
      if (row.head == null || row.head.deleted() || row.files.size() != 1 ||
          !row.head.id().equals(localBaseline.get(row.id))) continue;
      var note = saved.get(row.id);
      if (note == null || !Arrays.equals(note.encode(), row.head.payload())) continue;
      var file = row.files.get(0);
      if (!file.name.equals(WorkspaceMarkdownFile.filename(file.note)) ||
          pathCounts.get(file.path()) != 1) continue;
      var journal = WorkspaceMarkdownUpdateJournal.inspect(snapshot, row.id);
      if (journal.pending || journal.conflict) continue;
      var provenance = WorkspaceMarkdownProvenance.inspect(snapshot, row.id);
      if (!provenance.verified || provenance.conflict) continue;
      if (row.action == Action.EXTERNAL_CHANGE)
      {
        // Only a body edit at the known path is automatic. A local edit
        // or external rename/move must be reviewed independently.
        if (!row.head.id().equals(provenance.head) ||
            !file.note.folder.equals(note.folder) || !file.note.title.equals(note.title)) continue;
      }
      else if (row.action == Action.RECOVERABLE)
      {
        if (!row.head.id().equals(provenance.head)) continue;
      }
      else if (row.action == Action.SHARED_CHANGE)
      {
        // Only project a body-only shared revision onto the exact previously
        // confirmed file. The shared note must already be acknowledged locally.
        if (!Objects.equals(projected.get(row.id), provenance.head) ||
            !file.note.folder.equals(note.folder) || !file.note.title.equals(note.title)) continue;
      }
      else if (!row.head.id().equals(provenance.head) &&
          !WorkspaceMapOwnership.descendsFrom(snapshot.revisionsFor(row.id, WorkspaceNote.KIND),
              row.head.id(), provenance.head)) continue;
      result.add(row);
    }
    return List.copyOf(result);
  }

  public List<Review> review(WorkspaceReplica.Snapshot snapshot, Map<UUID, String> projected)
      throws IOException
  {
    if (!snapshot.sharedComplete() || projected.size() > 10000)
      throw new IOException("Incomplete Markdown revision history");
    Set<UUID> ids = new TreeSet<>(snapshot.objectIds(WorkspaceNote.KIND));
    ids.addAll(managed.keySet());
    ids.addAll(projected.keySet());
    if (ids.size() > 10000) throw new IOException("Markdown note count limit");
    List<Review> result = new ArrayList<>();
    for (UUID id : ids)
    {
      List<FileEntry> found = managed.getOrDefault(id, List.of());
      WorkspaceHistory history = snapshot.history(id, WorkspaceNote.KIND);
      WorkspaceRevision head = history.heads().size() == 1 ? history.heads().get(0) : null;
      String baseId = projected.get(id);
      WorkspaceRevision base = null;
      List<WorkspaceRevision> revisions = snapshot.revisionsFor(id, WorkspaceNote.KIND);
      for (WorkspaceRevision revision : revisions)
      {
        if (!revision.deleted()) WorkspaceNote.decode(revision);
        if (revision.id().equals(baseId)) base = revision;
      }
      if (projected.containsKey(id) && (base == null || base.deleted()))
        throw new IOException("Invalid Markdown projection baseline");
      WorkspaceMarkdownProvenance.State provenance = WorkspaceMarkdownProvenance.inspect(snapshot, id);
      Action action;
      boolean retired = false;
      if (head != null && head.deleted() && provenance.verified && !provenance.conflict)
      {
        var journal = WorkspaceMarkdownUpdateJournal.inspect(snapshot, id);
        retired = journal.deleting && !journal.pending && !journal.conflict && !journal.cancelled &&
            head.id().equals(journal.head) && provenance.head.equals(journal.base) &&
            (baseId == null || journal.base.equals(baseId) ||
             WorkspaceMapOwnership.descendsFrom(revisions, journal.base, baseId));
      }
      if (found.size() > 1) action = Action.DUPLICATE;
      else if (provenance.conflict || history.state() == WorkspaceHistory.State.CONFLICT ||
          history.state() == WorkspaceHistory.State.INCOMPLETE) action = Action.CONFLICT;
      else if (retired) action = found.isEmpty() ? Action.RETIRED : Action.CONFLICT;
      else if (found.isEmpty())
        action = base != null ? Action.MISSING :
            head != null && !head.deleted() ?
                (provenance.seen() ? Action.RESERVED : Action.NEW_SHARED) :
                Action.UNTRACKED;
      else if (base == null)
      {
        if (!provenance.seen()) action = Action.UNTRACKED;
        else if (head != null && !head.deleted() && head.id().equals(provenance.head) &&
            Arrays.equals(found.get(0).note.encode(), head.payload()))
          action = Action.RECOVERABLE;
        else action = Action.CONFLICT;
      }
      else if (head == null || !(Objects.equals(head.id(), baseId) ||
          WorkspaceMapOwnership.descendsFrom(revisions, head.id(), baseId))) action = Action.CONFLICT;
      else
      {
        byte[] file = found.get(0).note.encode();
        boolean unchanged = Arrays.equals(file, base.payload());
        if (head.deleted()) action = unchanged ? Action.SHARED_DELETED : Action.CONFLICT;
        else if (Arrays.equals(file, head.payload()))
          action = unchanged && head.id().equals(baseId) ? Action.UNCHANGED : Action.CONVERGED;
        else if (head.id().equals(baseId)) action = Action.EXTERNAL_CHANGE;
        else if (unchanged) action = Action.SHARED_CHANGE;
        else action = Action.CONFLICT;
      }
      result.add(new Review(id, action, found, head));
    }
    return List.copyOf(result);
  }
}
