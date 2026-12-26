package app.organicmaps.workspace;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Validate a batch completely before any revision is published. Not a
 * distributed transaction: partial publication remains recoverable. */
public final class WorkspaceDownloadBatch
{
  public static final int MAX_MAPS = 512;
  private WorkspaceDownloadBatch() {}

  public static List<WorkspaceRevision> prepare(WorkspaceReplica.Snapshot snapshot,
      UUID author, List<ResourceIntent.Key> keys, boolean all) throws IOException
  {
    if (!snapshot.sharedComplete() || keys.isEmpty() || keys.size() > MAX_MAPS)
      throw new IOException("Incomplete workspace or invalid map selection");
    Set<UUID> seen = new HashSet<>();
    List<WorkspaceRevision> changes = new ArrayList<>();
    for (ResourceIntent.Key key : keys)
    {
      if (!"comaps".equals(key.provider) || !"map".equals(key.type) || !seen.add(key.id()))
        throw new IOException("Invalid or duplicate map selection");
      List<WorkspaceRevision> revisions = snapshot.revisionsFor(key.id(), ResourceIntent.KIND);
      ResourceIntent.Evaluation current = ResourceIntent.evaluate(key, revisions);
      if (current.state() != ResourceIntent.State.READY)
        throw new IOException("Map scope conflict");
      if (all ? !current.scope().equals(ResourceScope.all()) : !current.scope().wants(author))
      {
        ResourceIntent.Action action = all ? ResourceIntent.Action.SYNC_ALL : ResourceIntent.Action.SYNC_HERE;
        changes.add(ResourceIntent.operation(key, action).append(author, revisions));
      }
    }
    return Collections.unmodifiableList(changes);
  }

  public static boolean approved(ResourceInventory inventory, UUID device,
                                 List<ResourceIntent.Key> keys, boolean all)
  {
    if (!inventory.complete() || keys.isEmpty()) return false;
    Set<ResourceIntent.Key> approved = new HashSet<>();
    for (ResourceInventory.Entry entry : inventory.entries())
      if (entry.evaluation.state() == ResourceIntent.State.READY &&
          (all ? entry.evaluation.scope().equals(ResourceScope.all()) : entry.evaluation.scope().wants(device)))
        approved.add(entry.key);
    return approved.containsAll(keys);
  }
}
