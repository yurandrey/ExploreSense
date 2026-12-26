package app.organicmaps.workspace;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** One object history. Incomplete sync or concurrent edits must not become
 * a destructive local update. A conflict resolution explicitly names all heads. */
public final class WorkspaceHistory
{
  public enum State { EMPTY, INCOMPLETE, LIVE, DELETED, CONFLICT }

  private final UUID objectId;
  private final String kind;
  private final Map<String, WorkspaceRevision> revisions = new HashMap<>();
  private final Set<String> missing = new TreeSet<>();
  private final List<WorkspaceRevision> heads;
  private final State state;

  public WorkspaceHistory(UUID objectId, String kind, Collection<WorkspaceRevision> input)
  {
    if (objectId == null || kind == null || !kind.matches("[a-z][a-z0-9_-]{0,31}") ||
        input.size() > 10000) throw new IllegalArgumentException("Invalid history");
    this.objectId = objectId;
    this.kind = kind;
    for (WorkspaceRevision revision : input)
    {
      if (!objectId.equals(revision.objectId()) || !kind.equals(revision.kind()))
        throw new IllegalArgumentException("Wrong object history");
      revisions.put(revision.id(), revision);
    }
    Set<String> referenced = new HashSet<>();
    for (WorkspaceRevision revision : revisions.values())
      for (String parent : revision.parents())
      {
        referenced.add(parent);
        if (!revisions.containsKey(parent)) missing.add(parent);
      }
    List<WorkspaceRevision> current = new ArrayList<>();
    for (String id : new TreeSet<>(revisions.keySet()))
      if (!referenced.contains(id)) current.add(revisions.get(id));
    heads = Collections.unmodifiableList(current);
    if (revisions.isEmpty()) state = State.EMPTY;
    else if (!missing.isEmpty() || heads.isEmpty()) state = State.INCOMPLETE;
    else if (heads.size() > 1) state = State.CONFLICT;
    else state = heads.get(0).deleted() ? State.DELETED : State.LIVE;
  }

  public State state() { return state; }
  public Set<String> missingParents() { return Collections.unmodifiableSet(missing); }
  public List<WorkspaceRevision> heads() { return heads; }

  /** Ordinary edit only from an unambiguous complete history. */
  public WorkspaceRevision edit(UUID author, boolean deleted, byte[] payload)
  {
    if (state == State.INCOMPLETE || state == State.CONFLICT)
      throw new IllegalStateException("History needs reconciliation");
    return create(author, deleted, payload);
  }

  /** Explicit manual conflict resolution must identify the exact heads seen by the user. */
  public WorkspaceRevision resolve(UUID author, Set<String> reviewedHeads, boolean deleted, byte[] payload)
  {
    if (state != State.CONFLICT || !headIds().equals(reviewedHeads))
      throw new IllegalStateException("Conflict changed or incomplete");
    return create(author, deleted, payload);
  }

  public Set<String> headIds()
  {
    Set<String> ids = new TreeSet<>();
    for (WorkspaceRevision head : heads) ids.add(head.id());
    return Collections.unmodifiableSet(ids);
  }

  private WorkspaceRevision create(UUID author, boolean deleted, byte[] payload)
  {
    return new WorkspaceRevision(objectId, author, kind, headIds(), deleted, payload);
  }
}
