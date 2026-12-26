package app.organicmaps.workspace;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.Nullable;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import app.organicmaps.R;
import app.organicmaps.downloader.MapManagerHelper;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.util.ConnectionState;
import app.organicmaps.sdk.util.concurrency.ThreadPool;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/** Manual map-download entry point. With no connected workspace the inherited
 * path is unchanged. With a workspace, metadata is committed before downloads. */
public final class WorkspaceMapDownloads
{
  private static final Handler MAIN = new Handler(Looper.getMainLooper());
  private static final Set<Activity> BUSY = java.util.Collections.newSetFromMap(new WeakHashMap<>());
  private WorkspaceMapDownloads() {}

  private static boolean visible(Activity activity)
  {
    return !activity.isFinishing() && !activity.isDestroyed() &&
        (!(activity instanceof LifecycleOwner owner) ||
            owner.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED));
  }

  public static void request(Activity activity, String root, @Nullable Runnable onAccept)
  {
    if (!visible(activity) || !BUSY.add(activity)) return;
    Context context = activity.getApplicationContext();
    ThreadPool.getStorage().execute(() -> {
      ActiveWorkspace binding = null;
      boolean ok = false;
      try { binding = ActiveWorkspace.read(context); ok = true; }
      catch (Exception ignored) {}
      final ActiveWorkspace selected = binding;
      final boolean readOk = ok;
      MAIN.post(() -> {
        BUSY.remove(activity);
        if (!visible(activity)) return;
        if (!readOk) { fallback(activity, root, onAccept); return; }
        if (selected == null)
        {
          MapManagerHelper.warn3gAndDownload(activity, root, onAccept);
          return;
        }
        List<String> leaves = new ArrayList<>();
        if (!MapManager.nativeListWorkspaceMapLeaves(root, leaves) || leaves.isEmpty() ||
            leaves.size() > WorkspaceDownloadBatch.MAX_MAPS)
        {
          fallback(activity, root, onAccept);
          return;
        }
        List<ResourceIntent.Key> keys = new ArrayList<>();
        try
        {
          for (String id : leaves)
          {
            ResourceIntent.Key key = new ResourceIntent.Key(MapResourceAdapter.PROVIDER, MapResourceAdapter.TYPE, id);
            if (!MapResourceAdapter.supports(key)) throw new IllegalArgumentException("Invalid catalogue leaf");
            keys.add(key);
          }
        }
        catch (RuntimeException ex) { fallback(activity, root, onAccept); return; }
        new PaletteAlertDialogBuilder(activity)
            .setTitle(R.string.es_ws_download_scope)
            .setMessage(activity.getString(R.string.es_ws_download_scope_count, keys.size()))
            .setPositiveButton(R.string.es_ws_download_all, (d,w) -> save(activity, selected, root, keys, true, onAccept))
            .setNegativeButton(R.string.es_ws_download_here, (d,w) -> save(activity, selected, root, keys, false, onAccept))
            .setNeutralButton(android.R.string.cancel, null).show();
      });
    });
  }

  /** Route download has its own existing aggregate consent/progress dialog.
   * Reuse the same leaf intent model, but leave native route requests independent
   * of automatic removal ownership. Never start a stale dialog callback. */
  public static void requestRoute(Activity activity, String[] roots,
                                  java.util.function.BooleanSupplier valid, Runnable submit)
  {
    if (!visible(activity) || !valid.getAsBoolean() || !BUSY.add(activity)) return;
    Context context = activity.getApplicationContext();
    long cancelToken = WorkspaceDownloadControl.cancelGeneration();
    ThreadPool.getStorage().execute(() -> {
      ActiveWorkspace binding = null;
      boolean ok = false;
      try { binding = ActiveWorkspace.read(context); ok = true; }
      catch (Exception ignored) {}
      final ActiveWorkspace selected = binding;
      final boolean readOk = ok;
      MAIN.post(() -> {
        BUSY.remove(activity);
        if (!routeValid(activity, valid, cancelToken)) return;
        if (!readOk) { routeFallback(activity, valid, cancelToken, submit); return; }
        if (selected == null)
        {
          try { ActiveWorkspace.requireCurrent(context, null); submit.run(); }
          catch (Exception ex) { routeFallback(activity, valid, cancelToken, submit); }
          return;
        }
        List<ResourceIntent.Key> keys = routeKeys(roots);
        if (keys == null) { routeFallback(activity, valid, cancelToken, submit); return; }
        new PaletteAlertDialogBuilder(activity)
            .setTitle(R.string.es_ws_download_scope)
            .setMessage(activity.getString(R.string.es_ws_download_scope_count, keys.size()))
            .setPositiveButton(R.string.es_ws_download_all, (d,w) ->
                saveRoute(activity, selected, roots, keys, true, valid, cancelToken, submit))
            .setNegativeButton(R.string.es_ws_download_here, (d,w) ->
                saveRoute(activity, selected, roots, keys, false, valid, cancelToken, submit))
            .setNeutralButton(android.R.string.cancel, null).show();
      });
    });
  }

  private static boolean routeValid(Activity activity, java.util.function.BooleanSupplier valid, long token)
  {
    return visible(activity) && valid.getAsBoolean() && WorkspaceDownloadControl.cancelGeneration() == token;
  }

  private static List<ResourceIntent.Key> routeKeys(String[] roots)
  {
    Set<ResourceIntent.Key> unique = new java.util.LinkedHashSet<>();
    try
    {
      for (String root : roots)
      {
        List<String> leaves = new ArrayList<>();
        if (!MapManager.nativeListWorkspaceMapLeaves(root, leaves) || leaves.isEmpty()) return null;
        for (String id : leaves)
        {
          ResourceIntent.Key key = new ResourceIntent.Key(MapResourceAdapter.PROVIDER, MapResourceAdapter.TYPE, id);
          if (!MapResourceAdapter.supports(key)) return null;
          unique.add(key);
          if (unique.size() > WorkspaceDownloadBatch.MAX_MAPS) return null;
        }
      }
      return unique.isEmpty() ? null : new ArrayList<>(unique);
    }
    catch (RuntimeException ex) { return null; }
  }

  private static void routeFallback(Activity activity, java.util.function.BooleanSupplier valid,
                                    long token, Runnable submit)
  {
    if (!routeValid(activity, valid, token)) return;
    new PaletteAlertDialogBuilder(activity).setMessage(R.string.es_ws_download_unavailable)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.es_ws_download_untracked, (d,w) -> {
          if (routeValid(activity, valid, token)) submit.run();
        }).show();
  }

  private static void saveRoute(Activity activity, ActiveWorkspace binding, String[] roots,
                                List<ResourceIntent.Key> keys, boolean all,
                                java.util.function.BooleanSupplier valid, long token, Runnable submit)
  {
    if (!routeValid(activity, valid, token) || !BUSY.add(activity)) return;
    Context context = activity.getApplicationContext();
    ThreadPool.getStorage().execute(() -> {
      WorkspaceSession current = null;
      try
      {
        current = WorkspaceSession.load(context, binding, context.getString(R.string.es_ws_default_device))
            .requestMaps(context, keys, all);
      }
      catch (Exception ignored) {}
      final WorkspaceSession ready = current;
      MAIN.post(() -> {
        BUSY.remove(activity);
        if (!routeValid(activity, valid, token)) return;
        try
        {
          if (ready != null && keys.equals(routeKeys(roots)) &&
              ready.ownershipEpoch.equals(ActiveWorkspace.ownershipEpoch(context, binding)) &&
              WorkspaceDownloadBatch.approved(ready.inventory, ready.device.id(), keys, all))
          {
            submit.run();
            return;
          }
        }
        catch (Exception ignored) {}
        routeFallback(activity, valid, token, submit);
      });
    });
  }

  private static void fallback(Activity activity, String root, @Nullable Runnable onAccept)
  {
    if (!visible(activity)) return;
    new PaletteAlertDialogBuilder(activity).setMessage(R.string.es_ws_download_unavailable)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.es_ws_download_untracked, (d,w) ->
            MapManagerHelper.warn3gAndDownload(activity, root, onAccept)).show();
  }

  private static void save(Activity activity, ActiveWorkspace binding, String root,
      List<ResourceIntent.Key> keys, boolean all, @Nullable Runnable onAccept)
  {
    if (!visible(activity) || !BUSY.add(activity)) return;
    long cancelToken = WorkspaceDownloadControl.cancelGeneration();
    Context context = activity.getApplicationContext();
    ThreadPool.getStorage().execute(() -> {
      boolean ok = false;
      try
      {
        WorkspaceSession.load(context, binding, context.getString(R.string.es_ws_default_device))
            .requestMaps(context, keys, all);
        ok = true;
      }
      catch (Exception ignored) {}
      final boolean saved = ok;
      MAIN.post(() -> {
        BUSY.remove(activity);
        if (!visible(activity)) return;
        // A later explicit cancellation wins over a delayed scope publication.
        if (WorkspaceDownloadControl.cancelGeneration() != cancelToken)
        {
          notice(activity, R.string.es_ws_download_pending);
          return;
        }
        if (!saved) { fallback(activity, root, onAccept); return; }
        if (!sameCatalogueSelection(root, keys))
        {
          notice(activity, R.string.es_ws_download_pending);
          return;
        }
        WorkspaceDownloadControl.resume(activity, root);
        if (!ConnectionState.INSTANCE.isConnected())
        {
          notice(activity, R.string.es_ws_download_pending);
          return;
        }
        // Keep the original aggregate space and mobile-data consent checks.
        // Re-read the workspace after the consent dialog, before any enqueue.
        MapManagerHelper.warnOn3g(activity, root, () -> apply(activity, binding, root, keys, all, cancelToken, onAccept));
      });
    });
  }

  private static boolean sameCatalogueSelection(String root, List<ResourceIntent.Key> keys)
  {
    List<String> leaves = new ArrayList<>();
    if (!MapManager.nativeListWorkspaceMapLeaves(root, leaves)) return false;
    Set<String> expected = new HashSet<>();
    for (ResourceIntent.Key key : keys) expected.add(key.resource);
    return expected.size() == leaves.size() && expected.equals(new HashSet<>(leaves));
  }

  private static void apply(Activity activity, ActiveWorkspace binding, String root,
      List<ResourceIntent.Key> keys, boolean all, long cancelToken, @Nullable Runnable onAccept)
  {
    if (WorkspaceDownloadControl.cancelGeneration() != cancelToken ||
        !visible(activity) || !BUSY.add(activity)) return;
    Context context = activity.getApplicationContext();
    ThreadPool.getStorage().execute(() -> {
      WorkspaceSession current = null;
      try { current = WorkspaceSession.load(context, binding, context.getString(R.string.es_ws_default_device)); }
      catch (Exception ignored) {}
      final WorkspaceSession ready = current;
      MAIN.post(() -> {
        BUSY.remove(activity);
        if (!visible(activity)) return;
        if (WorkspaceDownloadControl.cancelGeneration() != cancelToken || ready == null ||
            !sameCatalogueSelection(root, keys) ||
            !WorkspaceDownloadBatch.approved(ready.inventory, ready.device.id(), keys, all))
        {
          notice(activity, R.string.es_ws_download_pending);
          return;
        }
        Set<ResourceIntent.Key> wanted = new HashSet<>(keys);
        int submitted = 0;
        try
        {
          ActiveWorkspace.requireCurrent(context, binding);
          for (ResourceInventory.Entry entry : ready.inventory.entries())
            if (wanted.contains(entry.key) &&
                MapResourceAdapter.reconcileDownload(context, ready, entry, false) == ResourceReconciler.Action.DOWNLOAD)
              submitted++;
          if (submitted > 0)
          {
            if (onAccept != null) onAccept.run();
          }
          else notice(activity, R.string.es_ws_download_pending);
        }
        catch (Exception ignored) { notice(activity, R.string.es_ws_download_pending); }
      });
    });
  }

  private static void notice(Activity activity, int message)
  {
    if (visible(activity))
      android.widget.Toast.makeText(activity, message, android.widget.Toast.LENGTH_LONG).show();
  }
}
