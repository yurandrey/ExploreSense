package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/** Three-way note synchronization. A baseline is the exact last acknowledged
 * revision (live or tombstone), not a timestamp. Missing local notes are never implicit deletes. */
public final class WorkspaceNoteSync
{
  private WorkspaceNoteSync() {}

  public enum Action { UNCHANGED, PUBLISH, IMPORT, REMOVE, CONFLICT }

  public static final class Entry
  {
    public final UUID id;
    public final Action action;
    public final WorkspaceNote local;
    public final List<WorkspaceRevision> remote;
    public final WorkspaceRevision publish;
    public final WorkspaceNote incoming;

    private Entry(UUID id, Action action, WorkspaceNote local, List<WorkspaceRevision> remote,
                  WorkspaceRevision publish, WorkspaceNote incoming)
    {
      this.id = id;
      this.action = action;
      this.local = local;
      this.remote = List.copyOf(remote);
      this.publish = publish;
      this.incoming = incoming;
    }
  }

  public static final class Plan
  {
    public final List<Entry> entries;
    public final List<WorkspaceRevision> publications;
    public final List<WorkspaceNote> imports;
    public final Map<UUID, String> acknowledged;
    public final String reviewId;

    private Plan(List<Entry> entries, List<WorkspaceRevision> publications, List<WorkspaceNote> imports,
                 Map<UUID, String> acknowledged, String reviewId)
    {
      this.entries = List.copyOf(entries);
      this.publications = List.copyOf(publications);
      this.imports = List.copyOf(imports);
      this.acknowledged = Collections.unmodifiableMap(new TreeMap<>(acknowledged));
      this.reviewId = reviewId;
    }

    /** Materialization is separate from publication/import, on the UI thread.
     * Keep the old live baseline until removal has actually succeeded. */
    public Entry firstRemoval()
    {
      for (Entry entry : entries)
        if (entry.action == Action.REMOVE) return entry;
      return null;
    }

    public long conflicts()
    {
      return entries.stream().filter(entry -> entry.action == Action.CONFLICT).count();
    }
  }

  public static Plan prepare(WorkspaceReplica.Snapshot snapshot, UUID author, List<WorkspaceNote> local,
                             Map<UUID, String> baseline) throws IOException
  {
    return prepare(snapshot, author, local, baseline, Map.of());
  }

