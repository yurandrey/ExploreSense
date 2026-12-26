package app.organicmaps.workspace;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import app.organicmaps.R;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.util.concurrency.ThreadPool;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Ordinary downloader removal uses the same workspace intents. Never fall
 * through to a physical group deletion when the shared workspace is unavailable. */
public final class WorkspaceMapRemoval
{
  private static final Handler MAIN = new Handler(Looper.getMainLooper());
  private WorkspaceMapRemoval() {}

  private static boolean visible(Activity activity)
  {
    return !activity.isFinishing() && !activity.isDestroyed() &&
        (!(activity instanceof LifecycleOwner owner) ||
            owner.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED));
  }

  private static void notice(Activity activity, int message)
  {
    if (visible(activity)) new PaletteAlertDialogBuilder(activity).setMessage(message)
        .setPositiveButton(android.R.string.ok, null).show();
  }

  public static void request(Activity activity, String root, Runnable inherited)
  {
    if (!visible(activity)) return;
    Context context = activity.getApplicationContext();
    ThreadPool.getStorage().execute(() -> {
      try
      {
        ActiveWorkspace binding = ActiveWorkspace.read(context);
        WorkspaceSession session = binding == null ? null :
            WorkspaceSession.load(context, binding, context.getString(R.string.es_ws_default_device));
        MAIN.post(() -> {
          if (!visible(activity)) return;
          try
          {
            ActiveWorkspace.requireCurrent(context, binding);
            if (session == null) { inherited.run(); return; }
            if (!session.inventory.complete()) { notice(activity, R.string.es_ws_incomplete); return; }
            List<String> leaves = new ArrayList<>();
            if (!MapManager.nativeListWorkspaceMapLeaves(root, leaves) || leaves.isEmpty())
            {
              notice(activity, R.string.es_ws_remove_unavailable);
              return;
            }
            List<ResourceIntent.Key> keys = new ArrayList<>();
            for (String id : leaves)
            {
              ResourceIntent.Key key = new ResourceIntent.Key(MapResourceAdapter.PROVIDER, MapResourceAdapter.TYPE, id);
              if (!MapResourceAdapter.supports(key)) { notice(activity, R.string.es_ws_remove_unavailable); return; }
              keys.add(key);
            }
            choices(activity, session, keys);
          }
          catch (Exception ex) { notice(activity, R.string.es_ws_failed); }
        });
      }
      catch (Exception ex) { MAIN.post(() -> notice(activity, R.string.es_ws_failed)); }
    });
  }

  private static void choices(Activity activity, WorkspaceSession session, List<ResourceIntent.Key> keys)
  {
    CharSequence[] labels = {activity.getString(R.string.es_ws_remove_here),
        activity.getString(R.string.es_ws_remove_all), activity.getString(R.string.es_ws_retain_only)};
    new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_ws_remove_scope)
        .setItems(labels, (d,w) -> {
          if (w == 2) select(activity, session, keys);
          else confirm(activity, session, keys, w == 0 ? ResourceRemoval.Mode.HERE : ResourceRemoval.Mode.ALL,
              Collections.emptySet());
        }).setNegativeButton(android.R.string.cancel, null).show();
  }

  private static void select(Activity activity, WorkspaceSession session, List<ResourceIntent.Key> keys)
  {
    List<WorkspaceDeviceRecord.Entry> devices = session.devices;
    CharSequence[] names = new CharSequence[devices.size()];
    boolean[] checked = new boolean[devices.size()];
    for (int i = 0; i < devices.size(); i++)
    {
      WorkspaceDeviceRecord.Entry device = devices.get(i);
      if (device.state != WorkspaceHistory.State.LIVE) { notice(activity, R.string.es_ws_conflict); return; }
      names[i] = String.join(" / ", device.names) + " (" + device.id + ")";
      // Group members may differ; preselect only recipients common to all leaves.
      boolean wanted = true;
      for (ResourceIntent.Key key : keys)
      {
        ResourceInventory.Entry found = null;
        for (ResourceInventory.Entry entry : session.inventory.entries())
          if (key.equals(entry.key)) { found = entry; break; }
        if (found == null || found.evaluation.state() != ResourceIntent.State.READY ||
            !found.evaluation.scope().wants(device.id)) { wanted = false; break; }
      }
      checked[i] = wanted;
    }
    new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_ws_retain_only)
        .setMultiChoiceItems(names, checked, (d,w,v) -> checked[w] = v)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, (d,w) -> {
          Set<UUID> selected = new HashSet<>();
          for (int i = 0; i < checked.length; i++) if (checked[i]) selected.add(devices.get(i).id);
          confirm(activity, session, keys, ResourceRemoval.Mode.SELECTED, selected);
        }).show();
  }

  private static void confirm(Activity activity, WorkspaceSession session, List<ResourceIntent.Key> keys,
                              ResourceRemoval.Mode mode, Set<UUID> selected)
  {
    int text = mode == ResourceRemoval.Mode.HERE ? R.string.es_ws_remove_here_confirm :
        mode == ResourceRemoval.Mode.ALL || selected.isEmpty() ? R.string.es_ws_remove_all_confirm :
        R.string.es_ws_retain_confirm;
    new PaletteAlertDialogBuilder(activity)
        .setMessage(activity.getString(R.string.es_ws_remove_count, keys.size()) + "\n" + activity.getString(text) +
            (mode == ResourceRemoval.Mode.SELECTED && keys.size() > 1 ?
                "\n" + activity.getString(R.string.es_ws_retain_group_warning) : ""))
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, (d,w) -> {
          if (!visible(activity)) return;
          Context context = activity.getApplicationContext();
          ThreadPool.getStorage().execute(() -> {
            try
            {
              session.removeMaps(context, keys, mode, selected);
              MAIN.post(() -> notice(activity, R.string.es_ws_remove_saved));
            }
            catch (Exception ex) { MAIN.post(() -> notice(activity, R.string.es_ws_remove_partial)); }
          });
        }).show();
  }
}
