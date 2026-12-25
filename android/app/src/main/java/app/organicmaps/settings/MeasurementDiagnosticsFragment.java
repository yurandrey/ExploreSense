package app.organicmaps.settings;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.location.GnssStatusCompat;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.location.LocationHelper;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Local diagnostic observations only, no location requests or persistent recording. */
@Keep
public final class MeasurementDiagnosticsFragment extends BaseXmlSettingsFragment implements SensorEventListener
{
  private final Handler handler = new Handler(Looper.getMainLooper());
  private LocationHelper location;
  private SensorManager sensors;
  private Sensor selected;
  private boolean registered;
  private float[] values;
  private long timestamp = -1, interval = -1, count;
  private int accuracy = -1;
  private Preference live;
  private Preference providers;
  private Preference satellites;
  private final Runnable refresh = new Runnable() {
    @Override public void run()
    {
      if (!isResumed() || location == null) return;
      refreshPosition();
      refreshSensor();
      handler.postDelayed(this, 500);
    }
  };

  @Override protected int getXmlResources() { return R.xml.prefs_measurement_diagnostics; }

  @Override public void onCreatePreferences(Bundle state, String root)
  {
    super.onCreatePreferences(state, root);
    Context context = requireContext();
    sensors = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
    providers = getPreference("diagnostics_providers");
    satellites = getPreference("diagnostics_satellites");
    live = getPreference("diagnostics_sensor_live");
    PreferenceCategory category = getPreference("diagnostics_sensor_list");
    List<Sensor> available = sensors == null ? new ArrayList<>() : sensors.getSensorList(Sensor.TYPE_ALL);
    for (Sensor sensor : available)
    {
      Preference entry = new Preference(context);
      entry.setPersistent(false);
      entry.setTitle(sensor.getName());
      entry.setSummary(specifications(sensor));
      entry.setOnPreferenceClickListener(pref -> { selectSensor(sensor); return true; });
      category.addPreference(entry);
    }
    category.setTitle(getString(R.string.es_diag_sensor_count, available.size()));
  }

  private String specifications(Sensor sensor)
  {
    return sensor.getVendor() + " · " + sensor.getStringType() + "\n" +
        getString(R.string.es_diag_sensor_specs, sensor.getMaximumRange(), sensor.getResolution(),
            sensor.getPower(), sensor.getMinDelay() / 1000.0, sensor.getReportingMode());
  }

  private void selectSensor(Sensor sensor)
  {
    stopSensor();
    selected = sensor;
    values = null;
    timestamp = -1;
    interval = -1;
    count = 0;
    accuracy = -1;
    if (isResumed()) startSensor();
    refreshSensor();
  }

  private void startSensor()
  {
    if (sensors == null || selected == null || registered) return;
    if (selected.getReportingMode() == Sensor.REPORTING_MODE_ONE_SHOT ||
        selected.getReportingMode() == Sensor.REPORTING_MODE_SPECIAL_TRIGGER) return;
    try { registered = sensors.registerListener(this, selected, 100_000, handler); }
    catch (RuntimeException ignored) { registered = false; }
  }

  private void stopSensor()
  {
    if (sensors != null) sensors.unregisterListener(this);
    registered = false;
    values = null;
    timestamp = -1;
    interval = -1;
    count = 0;
    accuracy = -1;
  }

  @Override public void onResume()
  {
    super.onResume();
    location = MwmApplication.from(requireContext()).getLocationHelper();
    location.setDetailedDiagnostics(true);
    startSensor();
    refresh.run();
  }

  @Override public void onPause()
  {
    handler.removeCallbacks(refresh);
    stopSensor();
    if (location != null) location.setDetailedDiagnostics(false);
    location = null;
    super.onPause();
  }

  @Override public void onSensorChanged(SensorEvent event)
  {
    if (!registered || event.sensor != selected || event.timestamp <= timestamp) return;
    if (timestamp > 0) interval = event.timestamp - timestamp;
    timestamp = event.timestamp;
    values = event.values.clone();
    accuracy = event.accuracy;
    ++count;
  }

  @Override public void onAccuracyChanged(Sensor sensor, int value)
  {
    if (registered && sensor == selected) accuracy = value;
  }

  private String age(long stamp)
  {
    long now = SystemClock.elapsedRealtimeNanos();
    return stamp <= 0 || stamp > now ? "—" : String.format(Locale.getDefault(), "%.1f s", (now - stamp) / 1e9);
  }

  private String number(double value)
  {
    return Double.isNaN(value) || Double.isInfinite(value) ? "—" : String.format(Locale.getDefault(), "%.2f", value);
  }

