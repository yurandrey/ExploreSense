package app.organicmaps.workspace;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import app.organicmaps.R;
import app.organicmaps.sdk.util.concurrency.ThreadPool;
import java.lang.ref.WeakReference;

/** Foreground-only reconciliation. No service, alarm or network sync transport.
 * Shared folder reads are serialized with other workspace storage tasks. */
public final class WorkspaceForegroundSync
{
  private static final Handler MAIN = new Handler(Looper.getMainLooper());
  private static final long INTERVAL = 60_000L;
  private static WeakReference<Activity> owner = new WeakReference<>(null);
  private static long generation;
  private static boolean running;
  private static long lastAvailability = -INTERVAL;
  private static final Runnable TICK = WorkspaceForegroundSync::tick;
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
    lastAvailability = -INTERVAL;
    MAIN.removeCallbacks(TICK);
    MAIN.postDelayed(TICK, 1500);
  }

  public static void pause(Activity activity)
  {
    if (owner.get() != activity) return;
    owner.clear();
    generation++;
    MAIN.removeCallbacks(TICK);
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
        {
          session = WorkspaceSession.load(context, binding, context.getString(R.string.es_ws_default_device));
          // Merge only the direct additive siblings whose provenance is validated.
          // Any destructive or ambiguous fork remains visible for manual review.
          if (session.inventory.complete())
            for (ResourceInventory.Entry entry : session.inventory.entries())
              if (entry.evaluation.canMergeAdditions())
              {
                session = session.mergeAdditions(context, entry);
                break;
              }
        }
      }
      catch (Exception ignored) { session = null; }
      final WorkspaceSession ready = session;
      MAIN.post(() -> {
        running = false;
        if (generation != token || !visible(activity) || ready == null || !ready.inventory.complete()) return;
        try
        {
          ActiveWorkspace.requireCurrent(context, ready.binding);
          long now = SystemClock.elapsedRealtime();
          if (now - lastAvailability >= INTERVAL)
          {
            WorkspaceAvailability.publish(context, ready);
            lastAvailability = now;
          }
          // One safely owned removal or download per scan. Unproven ownership
          // remains a locally reviewed operation; never infer from availability.
          for (ResourceInventory.Entry entry : ready.inventory.entries())
            if (MapResourceAdapter.applyOwnedRemoval(context, ready, entry) == MapResourceAdapter.RemovalResult.SUBMITTED)
            {
              MAIN.removeCallbacks(TICK);
              MAIN.postDelayed(TICK, 5_000L);
              return;
            }
          // One request at a time: use current aggregate free space on the next pass.
          for (ResourceInventory.Entry entry : ready.inventory.entries())
          {
            if (WorkspaceDownloadControl.paused(context, entry.key)) continue;
            if (MapResourceAdapter.plan(ready.inventory, entry, ready.device.id(), false) !=
                ResourceReconciler.Action.DOWNLOAD) continue;
            if (MapResourceAdapter.reconcileDownload(context, ready, entry, false) != ResourceReconciler.Action.DOWNLOAD)
              continue;
            MAIN.removeCallbacks(TICK);
            MAIN.postDelayed(TICK, 5_000L);
            break;
          }
        }
        catch (Exception ignored) {}
      });
    });
  }

}
