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
    private final List<WorkspaceRevision> revisions;
    private final Set<String> missingFromShared;
    private final Set<String> missingAncestors;

    private Snapshot(List<WorkspaceRevision> revisions, Set<String> missing) throws IOException
    {
      this.revisions = Collections.unmodifiableList(new ArrayList<>(revisions));
      missingFromShared = Collections.unmodifiableSet(new TreeSet<>(missing));
      Map<String, WorkspaceRevision> byId = new HashMap<>();
      Map<UUID, String> kinds = new HashMap<>();
      for (WorkspaceRevision revision : revisions)
      {
        byId.put(revision.id(), revision);
        String previousKind = kinds.putIfAbsent(revision.objectId(), revision.kind());
        if (previousKind != null && !previousKind.equals(revision.kind()))
          throw new IOException("Object kind conflict");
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
    }

    public Set<String> missingFromShared() { return missingFromShared; }
    public Set<String> missingAncestors() { return missingAncestors; }
    public boolean sharedComplete() { return missingFromShared.isEmpty() && missingAncestors.isEmpty(); }

    /** Inspect cached branches even while the folder is incomplete. Callers must
     * additionally require sharedComplete() before applying shared changes. */
    public WorkspaceHistory history(UUID objectId, String kind)
    {
      List<WorkspaceRevision> matches = new ArrayList<>();
      for (WorkspaceRevision revision : revisions)
        if (objectId.equals(revision.objectId()))
        {
          if (!kind.equals(revision.kind())) throw new IllegalArgumentException("Object kind conflict");
          matches.add(revision);
        }
      return new WorkspaceHistory(objectId, kind, matches);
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

  /** Cache all validated shared records before exposing a snapshot. On any
   * read/list failure, propagate it and keep previously validated local data. */
  public synchronized Snapshot refresh() throws IOException
  {
    Set<String> remote = ids(shared);
    Set<String> local = ids(known);
    Set<String> union = new HashSet<>(local);
    union.addAll(remote);
    if (union.size() > 10000) throw new IOException("Combined revision limit");
    Set<String> seen = new HashSet<>();
    shared.readListed(remote, revision -> {
      if (!remote.contains(revision.id()) || !seen.add(revision.id()))
        throw new IOException("Unexpected shared revision");
      known.publish(revision);
    });
    if (!seen.equals(remote)) throw new IOException("Incomplete shared read");
    // A changed listing is not a coherent snapshot. Retry rather than apply it.
    if (!remote.equals(ids(shared))) throw new IOException("Shared inventory changed during scan");
    List<WorkspaceRevision> revisions = new ArrayList<>();
    Set<String> missing = ids(known);
    long bytes = 0;
    for (String id : missing)
    {
      WorkspaceRevision revision = known.read(id);
      if (!id.equals(revision.id())) throw new IOException("Local revision identity mismatch");
      bytes += revision.encodedSize();
      if (bytes > MAX_SNAPSHOT_BYTES) throw new IOException("Workspace snapshot size limit");
      revisions.add(revision);
    }
    missing.removeAll(remote);
    return new Snapshot(revisions, missing);
  }

  /** Save locally first. If publication fails, the immutable version remains
   * in the private store and can be retried explicitly without re-creating it. */
  public synchronized void publish(WorkspaceRevision revision) throws IOException
  {
    known.publish(revision);
    shared.publish(revision);
    shared.read(revision.id());
  }

  public synchronized void retryKnown(String id) throws IOException
  {
    WorkspaceRevision revision = known.read(id);
    shared.publish(revision);
    shared.read(id);
  }
}
