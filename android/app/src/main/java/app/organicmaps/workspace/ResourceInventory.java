package app.organicmaps.workspace;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Read-only inventory of resource intents, including remote-only and removed
 * resources. Actual installation is deliberately not inferred from intent. */
public final class ResourceInventory
{
  public static final class Entry
  {
    public final ResourceIntent.Key key;
    public final ResourceIntent.Evaluation evaluation;
    private final List<WorkspaceRevision> revisions;

    private Entry(ResourceIntent.Key key, List<WorkspaceRevision> revisions) throws IOException
    {
      this.key = key;
      this.revisions = Collections.unmodifiableList(new ArrayList<>(revisions));
      evaluation = ResourceIntent.evaluate(key, this.revisions);
    }

    /** Evidence of a removal operation, not permission to execute it yet. */
    public String removalDirective(UUID device) throws IOException
    {
      return ResourceIntent.removalDirective(key, revisions, device);
    }

    public String ownershipToken(UUID workspace, UUID device, UUID epoch)
    {
      if (evaluation.state() != ResourceIntent.State.READY || evaluation.heads().size() != 1 ||
          !evaluation.scope().wants(device)) return null;
      return WorkspaceMapOwnership.token(workspace, device, epoch, evaluation.heads().iterator().next());
    }

    /** Only explicit removal causally following the original download authorization. */
    public String ownedRemovalDirective(UUID workspace, UUID device, UUID epoch, String token) throws IOException
    {
      String head = WorkspaceMapOwnership.head(workspace, device, epoch, token);
      String directive = removalDirective(device);
      return WorkspaceMapOwnership.descendsFrom(revisions, directive, head) ? directive : null;
    }

    public WorkspaceRevision automaticMerge() throws IOException
    {
      return ResourceIntent.merge(key, revisions);
    }
  }

  private final List<Entry> entries;
  private final boolean complete;

  public ResourceInventory(WorkspaceReplica.Snapshot snapshot) throws IOException
  {
    complete = snapshot.sharedComplete();
    List<Entry> result = new ArrayList<>();
    for (UUID id : snapshot.objectIds(ResourceIntent.KIND))
    {
      List<WorkspaceRevision> revisions = snapshot.revisionsFor(id, ResourceIntent.KIND);
      if (revisions.isEmpty()) throw new IOException("Resource history missing");
      ResourceIntent.Key key = ResourceIntent.keyOf(revisions.get(0));
      if (!id.equals(key.id())) throw new IOException("Resource identity mismatch");
      result.add(new Entry(key, revisions));
    }
    entries = Collections.unmodifiableList(result);
  }

  public boolean complete() { return complete; }
  public List<Entry> entries() { return entries; }
}
