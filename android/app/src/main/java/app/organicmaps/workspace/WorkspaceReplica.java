package app.organicmaps.workspace;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** One workspace, with a durable private cache and an externally synchronized
 * append-only store. Never interpret absence in the shared folder as deletion. */
public final class WorkspaceReplica
{
  // Provisional bound until per-object streaming histories and large payload references.
  private static final long MAX_SNAPSHOT_BYTES = 32L * 1024 * 1024;
  private final RevisionStore known;
  private final RevisionStore shared;

  public WorkspaceReplica(RevisionStore known, RevisionStore shared)
  {
    if (known == null || shared == null || known == shared)
      throw new IllegalArgumentException("Distinct replica stores required");
    this.known = known;
    this.shared = shared;
  }

  public static final class Snapshot
  {
    private final Map<UUID, List<WorkspaceRevision>> byObject;
    private final Map<String, Set<UUID>> byKind;
    private final Set<String> missingFromShared;
    private final Set<String> missingAncestors;

    private Snapshot(List<WorkspaceRevision> revisions, Set<String> missing) throws IOException
    {
      missingFromShared = Collections.unmodifiableSet(new TreeSet<>(missing));
      Map<String, WorkspaceRevision> byId = new HashMap<>();
      Map<UUID, List<WorkspaceRevision>> objects = new HashMap<>();
      Map<String, Set<UUID>> kinds = new HashMap<>();
      for (WorkspaceRevision revision : revisions)
      {
        byId.put(revision.id(), revision);
        List<WorkspaceRevision> history = objects.computeIfAbsent(revision.objectId(), unused -> new ArrayList<>());
        if (!history.isEmpty() && !history.get(0).kind().equals(revision.kind()))
          throw new IOException("Object kind conflict");
        history.add(revision);
        kinds.computeIfAbsent(revision.kind(), unused -> new TreeSet<>()).add(revision.objectId());
      }
      Set<String> ancestors = new TreeSet<>();
      for (WorkspaceRevision revision : revisions)
        for (String parent : revision.parents())
        {
          WorkspaceRevision previous = byId.get(parent);
          if (previous == null) ancestors.add(parent);
          else if (!previous.objectId().equals(revision.objectId()))
            throw new IOException("Cross-object parent");
        }
      missingAncestors = Collections.unmodifiableSet(ancestors);
      objects.replaceAll((id, history) -> Collections.unmodifiableList(history));
      kinds.replaceAll((kind, ids) -> Collections.unmodifiableSet(ids));
      byObject = Collections.unmodifiableMap(objects);
      byKind = Collections.unmodifiableMap(kinds);
    }

    /** Preflight new immutable records against current provisional replica limits.
     * Publication itself is not a distributed transaction. */
    public void requireCapacity(java.util.Collection<WorkspaceRevision> additions) throws IOException
    {
      Set<String> ids = new HashSet<>();
      long bytes = 0;
      for (List<WorkspaceRevision> history : byObject.values())
        for (WorkspaceRevision revision : history)
          if (ids.add(revision.id())) bytes += revision.encodedSize();
      for (WorkspaceRevision revision : additions)
        if (ids.add(revision.id())) bytes += revision.encodedSize();
      if (ids.size() > 10000 || bytes > MAX_SNAPSHOT_BYTES)
        throw new IOException("Workspace publication exceeds snapshot limit");
    }

    /** In-memory hypothetical snapshot for joint review only. Never
     * publishes, caches or claims that the proposed record exists on disk. */
    Snapshot previewAddition(WorkspaceRevision proposed) throws IOException
    {
      if (!sharedComplete() || proposed == null) throw new IOException("Incomplete review snapshot");
      requireCapacity(List.of(proposed));
      var records = new ArrayList<WorkspaceRevision>();
      for (var history : byObject.values()) records.addAll(history);
      for (var record : records)
        if (record.id().equals(proposed.id())) throw new IOException("Review addition already present");
      records.add(proposed);
      var preview = new Snapshot(records, Set.of());
      if (!preview.sharedComplete()) throw new IOException("Incomplete review addition ancestry");
      return preview;
    }

    public Set<String> missingFromShared() { return missingFromShared; }
    public Set<String> missingAncestors() { return missingAncestors; }
    public boolean sharedComplete() { return missingFromShared.isEmpty() && missingAncestors.isEmpty(); }

    public Set<UUID> objectIds(String kind)
    {
      return byKind.getOrDefault(kind, Collections.emptySet());
    }

