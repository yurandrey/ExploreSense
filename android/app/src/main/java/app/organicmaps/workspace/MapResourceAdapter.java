package app.organicmaps.workspace;

import android.content.Context;
import androidx.annotation.UiThread;
import java.io.IOException;
import app.organicmaps.downloader.MapManagerHelper;
import app.organicmaps.sdk.downloader.CountryItem;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.ConnectionState;
import app.organicmaps.sdk.util.ExploreNetworkPolicy;
import java.util.UUID;

/** Adapter to the existing native map catalogue/foreground downloader. No new
 * transport, download service, file paths or URLs. Only call from foreground
 * UI after refreshing and validating the workspace binding and inventory. */
@UiThread
public final class MapResourceAdapter
{
  public static final String PROVIDER = "comaps";
  public static final String TYPE = "map";
  private MapResourceAdapter() {}

  public static boolean supports(ResourceIntent.Key key)
  {
    return PROVIDER.equals(key.provider) && TYPE.equals(key.type) &&
        MapManager.nativeIsWorkspaceMapLeaf(key.resource);
  }

  public static ResourceReconciler.LocalState state(ResourceIntent.Key key)
  {
    if (!supports(key)) return ResourceReconciler.LocalState.UNKNOWN;
    switch (MapManager.nativeGetStatus(key.resource))
    {
      case CountryItem.STATUS_DOWNLOADABLE: return ResourceReconciler.LocalState.MISSING;
      case CountryItem.STATUS_DONE: return ResourceReconciler.LocalState.INSTALLED;
      case CountryItem.STATUS_UPDATABLE: return ResourceReconciler.LocalState.OUTDATED;
      case CountryItem.STATUS_ENQUEUED: return ResourceReconciler.LocalState.QUEUED;
      case CountryItem.STATUS_PROGRESS: return ResourceReconciler.LocalState.ACTIVE;
      case CountryItem.STATUS_APPLYING: return ResourceReconciler.LocalState.APPLYING;
      case CountryItem.STATUS_FAILED: return ResourceReconciler.LocalState.FAILED;
      default: return ResourceReconciler.LocalState.UNKNOWN;
    }
  }

  private static boolean canRemove(String id, ResourceReconciler.LocalState state)
  {
    RoutingController routing = RoutingController.get();
    if (routing.isPlanning() || routing.isNavigating() || routing.isBuilding() ||
        MapManager.nativeHasUnsavedEditorChanges(id))
      return false;
    if (state == ResourceReconciler.LocalState.INSTALLED || state == ResourceReconciler.LocalState.OUTDATED)
      return MapManager.nativeCanDeleteWorkspaceMap(id);
    return state != ResourceReconciler.LocalState.APPLYING;
  }

  public static ResourceReconciler.Action plan(ResourceInventory inventory, ResourceInventory.Entry entry,
                                               UUID device, boolean retryAllowed)
  {
    if (!inventory.complete() || !inventory.entries().contains(entry) ||
        entry.evaluation.state() != ResourceIntent.State.READY)
      return ResourceReconciler.Action.BLOCKED_HISTORY;
    ResourceIntent.Key key = entry.key;
    if (!supports(key)) return ResourceReconciler.Action.BLOCKED_PROVIDER;
    ResourceReconciler.LocalState local = state(key);
    boolean wanted = entry.evaluation.scope().wants(device);
    boolean network = false, space = false, safeRemoval = false;
    if (wanted && (local == ResourceReconciler.LocalState.MISSING || local == ResourceReconciler.LocalState.FAILED))
    {
      network = ExploreNetworkPolicy.allowsDownloads() && ConnectionState.INSTANCE.isConnected() &&
          (MapManager.nativeIsDownloadOn3gEnabled() || !ConnectionState.INSTANCE.isMobileConnected());
      space = network && MapManager.nativeHasSpaceToDownloadCountry(key.resource);
    }
    else if (!wanted && local != ResourceReconciler.LocalState.UNKNOWN && local != ResourceReconciler.LocalState.MISSING)
      safeRemoval = canRemove(key.resource, local);
    return ResourceReconciler.decide(inventory.complete(), entry.evaluation, device, true, local,
        network, space, retryAllowed, false, safeRemoval);
  }

  public enum RemovalResult { NOT_NEEDED, WAIT, CLAIMED, SUBMITTED }

