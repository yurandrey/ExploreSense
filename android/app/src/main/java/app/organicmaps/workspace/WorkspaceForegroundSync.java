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
  private static volatile long generation;
  private static long lastNoteScan = -INTERVAL;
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
    lastNoteScan = -INTERVAL;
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

  /** Request a prompt scan after connecting a workspace or closing a note
   * view. Coalesced on the existing foreground scheduler, no new worker. */
  public static void requestSoon()
  {
    MAIN.post(() -> {
      if (!visible(owner.get())) return;
      lastNoteScan = -INTERVAL;
      MAIN.removeCallbacks(TICK);
      MAIN.postDelayed(TICK, 1500);
    });
  }

  private static void tick()
  {
    Activity activity = owner.get();
    if (!visible(activity)) return;
    MAIN.postDelayed(TICK, INTERVAL);
    if (running) return;
    running = true;
    long token = generation;
    long now = SystemClock.elapsedRealtime();
    boolean checkNotes = now - lastNoteScan >= INTERVAL;
    if (checkNotes) lastNoteScan = now;
    Context context = activity.getApplicationContext();
    ThreadPool.getStorage().execute(() -> {
      WorkspaceSession session = null;
      ActiveWorkspace binding = null;
      boolean markdownProgress = false;
      try
      {
        binding = ActiveWorkspace.read(context);
        if (binding != null)
        {
          if (generation != token) throw new java.io.IOException("Foreground changed");
          session = WorkspaceSession.load(context, binding, context.getString(R.string.es_ws_default_device));
          if (!session.missingKnown.isEmpty() && generation == token)
            session = session.retryKnownAutomatically(context, () -> generation == token);
          // Merge only the direct additive siblings whose provenance is validated.
          // Any destructive or ambiguous fork remains visible for manual review.
          if (session.inventory.complete() && generation == token)
            for (ResourceInventory.Entry entry : session.inventory.entries())
              if (entry.evaluation.canMergeAdditions())
              {
                session = session.mergeAdditions(context, entry);
                break;
              }
          if (checkNotes && !session.inventory.complete() && generation == token)
            WorkspaceNoteSyncStatus.failed(binding);
          if (checkNotes && session.inventory.complete() && generation == token)
          {
            boolean notesSucceeded = false;
            try
            {
              session = session.synchronizeNotesAutomatically(context, () -> generation == token);
              notesSucceeded = true;
            }
            catch (Exception ex)
            {
              if (generation == token) WorkspaceNoteSyncStatus.failed(binding);
              // Refresh after a partially published note batch. Resource actions
              // must not use a snapshot captured before a failed publication.
              session = WorkspaceSession.load(context, binding, context.getString(R.string.es_ws_default_device));
            }
            if(notesSucceeded && generation==token && session.inventory.complete() &&
                !session.hasIncomingNoteRemoval() && !app.organicmaps.settings.NotesStore.workspaceViewOpen())
              try
              {
                var previous=WorkspaceNoteSyncStatus.getImages(binding);
                String cursor=previous==null || previous.batch==null?null:previous.batch.cursor();
                var images=session.synchronizeImagesAutomatically(context,()->generation==token,cursor);
                if(generation==token) WorkspaceNoteSyncStatus.imagesSucceeded(binding,images);
              }
              catch(Exception ignored)
              {
                if(generation==token) WorkspaceNoteSyncStatus.imagesFailed(binding);
              }
            // The ordinary note pass comes first: its acknowledgement is
            // required for any automatic editable-file observation.
            if (notesSucceeded && generation == token && session.inventory.complete() && !session.hasIncomingNoteRemoval())
              try
              {
                markdownProgress = session.synchronizeMarkdownAutomatically(context, () -> generation == token);
              }
              catch (Exception ignored)
              {
                // A failed observation can leave a published immutable
                // record. The next ordinary scan revalidates that history.
                // Do not mark the independent ordinary note pass failed.
              }
          }
        }
      }
      catch (Exception ignored)
      {
        if (binding != null && generation == token) WorkspaceNoteSyncStatus.failed(binding);
        session = null;
      }
      final WorkspaceSession ready = session;
      final boolean markdownChanged = markdownProgress;
      MAIN.post(() -> {
        running = false;
        if (generation != token)
        {
          if (visible(owner.get()))
          {
            MAIN.removeCallbacks(TICK);
            MAIN.postDelayed(TICK, 1500);
          }
          return;
        }
        if (!visible(activity) || ready == null || !ready.inventory.complete()) return;
        try
        {
          ActiveWorkspace.requireCurrent(context, ready.binding);
          if (markdownChanged) requestSoon();
          // Keep the native unlink on a resumed map activity until the
          // broader Android lifecycle has been validated. Do not retain a
          // candidate across an activity or binding change.
          if (ready.hasIncomingNoteRemoval() && activity instanceof app.organicmaps.MwmActivity)
          {
            try
            {
              ready.applyIncomingNoteRemoval(context);
              // A new scan verifies actual absence and advances the baseline.
              requestSoon();
            }
            catch (Exception ex)
            {
              WorkspaceNoteSyncStatus.failed(ready.binding);
              // Normal periodic scan retries with newly reviewed contents.
            }
            return;
          }
          long observedNow = SystemClock.elapsedRealtime();
          if (observedNow - lastAvailability >= INTERVAL)
          {
            WorkspaceAvailability.publish(context, ready);
            lastAvailability = observedNow;
          }
          // One safely owned removal or download per scan. Unproven ownership
          // remains a locally reviewed operation; never infer from availability.
          // Until native removal has been validated on all screens, keep its
          // inherited map-activity safety boundary. Downloads work on all screens.
          for (ResourceInventory.Entry entry : ready.inventory.entries())
            if (activity instanceof app.organicmaps.MwmActivity &&
                MapResourceAdapter.applyOwnedRemoval(context, ready, entry) == MapResourceAdapter.RemovalResult.SUBMITTED)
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
