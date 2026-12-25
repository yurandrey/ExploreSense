package app.organicmaps.measurements;

import android.content.Context;
import android.location.Location;
import android.os.Build;
import androidx.annotation.RequiresApi;

/** Uses Android's on-device geoid model, without requesting positioning or weather. */
final class PlatformMslAltitude
{
  private PlatformMslAltitude() {}

  static boolean supported() { return Build.VERSION.SDK_INT >= 34; }

  /** Worker thread only; changes only the private copy of Location. */
  static Location convert(Context context, Location copy)
  {
    if (!supported()) return null;
    return Api34.convert(context, copy);
  }

  @RequiresApi(34)
  private static final class Api34
  {
    // All callers use the serial storage executor.
    private static final android.location.altitude.AltitudeConverter CONVERTER =
        new android.location.altitude.AltitudeConverter();

    static Location convert(Context context, Location copy)
    {
      try
      {
        if (!copy.hasMslAltitude() || !copy.hasMslAltitudeAccuracy())
          CONVERTER.addMslAltitudeToLocation(context, copy);
        return copy.hasMslAltitude() && copy.hasMslAltitudeAccuracy() ? copy : null;
      }
      catch (java.io.IOException | RuntimeException ignored) { return null; }
    }
  }
}
