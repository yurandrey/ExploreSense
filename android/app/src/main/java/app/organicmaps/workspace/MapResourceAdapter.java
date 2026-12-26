package app.organicmaps.workspace;

import androidx.annotation.UiThread;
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

  /** Recheck immediately, then delegate one action to the original downloader.
   * Physical deletion is intentionally not enabled until workspace UI consent
   * and native/Android integration tests are in place. */
  public static ResourceReconciler.Action reconcileDownload(ResourceInventory inventory,
      ResourceInventory.Entry entry, UUID device, boolean retryAllowed)
  {
    ResourceReconciler.Action action = plan(inventory, entry, device, retryAllowed);
    switch (action)
    {
      case DOWNLOAD: MapManagerHelper.startDownload(entry.key.resource); break;
      case RETRY: MapManagerHelper.retryDownload(entry.key.resource); break;
      default: break;
    }
    return action;
  }
}
