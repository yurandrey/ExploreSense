package app.organicmaps.settings;

import android.content.Context;
import app.organicmaps.sdk.util.DebugFunctions;

/** Optional developer UI, separate from normal instruments and privacy controls. */
public final class DebugSettings
{
  public static final String KEY = DebugFunctions.KEY;
  private DebugSettings() {}

  public static boolean isEnabled(Context context)
  {
    return DebugFunctions.isEnabled(context);
  }
}
