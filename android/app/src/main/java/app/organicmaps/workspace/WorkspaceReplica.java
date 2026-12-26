package app.organicmaps.workspace;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** One workspace, with a durable private cache and an externally synchronized
 * append-only store. Never interpret absence in the shared folder as deletion. */
public final class WorkspaceReplica
{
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

    private Snapshot(List<WorkspaceRevision> revisions, Set<String> missing)
    {
      this.revisions = Collections.unmodifiableList(new ArrayList<>(revisions));
      missingFromShared = Collections.unmodifiableSet(new TreeSet<>(missing));
    }

    public Set<String> missingFromShared() { return missingFromShared; }
    public boolean sharedComplete() { return missingFromShared.isEmpty(); }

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
    for (String id : remote)
      known.publish(shared.read(id));
    // A changed listing is not a coherent snapshot. Retry rather than apply it.
    if (!remote.equals(ids(shared))) throw new IOException("Shared inventory changed during scan");
    List<WorkspaceRevision> revisions = new ArrayList<>();
    Set<String> missing = ids(known);
    for (String id : missing) revisions.add(known.read(id));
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
