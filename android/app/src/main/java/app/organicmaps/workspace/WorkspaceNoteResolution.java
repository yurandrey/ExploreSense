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

/** Explicit resolution of an exactly reviewed note conflict. Keep the primary
 * UUID and all original revision bytes. Copies have deterministic identities. */
public final class WorkspaceNoteResolution
{
  private WorkspaceNoteResolution() {}

  public static final class Plan
  {
    public final List<WorkspaceRevision> publications;
    public final List<WorkspaceNote> imports;
    public final Map<UUID, String> acknowledged;

    private Plan(List<WorkspaceRevision> publications, List<WorkspaceNote> imports,
                 Map<UUID, String> acknowledged)
    {
      this.publications = List.copyOf(publications);
      this.imports = List.copyOf(imports);
      this.acknowledged = Collections.unmodifiableMap(new TreeMap<>(acknowledged));
    }
  }

  public static Plan prepare(WorkspaceReplica.Snapshot snapshot, UUID author,
      List<WorkspaceNote> local, Map<UUID, String> baseline, String reviewed,
      WorkspaceNote chosen, boolean keepAll) throws IOException
  {
    return prepare(snapshot, author, local, baseline, reviewed, chosen, keepAll, Map.of());
  }

  public static Plan prepare(WorkspaceReplica.Snapshot snapshot, UUID author,
      List<WorkspaceNote> local, Map<UUID, String> baseline, String reviewed,
      WorkspaceNote chosen, boolean keepAll, Map<UUID, String> deletionProofs) throws IOException
  {
    WorkspaceNoteSync.Plan current = WorkspaceNoteSync.prepare(snapshot, author, local, baseline, deletionProofs);
    if (!current.reviewId.equals(reviewed)) throw new IOException("Note conflict changed");
    WorkspaceNoteSync.Entry conflict = null;
    Map<UUID, WorkspaceNote> localById = new TreeMap<>();
    for (WorkspaceNote note : local) localById.put(note.id, note);
    for (WorkspaceNoteSync.Entry entry : current.entries)
      if (entry.id.equals(chosen.id) && entry.action == WorkspaceNoteSync.Action.CONFLICT)
        conflict = entry;
    if (conflict == null || conflict.remote.isEmpty()) throw new IOException("No reviewed conflict");
    List<WorkspaceRevision> history = snapshot.revisionsFor(chosen.id, WorkspaceNote.KIND);
    Map<String, WorkspaceNote> versions = new TreeMap<>();
    Set<String> parents = new TreeSet<>();
    List<WorkspaceRevision> publications = new ArrayList<>();
    List<WorkspaceNote> imports = new ArrayList<>();
    Map<UUID, String> acknowledged = new TreeMap<>(baseline);
    for (WorkspaceRevision remote : conflict.remote)
    {
      parents.add(remote.id());
      if (!remote.deleted())
      {
        WorkspaceNote note = WorkspaceNote.decode(remote);
        versions.put(WorkspaceRevision.sha256(note.encode()), note);
      }
    }
    if (conflict.local != null)
    {
      byte[] content = conflict.local.encode();
      versions.put(WorkspaceRevision.sha256(content), conflict.local);
      boolean recorded = false;
      for (WorkspaceRevision revision : history)
        if (!revision.deleted() && Arrays.equals(content, revision.payload())) recorded = true;
      if (!recorded)
      {
        // Preserve the previously unpublished local version as a separate
        // immutable branch before publishing the chosen result.
        String base = baseline.get(chosen.id);
        WorkspaceRevision branch = new WorkspaceRevision(chosen.id, author, WorkspaceNote.KIND,
            base == null ? Set.of() : Set.of(base), false, content);
        publications.add(branch);
        parents.add(branch.id());
      }
    }
    if (versions.isEmpty()) throw new IOException("No live version to retain");

    try
    {
      if (keepAll)
      {
        String primary = WorkspaceRevision.sha256(chosen.encode());
        for (Map.Entry<String, WorkspaceNote> version : versions.entrySet())
        {
          if (primary.equals(version.getKey())) continue;
          UUID id = UUID.nameUUIDFromBytes(("exploresense-note-conflict-v1:" + chosen.id + ":" +
              version.getKey()).getBytes(StandardCharsets.UTF_8));
          if (id.equals(chosen.id)) throw new IOException("Conflict copy identity collision");
          WorkspaceNote source = version.getValue();
          WorkspaceNote copy = new WorkspaceNote(id, source.folder, source.title, source.text);
          WorkspaceNote existing = localById.get(id);
          if (existing != null && !Arrays.equals(existing.encode(), copy.encode()) ||
              existing == null && baseline.containsKey(id))
            throw new IOException("Conflict copy already edited or removed locally");
          WorkspaceHistory copyHistory = snapshot.history(id, WorkspaceNote.KIND);
          WorkspaceRevision head;
          if (copyHistory.state() == WorkspaceHistory.State.EMPTY && existing == null)
          {
            head = copyHistory.edit(author, false, copy.encode());
            publications.add(head);
          }
          else if (copyHistory.state() == WorkspaceHistory.State.LIVE &&
              Arrays.equals(copyHistory.heads().get(0).payload(), copy.encode()))
            head = copyHistory.heads().get(0);
          else throw new IOException("Conflict copy identity already in use");
          imports.add(copy);
          acknowledged.put(id, head.id());
        }
      }
      WorkspaceRevision resolved = new WorkspaceRevision(chosen.id, author, WorkspaceNote.KIND,
          parents, false, chosen.encode());
      publications.add(resolved);
      imports.add(chosen);
      acknowledged.put(chosen.id, resolved.id());
      snapshot.requireCapacity(publications);
      return new Plan(publications, imports, acknowledged);
    }
    catch (IllegalArgumentException ex) { throw new IOException("Cannot resolve note conflict", ex); }
  }

