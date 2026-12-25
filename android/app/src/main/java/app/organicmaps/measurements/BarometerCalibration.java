package app.organicmaps.measurements;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.preference.PreferenceManager;
import app.organicmaps.sdk.measurements.InstrumentMath;

/** Local, explicitly set reference for the phone barometer. Never stores coordinates.
 * Not copied to portable backups because a reference depends on local weather and time. */
public final class BarometerCalibration
{
  private static final String REFERENCE = "es_barometer_reference_pa";
  private static final String TIME = "es_barometer_calibration_time";
  private final SharedPreferences preferences;

  public BarometerCalibration(Context context)
  {
    preferences = PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext());
  }

  public double referencePa()
  {
    try
    {
      double value = Double.longBitsToDouble(preferences.getLong(REFERENCE, 0));
      return InstrumentMath.validReferencePressure(value) ? value : Double.NaN;
    }
    catch (ClassCastException ignored) { return Double.NaN; }
  }

  public long calibrationTimeMs()
  {
    try { return preferences.getLong(TIME, 0); }
    catch (ClassCastException ignored) { return 0; }
  }

  public boolean setReferencePa(double value)
  {
    if (!InstrumentMath.validReferencePressure(value)) return false;
    return preferences.edit().putLong(REFERENCE, Double.doubleToRawLongBits(value))
        .putLong(TIME, System.currentTimeMillis()).commit();
  }

  public boolean clear() { return preferences.edit().remove(REFERENCE).remove(TIME).commit(); }
}
