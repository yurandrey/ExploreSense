package app.organicmaps.sdk.util;

import android.content.Context;
import androidx.preference.PreferenceManager;

/** Shared optional-debug switch; ordinary location and map features do not depend on it. */
public final class DebugFunctions
{
  public static final String KEY = "exploresense_debug_functions";
  private DebugFunctions() {}

  public static boolean isEnabled(Context context)
  {
    return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(KEY, false);
  }
}
