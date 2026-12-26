package app.organicmaps.workspace;

import android.content.Context;
import android.util.AtomicFile;
import android.widget.Toast;
import androidx.annotation.UiThread;
import app.organicmaps.R;
import app.organicmaps.sdk.downloader.MapManager;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Local, persistent pause gate for workspace reconciliation. Explicit
 * cancellation is not a shared removal. Native calls remain on the UI thread. */
@UiThread
public final class WorkspaceDownloadControl
{
  private static DownloadPauseState cached;
  private static boolean failed;
  private static long cancelGeneration;

  public static long cancelGeneration() { return cancelGeneration; }
  private WorkspaceDownloadControl() {}

  private static AtomicFile file(Context context)
  {
    return new AtomicFile(new File(context.getNoBackupFilesDir(), "exploresense-download-pauses"));
  }

  private static DownloadPauseState read(Context context) throws IOException
  {
    AtomicFile file = file(context);
    try (DataInputStream in = new DataInputStream(file.openRead()))
    {
      return DownloadPauseState.read(in);
    }
    catch (FileNotFoundException ex)
    {
      File base = file.getBaseFile();
      if (base.exists() || new File(base.getPath() + ".bak").exists() ||
          new File(base.getPath() + ".new").exists()) throw ex;
      return DownloadPauseState.empty();
    }
  }

  private static DownloadPauseState state(Context context)
  {
    if (cached == null && !failed)
      try { cached = read(context); }
      catch (IOException | RuntimeException ex) { failed = true; }
    return cached;
  }

  private static boolean save(Context context, DownloadPauseState value)
  {
    AtomicFile file = file(context);
    FileOutputStream stream = null;
    try
    {
      stream = file.startWrite();
      DataOutputStream out = new DataOutputStream(stream);
      value.write(out);
      out.flush();
      file.finishWrite(stream);
      stream = null;
      DownloadPauseState verified = read(context);
      if (!value.sameState(verified)) throw new IOException("Pause write not verified");
      cached = verified;
      failed = false;
      return true;
    }
    catch (IOException | RuntimeException ex)
    {
      if (stream != null) file.failWrite(stream);
      failed = true;
      return false;
    }
  }

  private static UUID id(String map)
  {
    return new ResourceIntent.Key(MapResourceAdapter.PROVIDER, MapResourceAdapter.TYPE, map).id();
  }

  private static List<UUID> leaves(String root)
  {
    List<String> names = new ArrayList<>();
    if (!MapManager.nativeListWorkspaceMapLeaves(root, names)) return java.util.Collections.emptyList();
    List<UUID> ids = new ArrayList<>();
    for (String name : names) ids.add(id(name));
    return ids;
  }

  public static boolean paused(Context context, ResourceIntent.Key key)
  {
    DownloadPauseState value = state(context);
    return failed || value == null || value.paused(key.id());
  }

  public static boolean hasPauses(Context context)
  {
    DownloadPauseState value = state(context);
    return failed || value == null || value.hasPauses();
  }

  private static void warn(Context context)
  {
    Toast.makeText(context, R.string.es_ws_pause_error, Toast.LENGTH_LONG).show();
  }

  public static void cancel(Context context, String root)
  {
    cancelGeneration++;
    try
    {
      DownloadPauseState value = state(context);
      // A failed read must never be treated as an empty pause set.
      if (failed || value == null || !save(context, value.pause(leaves(root)))) warn(context);
    }
    catch (RuntimeException ex) { failed = true; warn(context); }
    // Cancellation must still work even if local storage is unavailable.
    MapManager.nativeCancel(root);
  }

  /** Called after explicit manual download/retry consent, not automatic scans. */
  public static void resume(Context context, String root)
  {
    try
    {
      DownloadPauseState value = state(context);
      List<UUID> ids = leaves(root);
      if (failed || value == null) { warn(context); return; }
      if (!ids.isEmpty() && value.hasPauses() && !save(context, value.resume(ids))) warn(context);
    }
    catch (RuntimeException ex) { failed = true; warn(context); }
  }

  public static boolean resumeAll(Context context)
  {
    return save(context, DownloadPauseState.empty());
  }
}