  /** Explicit deletion of an exactly reviewed conflict. If a local note
   * remains, acknowledge its preserved live parent, not the tombstone.
   * The ordinary incoming-removal pipeline will detach links and delete it. */
  public static final class DeletionPlan
  {
    public final List<WorkspaceRevision> publications;
    public final Map<UUID, String> acknowledged;
    public final WorkspaceRevision tombstone;

    private DeletionPlan(List<WorkspaceRevision> publications, Map<UUID, String> acknowledged,
                         WorkspaceRevision tombstone)
    {
      this.publications = List.copyOf(publications);
      this.acknowledged = Collections.unmodifiableMap(new TreeMap<>(acknowledged));
      this.tombstone = tombstone;
    }
  }

  public static DeletionPlan prepareDeletion(WorkspaceReplica.Snapshot snapshot, UUID author,
      List<WorkspaceNote> local, Map<UUID, String> baseline, String reviewed,
      UUID target, Map<UUID, String> deletionProofs) throws IOException
  {
    WorkspaceNoteSync.Plan current = WorkspaceNoteSync.prepare(snapshot, author, local, baseline, deletionProofs);
    if (!current.reviewId.equals(reviewed)) throw new IOException("Note conflict changed");
    WorkspaceNoteSync.Entry conflict = null;
    for (WorkspaceNoteSync.Entry entry : current.entries)
      if (entry.id.equals(target) && entry.action == WorkspaceNoteSync.Action.CONFLICT)
        conflict = entry;
    if (conflict == null || conflict.remote.isEmpty()) throw new IOException("No reviewed conflict");
    Set<String> parents = new TreeSet<>();
    List<WorkspaceRevision> publications = new ArrayList<>();
    Map<UUID, String> acknowledged = new TreeMap<>(baseline);
    WorkspaceRevision localParent = null;
    byte[] content = conflict.local == null ? null : conflict.local.encode();
    for (WorkspaceRevision remote : conflict.remote)
    {
      parents.add(remote.id());
      if (content != null && !remote.deleted() && Arrays.equals(content, remote.payload()))
        localParent = remote;
    }
    try
    {
      if (content != null && localParent == null)
      {
        // Preserve the exact local version as a direct live parent, even
        // when equal bytes exist only in a superseded historical record.
        String base = baseline.get(target);
        localParent = new WorkspaceRevision(target, author, WorkspaceNote.KIND,
            base == null ? Set.of() : Set.of(base), false, content);
        publications.add(localParent);
        parents.add(localParent.id());
      }
      WorkspaceRevision tombstone = new WorkspaceRevision(target, author, WorkspaceNote.KIND,
          parents, true, new byte[0]);
      publications.add(tombstone);
      acknowledged.put(target, localParent == null ? tombstone.id() : localParent.id());
      snapshot.requireCapacity(publications);
      return new DeletionPlan(publications, acknowledged, tombstone);
    }
    catch (IllegalArgumentException ex) { throw new IOException("Cannot resolve deletion conflict", ex); }
  }

  public static boolean verifiedDeletion(WorkspaceReplica.Snapshot snapshot, DeletionPlan plan)
  {
    if (!snapshot.sharedComplete()) return false;
    WorkspaceHistory history = snapshot.history(plan.tombstone.objectId(), WorkspaceNote.KIND);
    return history.state() == WorkspaceHistory.State.DELETED &&
        history.headIds().equals(Set.of(plan.tombstone.id()));
  }

  public static boolean verified(WorkspaceReplica.Snapshot snapshot, Plan plan)
  {
    if (!snapshot.sharedComplete()) return false;
    for (WorkspaceNote note : plan.imports)
    {
      WorkspaceHistory history = snapshot.history(note.id, WorkspaceNote.KIND);
      if (history.state() != WorkspaceHistory.State.LIVE ||
          !history.headIds().equals(Set.of(plan.acknowledged.get(note.id)))) return false;
    }
    return true;
  }
}