  /** deletionProofs contains only local, binding-checked evidence for absent
   * notes. An empty digest denotes a prior deletion with no current authority. */
  public static Plan prepare(WorkspaceReplica.Snapshot snapshot, UUID author, List<WorkspaceNote> local,
                             Map<UUID, String> baseline, Map<UUID, String> deletionProofs) throws IOException
  {
    if (!snapshot.sharedComplete() || author == null || local.size() > 10000 || baseline.size() > 10000 ||
        deletionProofs.size() > 10000)
      throw new IOException("Incomplete or oversized note inventory");
    Map<UUID, WorkspaceNote> notes = new TreeMap<>();
    for (WorkspaceNote note : local)
      if (notes.put(note.id, note) != null) throw new IOException("Duplicate note UUID");
    for (Map.Entry<UUID, String> proof : deletionProofs.entrySet())
      if (proof.getKey() == null || notes.containsKey(proof.getKey()) ||
          proof.getValue() == null || (!proof.getValue().isEmpty() && !WorkspaceRevision.validHash(proof.getValue())))
        throw new IOException("Invalid note deletion proof");
    Set<UUID> ids = new TreeSet<>(snapshot.objectIds(WorkspaceNote.KIND));
    ids.addAll(notes.keySet());
    ids.addAll(baseline.keySet());
    // Proof-only objects with no shared history need no remote operation.
    if (ids.size() > 10000) throw new IOException("Note count limit");

    List<Entry> entries = new ArrayList<>();
    List<WorkspaceRevision> publications = new ArrayList<>();
    List<WorkspaceNote> imports = new ArrayList<>();
    Map<UUID, String> acknowledged = new TreeMap<>(baseline);
    StringBuilder review = new StringBuilder(author.toString()).append('\n');
    try
    {
      for (UUID id : ids)
      {
        WorkspaceNote here = notes.get(id);
        byte[] content = here == null ? null : here.encode();
        List<WorkspaceRevision> revisions = snapshot.revisionsFor(id, WorkspaceNote.KIND);
        WorkspaceHistory history = snapshot.history(id, WorkspaceNote.KIND);
        String baseId = baseline.get(id);
        WorkspaceRevision base = null;
        for (WorkspaceRevision revision : revisions)
        {
          if (!revision.deleted()) WorkspaceNote.decode(revision);
          if (revision.id().equals(baseId)) base = revision;
        }
        if (baseline.containsKey(id) && (!WorkspaceRevision.validHash(baseId) || base == null))
          throw new IOException("Missing or invalid note baseline");
        review.append(id).append(':').append(content == null ? "-" : WorkspaceRevision.sha256(content))
            .append(':').append(baseId == null ? "-" : baseId).append(':');
        String proof = deletionProofs.get(id);
        review.append(proof == null ? "-" : proof).append(':');
        for (String head : history.headIds()) review.append(head).append(',');
        review.append('\n');
        Action action = Action.CONFLICT;
        WorkspaceRevision publish = null;
        WorkspaceNote incoming = null;
        if (history.state() == WorkspaceHistory.State.EMPTY && here != null && base == null)
        {
          action = Action.PUBLISH;
          publish = history.edit(author, false, content);
        }
        else if (history.state() == WorkspaceHistory.State.LIVE)
        {
          WorkspaceRevision remote = history.heads().get(0);
          boolean descendant = base == null || remote.id().equals(baseId) ||
              WorkspaceMapOwnership.descendsFrom(revisions, remote.id(), baseId);
          if (descendant && here != null && Arrays.equals(content, remote.payload()))
          {
            action = Action.UNCHANGED;
            acknowledged.put(id, remote.id());
          }
          else if (here == null && base != null && !base.deleted() &&
              remote.id().equals(baseId) && proof != null &&
              proof.equals(WorkspaceRevision.sha256(remote.payload())))
          {
            action = Action.PUBLISH;
            publish = history.edit(author, true, new byte[0]);
          }
          else if (descendant && here == null && (base == null && proof == null ||
              base != null && base.deleted()))
          {
            action = Action.IMPORT;
            incoming = WorkspaceNote.decode(remote);
            acknowledged.put(id, remote.id());
          }
          else if (descendant && base != null && !base.deleted() && here != null)
          {
            if (Arrays.equals(content, base.payload()) ||
                includesResolvedLocalVersion(revisions, remote, baseId, content))
            {
              action = Action.IMPORT;
              incoming = WorkspaceNote.decode(remote);
              acknowledged.put(id, remote.id());
            }
            else if (remote.id().equals(baseId))
            {
              action = Action.PUBLISH;
              publish = history.edit(author, false, content);
            }
          }
        }
        else if (history.state() == WorkspaceHistory.State.DELETED)
        {
          WorkspaceRevision remote = history.heads().get(0);
          boolean descendant = base == null || remote.id().equals(baseId) ||
              WorkspaceMapOwnership.descendsFrom(revisions, remote.id(), baseId);
          if (here == null && descendant)
          {
            action = Action.UNCHANGED;
            acknowledged.put(id, remote.id());
          }
          else if (here != null && base != null && descendant &&
              ((!base.deleted() && Arrays.equals(content, base.payload())) ||
                  includesResolvedLocalVersion(revisions, remote, baseId, content)))
          {
            // Local bytes equal the acknowledged live ancestor or a direct
            // live parent explicitly included by a multi-parent resolution.
            // Independent, subsequent local edits remain conflicts.
            // Do NOT acknowledge deletion until the native links and note
            // have actually been removed by the receiving device.
            action = Action.REMOVE;
          }
        }

        if (publish != null)
        {
          publications.add(publish);
          acknowledged.put(id, publish.id());
        }
        if (incoming != null) imports.add(incoming);
        entries.add(new Entry(id, action, here, history.heads(), publish, incoming));
      }
    }
    catch (IllegalArgumentException ex) { throw new IOException("Invalid note history", ex); }
    snapshot.requireCapacity(publications);
    return new Plan(entries, publications, imports, acknowledged,
        WorkspaceRevision.sha256(review.toString().getBytes(StandardCharsets.UTF_8)));
  }

  /** A multi-parent note resolution explicitly incorporates its direct
   * parent versions. A different or subsequent unpublished edit is not
   * covered by that resolution and must remain a conflict. */
  private static boolean includesResolvedLocalVersion(List<WorkspaceRevision> revisions,
      WorkspaceRevision remote, String baseline, byte[] local)
  {
    if (remote.parents().size() < 2) return false;
    for (WorkspaceRevision parent : revisions)
      if (!parent.deleted() && remote.parents().contains(parent.id()) &&
          (parent.id().equals(baseline) ||
              WorkspaceMapOwnership.descendsFrom(revisions, parent.id(), baseline)) &&
          Arrays.equals(local, parent.payload()))
        return true;
    return false;
  }

  /** Do not apply a plan if a reviewed live head has changed in the meantime. */
  public static boolean verified(WorkspaceReplica.Snapshot snapshot, Plan plan)
  {
    if (!snapshot.sharedComplete()) return false;
    for (Entry entry : plan.entries)
    {
      if (entry.action == Action.CONFLICT) continue;
      WorkspaceHistory history = snapshot.history(entry.id, WorkspaceNote.KIND);
      Set<String> expected = new TreeSet<>();
      if (entry.publish != null) expected.add(entry.publish.id());
      else for (WorkspaceRevision head : entry.remote) expected.add(head.id());
      if (!history.headIds().equals(expected)) return false;
    }
    return true;
  }
}