  /** Only called after explicit local confirmation and a fresh reviewed session.
   * Do not use this as a background reconciliation hook. Native deletion is
   * restricted to directly registered non-bundled leaves. */
  public static RemovalResult applyReviewedRemoval(Context context, WorkspaceSession session,
                                                   ResourceIntent.Key key, String directive)
      throws IOException
  {
    ActiveWorkspace.requireCurrent(context, session.binding);
    ResourceInventory.Entry entry = session.removalEntry(key, directive);
    if (entry == null || !supports(key)) return RemovalResult.WAIT;
    ResourceReconciler.LocalState local = state(key);
    RemovalLedger ledger = new RemovalLedger(context.getNoBackupFilesDir(), session.binding.id, session.device.id());
    if (ledger.claimed(key.id(), directive)) return RemovalResult.CLAIMED;
    if (local == ResourceReconciler.LocalState.MISSING) return RemovalResult.NOT_NEEDED;
    // Do not cancel an in-progress update and accidentally remove an older
    // usable map. The user can retry after the ordinary downloader settles.
    if (local != ResourceReconciler.LocalState.INSTALLED && local != ResourceReconciler.LocalState.OUTDATED)
      return RemovalResult.WAIT;
    if (!canRemove(key.resource, local)) return RemovalResult.WAIT;
    if (!ledger.claim(key.id(), directive)) return RemovalResult.CLAIMED;
    // Same main-thread turn; native entry point repeats the direct-leaf guard.
    // DeleteCountry itself clears its downloader entries; no group cancellation.
    if (!MapManager.nativeDeleteWorkspaceMap(key.resource))
      return RemovalResult.CLAIMED;
    return RemovalResult.SUBMITTED;
  }

  /** Automatic removal only for a map actually downloaded by the current
   * workspace in this process, with a causally later explicit removal.
   * Unowned, restored, retried or replaced files still require local review. */
  public static RemovalResult applyOwnedRemoval(Context context, WorkspaceSession session,
                                                ResourceInventory.Entry entry) throws IOException
  {
    if (!session.inventory.complete() || entry.evaluation.state() != ResourceIntent.State.READY ||
        entry.evaluation.scope().wants(session.device.id()) ||
        !session.inventory.entries().contains(entry) || !supports(entry.key))
      return RemovalResult.WAIT;
    String owner = MapManager.nativeGetWorkspaceMapOwner(entry.key.resource);
    if (owner == null) return RemovalResult.WAIT;
    String directive = entry.ownedRemovalDirective(session.binding.id, session.device.id(), session.ownershipEpoch, owner);
    if (directive == null || session.removalEntry(entry.key, directive) == null)
      return RemovalResult.WAIT;
    if (!session.ownershipEpoch.equals(ActiveWorkspace.ownershipEpoch(context, session.binding)))
      return RemovalResult.WAIT;
    ResourceReconciler.LocalState local = state(entry.key);
    if ((local != ResourceReconciler.LocalState.INSTALLED && local != ResourceReconciler.LocalState.OUTDATED) ||
        !canRemove(entry.key.resource, local))
      return RemovalResult.WAIT;
    RemovalLedger ledger = new RemovalLedger(context.getNoBackupFilesDir(), session.binding.id, session.device.id());
    if (!ledger.claim(entry.key.id(), directive)) return RemovalResult.CLAIMED;
    return ActiveWorkspace.withOwnershipEpoch(context, session.binding, session.ownershipEpoch,
        () -> MapManager.nativeDeleteOwnedWorkspaceMap(entry.key.resource, owner)) ?
        RemovalResult.SUBMITTED : RemovalResult.CLAIMED;
  }

  /** Recheck immediately, then delegate one action to the original downloader. */
  public static ResourceReconciler.Action reconcileDownload(Context context, WorkspaceSession session,
      ResourceInventory.Entry entry, boolean retryAllowed) throws IOException
  {
    if (!session.ownershipEpoch.equals(ActiveWorkspace.ownershipEpoch(context, session.binding)))
      return ResourceReconciler.Action.BLOCKED_HISTORY;
    ResourceReconciler.Action action = plan(session.inventory, entry, session.device.id(), retryAllowed);
    switch (action)
    {
      case DOWNLOAD:
        String token = entry.ownershipToken(session.binding.id, session.device.id(), session.ownershipEpoch);
        if (token == null || !ActiveWorkspace.withOwnershipEpoch(context, session.binding, session.ownershipEpoch,
            () -> MapManagerHelper.startWorkspaceDownload(entry.key.resource, token)))
          return ResourceReconciler.Action.NONE;
        break;
      case RETRY: MapManagerHelper.retryDownload(entry.key.resource); break;
      default: break;
    }
    return action;
  }
}
