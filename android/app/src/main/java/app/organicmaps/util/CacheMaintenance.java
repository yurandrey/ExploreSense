package app.organicmaps.util;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.preference.PreferenceManager;
import java.io.File;
import java.io.IOException;

/** Explicitly requested one-shot cleanup of OS-managed temporary cache only.
 * Runs before the map engine starts. */
public final class CacheMaintenance
{
  private static final String REQUEST = "exploresense_clear_cache_on_launch";
  private static final String RESULT = "exploresense_cache_cleanup_result";

  private CacheMaintenance() {}

  public static boolean schedule(Context context)
  {
    return PreferenceManager.getDefaultSharedPreferences(context).edit()
        .putBoolean(REQUEST, true).remove(RESULT).commit();
  }

  public static boolean pending(Context context)
  {
    return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(REQUEST, false);
  }

  public static String lastResult(Context context)
  {
    return PreferenceManager.getDefaultSharedPreferences(context).getString(RESULT, "");
  }

  public static void runPending(Context context)
  {
    SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
    if (!prefs.getBoolean(REQUEST, false)) return;
    if (!prefs.edit().remove(REQUEST).commit()) return;
    boolean success = false;
    try
    {
      File root = context.getCacheDir().getCanonicalFile();
      File[] children = root.listFiles();
      if (children != null)
      {
        success = true;
        for (File child : children)
          success &= remove(root, child, 0);
      }
    }
    catch (IOException | SecurityException ignored) {}
    prefs.edit().putString(RESULT, success ? "ok" : "partial").apply();
  }

  private static boolean remove(File root, File file, int depth) throws IOException
  {
    if (depth > 64) return false;
    File canonical = file.getCanonicalFile();
    if (!canonical.equals(file.getAbsoluteFile()))
      return file.delete(); // Do not follow symbolic links.
    if (!canonical.getPath().startsWith(root.getPath() + File.separator))
      return false;
    boolean success = true;
    if (file.isDirectory())
    {
      File[] children = file.listFiles();
      if (children == null) return false;
      for (File child : children)
        success &= remove(root, child, depth + 1);
    }
    return file.delete() && success;
  }
}
