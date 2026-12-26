package app.organicmaps.workspace;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Validate a reviewed removal batch before publishing any operation. */
public final class WorkspaceRemovalBatch
{
  private WorkspaceRemovalBatch() {}

  public static List<WorkspaceRevision> prepare(ResourceInventory reviewed,
      WorkspaceReplica.Snapshot fresh, UUID author, List<ResourceIntent.Key> keys,
      ResourceRemoval.Mode mode, Set<UUID> selected, Set<UUID> registered) throws IOException
  {
    if (!reviewed.complete() || !fresh.sharedComplete() || !registered.contains(author) ||
        keys.isEmpty() || keys.size() > WorkspaceDownloadBatch.MAX_MAPS)
      throw new IOException("Invalid removal batch");
    Map<ResourceIntent.Key, ResourceInventory.Entry> before = new HashMap<>();
    for (ResourceInventory.Entry entry : reviewed.entries()) before.put(entry.key, entry);
    Set<UUID> seen = new HashSet<>();
    List<WorkspaceRevision> changes = new ArrayList<>();
    for (ResourceIntent.Key key : keys)
    {
      if (!"comaps".equals(key.provider) || !"map".equals(key.type) || !seen.add(key.id()))
        throw new IOException("Invalid map selection");
      List<WorkspaceRevision> revisions = fresh.revisionsFor(key.id(), ResourceIntent.KIND);
      ResourceIntent.Evaluation current = ResourceIntent.evaluate(key, revisions);
      ResourceInventory.Entry old = before.get(key);
      Set<String> heads = old == null ? Collections.emptySet() : old.evaluation.heads();
      if (current.state() != ResourceIntent.State.READY || !heads.equals(current.heads()) ||
          (old != null && old.evaluation.state() != ResourceIntent.State.READY))
        throw new IOException("Map scope changed");
      changes.add(ResourceRemoval.operation(key, mode, selected, registered).append(author, revisions));
    }
    return Collections.unmodifiableList(changes);
  }

  /** Check that exact operations are the current heads before reporting success.
   * A concurrent scope change is not silently treated as a successful request. */
  public static boolean approved(ResourceInventory inventory, List<WorkspaceRevision> changes)
  {
    if (!inventory.complete() || changes.isEmpty()) return false;
    Map<UUID, ResourceInventory.Entry> entries = new HashMap<>();
    for (ResourceInventory.Entry entry : inventory.entries()) entries.put(entry.key.id(), entry);
    for (WorkspaceRevision change : changes)
    {
      ResourceInventory.Entry entry = entries.get(change.objectId());
      if (entry == null || entry.evaluation.state() != ResourceIntent.State.READY ||
          !entry.evaluation.heads().equals(Collections.singleton(change.id()))) return false;
    }
    return true;
  }
}
