package app.organicmaps.workspace;

import android.content.Context;
import java.io.IOException;
import java.util.List;
import java.util.Set;

/** Storage-thread operations for the selected workspace. No native map calls. */
public final class WorkspaceSession
{
  public final ActiveWorkspace binding;
  public final WorkspaceDeviceIdentity device;
  public final ResourceInventory inventory;
  public final List<WorkspaceDeviceRecord.Entry> devices;
  public final Set<String> missingKnown;

  private WorkspaceSession(ActiveWorkspace binding, WorkspaceDeviceIdentity device,
                           WorkspaceReplica.Snapshot snapshot) throws IOException
  {
    this.binding = binding;
    this.device = device;
    inventory = new ResourceInventory(snapshot);
    devices = WorkspaceDeviceRecord.entries(snapshot);
    missingKnown = snapshot.missingFromShared();
  }

  public static WorkspaceSession load(Context context, ActiveWorkspace binding, String initialName) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    WorkspaceReplica replica = workspace.replica();
    WorkspaceDeviceIdentity device = workspace.device(initialName);
    WorkspaceReplica.Snapshot snapshot = replica.refresh();
    if (snapshot.sharedComplete())
    {
      WorkspaceRevision registration = WorkspaceDeviceRecord.registration(snapshot, device.id(), device.name());
      if (registration != null)
      {
        replica.publish(registration);
        snapshot = replica.refresh();
      }
    }
    ActiveWorkspace.requireCurrent(context, binding);
    return new WorkspaceSession(binding, device, snapshot);
  }

  public WorkspaceSession rename(Context context, String name) throws IOException
  {
    binding.open(context).renameDevice(name);
    return load(context, binding, name);
  }

  /** User explicitly restores missing immutable records to the same workspace. */
  public WorkspaceSession retryKnown(Context context) throws IOException
  {
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    for (String id : missingKnown)
      if (fresh.missingFromShared().contains(id)) replica.retryKnown(id);
    return load(context, binding, device.name());
  }

  /** Only additive user actions are exposed at this integration checkpoint.
   * Check exact reviewed heads again before appending, never overwrite a conflict. */
  public WorkspaceSession synchronize(Context context, ResourceInventory.Entry entry, boolean all) throws IOException
  {
    if (!inventory.complete() || !inventory.entries().contains(entry) ||
        entry.evaluation.state() != ResourceIntent.State.READY)
      throw new IOException("Resource not ready");
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    if (!fresh.sharedComplete()) throw new IOException("Workspace inventory incomplete");
    List<WorkspaceRevision> revisions = fresh.revisionsFor(entry.key.id(), ResourceIntent.KIND);
    ResourceIntent.Evaluation current = ResourceIntent.evaluate(entry.key, revisions);
    if (current.state() != ResourceIntent.State.READY || !current.heads().equals(entry.evaluation.heads()))
      throw new IOException("Resource changed; refresh");
    ResourceScope scope = current.scope();
    if (all ? !scope.equals(ResourceScope.all()) : !scope.wants(device.id()))
    {
      ResourceIntent.Action action = all ? ResourceIntent.Action.SYNC_ALL : ResourceIntent.Action.SYNC_HERE;
      replica.publish(ResourceIntent.operation(entry.key, action).append(device.id(), revisions));
    }
    return load(context, binding, device.name());
  }

  /** Adopt an explicitly selected existing map. Never overwrite an existing
   * intent, including a removed or excluded map. Caller validates the local map. */
  public WorkspaceSession adoptMap(Context context, ResourceIntent.Key key, boolean all) throws IOException
  {
    if (!inventory.complete() || !MapResourceAdapter.PROVIDER.equals(key.provider) ||
        !MapResourceAdapter.TYPE.equals(key.type))
      throw new IOException("Map not ready for adoption");
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    if (!fresh.sharedComplete() || !fresh.revisionsFor(key.id(), ResourceIntent.KIND).isEmpty())
      throw new IOException("Resource changed; refresh");
    ResourceIntent.Action action = all ? ResourceIntent.Action.SYNC_ALL : ResourceIntent.Action.SYNC_HERE;
    replica.publish(ResourceIntent.operation(key, action).append(device.id(), java.util.Collections.emptyList()));
    return load(context, binding, device.name());
  }

  /** Explicit downloader request; register all selected leaf intents before
   * enqueueing any payload. A failed publication is never silently rolled back. */
  public WorkspaceSession requestMaps(Context context, List<ResourceIntent.Key> keys, boolean all) throws IOException
  {
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    for (WorkspaceRevision change : WorkspaceDownloadBatch.prepare(fresh, device.id(), keys, all))
    {
      ActiveWorkspace.requireCurrent(context, binding);
      replica.publish(change);
    }
    WorkspaceSession result = load(context, binding, device.name());
    if (!WorkspaceDownloadBatch.approved(result.inventory, device.id(), keys, all))
      throw new IOException("Map scope changed during publication");
    return result;
  }

  public WorkspaceSession mergeAdditions(Context context, ResourceInventory.Entry entry) throws IOException
  {
    if (!inventory.complete() || !inventory.entries().contains(entry) || !entry.evaluation.canMergeAdditions())
      throw new IOException("Resource not mergeable");
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    List<WorkspaceRevision> revisions = fresh.revisionsFor(entry.key.id(), ResourceIntent.KIND);
    ResourceIntent.Evaluation current = ResourceIntent.evaluate(entry.key, revisions);
    if (!fresh.sharedComplete() || !current.heads().equals(entry.evaluation.heads()) || !current.canMergeAdditions())
      throw new IOException("Resource changed; refresh");
    replica.publish(ResourceIntent.merge(entry.key, revisions));
    return load(context, binding, device.name());
  }
}
