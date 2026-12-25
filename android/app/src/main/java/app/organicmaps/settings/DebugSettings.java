package app.organicmaps.settings;

import android.content.Context;
import androidx.preference.PreferenceManager;

/** Optional developer UI, separate from normal instruments and privacy controls. */
public final class DebugSettings
{
  public static final String KEY = "exploresense_debug_functions";
  private DebugSettings() {}

  public static boolean isEnabled(Context context)
  {
    return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(KEY, false);
  }
}