    public List<WorkspaceRevision> revisionsFor(UUID objectId, String kind)
    {
      List<WorkspaceRevision> matches = byObject.get(objectId);
      if (matches == null) return Collections.emptyList();
      if (!kind.equals(matches.get(0).kind())) throw new IllegalArgumentException("Object kind conflict");
      return matches;
    }

    /** Inspect cached branches even while the folder is incomplete. Callers must
     * additionally require sharedComplete() before applying shared changes. */
    public WorkspaceHistory history(UUID objectId, String kind)
    {
      return new WorkspaceHistory(objectId, kind, revisionsFor(objectId, kind));
    }
  }

  private static Set<String> ids(RevisionStore store) throws IOException
  {
    List<String> listed = store.listIds();
    if (listed.size() > 10000) throw new IOException("Revision count limit");
    Set<String> ids = new TreeSet<>();
    for (String id : listed)
      if (!WorkspaceRevision.validHash(id) || !ids.add(id))
        throw new IOException("Invalid or duplicate revision ID");
    return ids;
  }

  /** Validate the bounded union before committing new records to known storage.
   * On read/list/semantic failure, keep previously validated local data. */
  public synchronized Snapshot refresh() throws IOException
  {
    Set<String> remote = ids(shared);
    Set<String> local = ids(known);
    Set<String> union = new HashSet<>(local);
    union.addAll(remote);
    if (union.size() > 10000) throw new IOException("Combined revision limit");
    Map<String, WorkspaceRevision> records = new HashMap<>();
    long[] bytes = {0};
    for (String id : local)
    {
      WorkspaceRevision revision = known.read(id);
      if (!id.equals(revision.id())) throw new IOException("Local revision identity mismatch");
      addBounded(records, bytes, revision);
    }
    Set<String> seen = new HashSet<>();
    shared.readListed(remote, revision -> {
      if (!remote.contains(revision.id()) || !seen.add(revision.id()))
        throw new IOException("Unexpected shared revision");
      addBounded(records, bytes, revision);
    });
    if (!seen.equals(remote)) throw new IOException("Incomplete shared read");
    // A changed listing is not a coherent snapshot. Retry rather than apply it.
    if (!remote.equals(ids(shared))) throw new IOException("Shared inventory changed during scan");
    Set<String> missing = new TreeSet<>(local);
    missing.removeAll(remote);
    Snapshot snapshot = new Snapshot(new ArrayList<>(records.values()), missing);
    // Check cross-object relations before storing new records in known history.
    if (!local.equals(ids(known))) throw new IOException("Local inventory changed during scan");
    for (String id : remote)
      if (!local.contains(id)) known.publish(records.get(id));
    if (!union.equals(ids(known))) throw new IOException("Local inventory changed during publication");
    return snapshot;
  }

  private static void addBounded(Map<String, WorkspaceRevision> records, long[] bytes,
                                 WorkspaceRevision revision) throws IOException
  {
    if (records.containsKey(revision.id())) return;
    bytes[0] += revision.encodedSize();
    if (bytes[0] > MAX_SNAPSHOT_BYTES) throw new IOException("Workspace snapshot size limit");
    records.put(revision.id(), revision);
  }

  /** Save locally first. If publication fails, the immutable version remains
   * in the private store and can be retried explicitly without re-creating it. */
  public synchronized void publish(WorkspaceRevision revision) throws IOException
  {
    known.publish(revision);
    shared.publish(revision);
    shared.read(revision.id());
  }

  /** Bounded recovery of already validated immutable records. Missing ancestors
   * not present locally cannot be fabricated. The next scan still validates the
   * complete union before any materialized changes are applied. */
  public synchronized int retryMissingKnown(Snapshot snapshot, int limit,
      java.util.function.BooleanSupplier active) throws IOException
  {
    if (limit <= 0 || limit > 10000) throw new IllegalArgumentException("Invalid retry limit");
    int count = 0;
    for (String id : snapshot.missingFromShared())
    {
      if (count >= limit || !active.getAsBoolean()) break;
      retryKnown(id);
      count++;
    }
    return count;
  }

  public synchronized void retryKnown(String id) throws IOException
  {
    WorkspaceRevision revision = known.read(id);
    if (!id.equals(revision.id())) throw new IOException("Local retry identity mismatch");
    shared.publish(revision);
    if (!id.equals(shared.read(id).id())) throw new IOException("Shared retry identity mismatch");
  }
}