  private void refreshSensor()
  {
    if (selected == null)
    {
      live.setSummary(R.string.es_diag_select_sensor);
      return;
    }
    StringBuilder result = new StringBuilder(selected.getName()).append("\n").append(specifications(selected));
    if (!registered) result.append("\n").append(getString(R.string.es_diag_sensor_not_subscribed));
    if (values != null)
    {
      result.append("\n").append(getString(R.string.es_diag_raw_values)).append(": ");
      for (int i = 0; i < values.length; i++)
      {
        if (i != 0) result.append("; ");
        result.append(number(values[i]));
      }
      result.append("\n").append(getString(R.string.es_diag_sample_status, count,
          interval > 0 ? number(interval / 1e6) + " ms" : "—",
          interval > 0 ? number(1e9 / interval) + " Hz" : "—", age(timestamp),
          accuracy < 0 ? "—" : Integer.toString(accuracy)));
    }
    live.setSummary(result.toString());
  }

  private void refreshPosition()
  {
    StringBuilder text = new StringBuilder(location.getProviderName()).append("\n")
        .append(getString(R.string.es_diag_requested_providers, location.getRegisteredProviders()));
    LocationManager manager = (LocationManager) requireContext().getSystemService(Context.LOCATION_SERVICE);
    if (manager != null)
      for (String provider : manager.getAllProviders())
      {
        boolean enabled = false;
        try { enabled = manager.isProviderEnabled(provider); }
        catch (RuntimeException ignored) {}
        text.append("\n").append(provider).append(": ").append(getString(
            enabled ? R.string.es_diagnostic_yes : R.string.es_diagnostic_no));
      }
    for (Location fix : location.getDetailedFixes())
    {
      text.append("\n\n").append(fix.getProvider()).append(" · ").append(age(fix.getElapsedRealtimeNanos()))
          .append("\n").append(String.format(Locale.US, "%.7f, %.7f", fix.getLatitude(), fix.getLongitude()))
          .append("\n").append(getString(R.string.es_diag_hacc)).append(": ")
          .append(fix.hasAccuracy() ? number(fix.getAccuracy()) + " m" : "—")
          .append("\n").append(getString(R.string.es_diag_ellipsoid)).append(": ")
          .append(fix.hasAltitude() ? number(fix.getAltitude()) + " m" : "—");
      if (Build.VERSION.SDK_INT >= 26)
        text.append("\n").append(getString(R.string.es_diag_vacc)).append(": ")
            .append(fix.hasVerticalAccuracy() ? number(fix.getVerticalAccuracyMeters()) + " m" : "—");
      if (Build.VERSION.SDK_INT >= 34)
        text.append("\n").append(getString(R.string.es_diag_msl)).append(": ")
            .append(fix.hasMslAltitude() ? number(fix.getMslAltitudeMeters()) + " m" : "—")
            .append(" · ").append(fix.hasMslAltitudeAccuracy() ? "±" + number(fix.getMslAltitudeAccuracyMeters()) + " m" : "—");
    }
    providers.setSummary(text.toString());
    GnssStatusCompat status = location.getDetailedGnssStatus();
    StringBuilder sv = new StringBuilder(getString(R.string.es_diag_ttff,
        location.getTtffMs() < 0 ? "—" : number(location.getTtffMs() / 1000.0) + " s"));
    sv.append("\n").append(getString(R.string.es_diag_status_age, age(location.getDetailedGnssTimeNs())));
    if (status != null)
      for (int i = 0; i < status.getSatelliteCount(); ++i)
      {
        sv.append("\n").append(constellation(status.getConstellationType(i))).append(" ")
            .append(status.getSvid(i)).append(" · C/N₀ ").append(number(status.getCn0DbHz(i))).append(" dB-Hz")
            .append(" · ").append(number(status.getAzimuthDegrees(i))).append("°/")
            .append(number(status.getElevationDegrees(i))).append("°");
        if (status.hasCarrierFrequencyHz(i))
          sv.append(" · ").append(number(status.getCarrierFrequencyHz(i) / 1e6)).append(" MHz");
        sv.append(" · ").append(status.hasEphemerisData(i) ? "E" : "–")
            .append(status.hasAlmanacData(i) ? "A" : "–").append(status.usedInFix(i) ? "U" : "–");
      }
    satellites.setSummary(sv.toString());
  }

  private static String constellation(int type)
  {
    return switch (type)
    {
      case 1 -> "GPS"; case 2 -> "SBAS"; case 3 -> "GLONASS"; case 4 -> "QZSS";
      case 5 -> "BeiDou"; case 6 -> "Galileo"; case 7 -> "NavIC"; default -> "?";
    };
  }
}
