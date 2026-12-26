package app.organicmaps.workspace;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import app.organicmaps.R;
import app.organicmaps.downloader.MapManagerHelper;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.sdk.util.ConnectionState;
import app.organicmaps.sdk.util.concurrency.ThreadPool;
import java.lang.ref.WeakReference;
import java.util.function.BooleanSupplier;

/** Foreground-only reconciliation. No service, alarm or network sync transport.
 * Shared folder reads are serialized with other workspace storage tasks. */
public final class WorkspaceForegroundSync
{
  private static final Handler MAIN = new Handler(Looper.getMainLooper());
  private static final long INTERVAL = 60_000L;
  private static WeakReference<Activity> owner = new WeakReference<>(null);
  private static long generation;
  private static boolean running;
  private static final Runnable TICK = WorkspaceForegroundSync::tick;
  private static final java.util.Map<String, Long> locationChecks = new java.util.HashMap<>();
  private WorkspaceForegroundSync() {}

  private static boolean visible(Activity activity)
  {
    return activity != null && owner.get() == activity && !activity.isFinishing() && !activity.isDestroyed() &&
        (!(activity instanceof LifecycleOwner lifecycle) ||
            lifecycle.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED));
  }

  public static void resume(Activity activity)
  {
    owner = new WeakReference<>(activity);
    generation++;
    MAIN.removeCallbacks(TICK);
    MAIN.postDelayed(TICK, 1500);
  }

  public static void pause(Activity activity)
  {
    if (owner.get() != activity) return;
    owner.clear();
    generation++;
    MAIN.removeCallbacks(TICK);
    locationChecks.clear();
  }

  private static void tick()
  {
    Activity activity = owner.get();
    if (!visible(activity)) return;
    MAIN.postDelayed(TICK, INTERVAL);
    if (running) return;
    running = true;
    long token = generation;
    Context context = activity.getApplicationContext();
    ThreadPool.getStorage().execute(() -> {
      WorkspaceSession session = null;
      try
      {
        ActiveWorkspace binding = ActiveWorkspace.read(context);
        if (binding != null)
          session = WorkspaceSession.load(context, binding, context.getString(R.string.es_ws_default_device));
      }
      catch (Exception ignored) {}
      final WorkspaceSession ready = session;
      MAIN.post(() -> {
        running = false;
        if (generation != token || !visible(activity) || ready == null || !ready.inventory.complete()) return;
        try
        {
          ActiveWorkspace.requireCurrent(context, ready.binding);
          // One request at a time: use current aggregate free space on the next pass.
          for (ResourceInventory.Entry entry : ready.inventory.entries())
          {
            if (MapResourceAdapter.plan(ready.inventory, entry, ready.device.id(), false) !=
                ResourceReconciler.Action.DOWNLOAD) continue;
            MapResourceAdapter.reconcileDownload(ready.inventory, entry, ready.device.id(), false);
            MAIN.removeCallbacks(TICK);
            MAIN.postDelayed(TICK, 5_000L);
            break;
          }
        }
        catch (Exception ignored) {}
      });
    });
  }

  /** Existing Wi-Fi location autodownload must respect explicit exclusions.
   * With a workspace, unlisted regions are not implicitly registered or loaded.
   * The normal manual button remains available. Without workspace retain old behavior. */
  public static void locationDownload(Activity activity, String id, BooleanSupplier stillRequested)
  {
    // onResume may run before Lifecycle reports RESUMED; only the deferred
    // side effect requires the full foreground check.
    if (owner.get() != activity || activity.isFinishing() || activity.isDestroyed()) return;
    long now = SystemClock.elapsedRealtime();
    Long previous = locationChecks.get(id);
    if (previous != null && now - previous < INTERVAL) return;
    if (locationChecks.size() >= 128) locationChecks.clear();
    locationChecks.put(id, now);
    long token = generation;
    Context context = activity.getApplicationContext();
    ThreadPool.getStorage().execute(() -> {
      try
      {
        ActiveWorkspace binding = ActiveWorkspace.read(context);
        // The periodic reconciliation handles wanted maps when connected.
        if (binding != null) return;
        MAIN.post(() -> {
          if (generation != token || !visible(activity)) return;
          try
          {
            ActiveWorkspace.requireCurrent(context, null);
            if (stillRequested.getAsBoolean() && Config.isAutodownloadEnabled() && ConnectionState.INSTANCE.isWifiConnected() &&
                MapManager.nativeIsWorkspaceMapLeaf(id) &&
                MapManager.nativeGetStatus(id) == app.organicmaps.sdk.downloader.CountryItem.STATUS_DOWNLOADABLE &&
                MapManager.nativeHasSpaceToDownloadCountry(id))
              MapManagerHelper.startDownload(id);
          }
          catch (Exception ignored) {}
        });
      }
      catch (Exception ignored) {}
    });
  }
}
