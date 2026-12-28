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
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.Locale;

/** Local diagnostic observations only, no location requests or persistent recording. */
@Keep
public final class MeasurementDiagnosticsFragment extends BaseXmlSettingsFragment
{
  private final Handler handler = new Handler(Looper.getMainLooper());
  private LocationHelper location;
  private String sourceKind = "index";
  private String providerName;
  private static final String KIND = "diagnostic_kind";
  private static final String PROVIDER = "diagnostic_provider";
  private static final String SENSOR_INDEX = "diagnostic_sensor_index";
  private static final String SENSOR_IDENTITY = "diagnostic_sensor_identity";
  private SensorManager sensors;
  private Sensor selected;
  private boolean registered;
  private SensorEventListener sensorListener;
  private float[] values;
  private long timestamp = -1, interval = -1, count;
  private int accuracy = -1;
  private Preference live;
  private Preference providers;
  private Preference satellites;
  private DiagnosticChartPreference chart;
  private ProviderDiagnosticSession providerTest;
  private RawGnssDiagnosticSession rawGnss;
  private Preference providerTestButton;
  private Preference providerTestResult;
  private Preference nmeaResult;
  private Preference rawResult;
  private final Runnable refresh = new Runnable() {
    @Override public void run()
    {
      if (!isResumed() || location == null) return;
      if ("provider".equals(sourceKind) || "gnss".equals(sourceKind)) refreshPosition();
      if ("sensor".equals(sourceKind)) refreshSensor();
      if ("provider".equals(sourceKind)) refreshProviderTest();
      if ("raw".equals(sourceKind)) refreshRaw();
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
    chart = getPreference("diagnostics_chart");
    providerTestButton = getPreference("diagnostics_test_button");
    providerTestResult = getPreference("diagnostics_test_result");
    nmeaResult = getPreference("diagnostics_nmea");
    rawResult = getPreference("diagnostics_raw");
    PreferenceCategory category = getPreference("diagnostics_sensor_list");
    PreferenceCategory position = getPreference("diagnostics_provider_list");
    Preference explanation = getPreference("diagnostics_explanation");
    Bundle args = getArguments();
    sourceKind = args == null ? "index" : args.getString(KIND, "index");
    providerName = args == null ? null : args.getString(PROVIDER);
    List<Sensor> available = sensors == null ? new ArrayList<>() : sensors.getSensorList(Sensor.TYPE_ALL);
    boolean index = "index".equals(sourceKind);
    category.setVisible(index);
    position.setVisible(index);
    explanation.setVisible(true);
    explanation.setTitle(R.string.es_ui_diagnostics_help);
    if ("provider".equals(sourceKind)) explanation.setSummary(DiagnosticPurpose.provider(providerName));
    if ("gnss".equals(sourceKind)) explanation.setSummary(R.string.es_purpose_gnss);
    if ("raw".equals(sourceKind)) explanation.setSummary(R.string.es_purpose_raw_gnss);
    providers.setVisible("provider".equals(sourceKind));
    satellites.setVisible("gnss".equals(sourceKind));
    live.setVisible("sensor".equals(sourceKind));
    chart.setVisible("gnss".equals(sourceKind) || "sensor".equals(sourceKind));
    chart.setSkyMode("gnss".equals(sourceKind));
    providerTestButton.setVisible("provider".equals(sourceKind));
    providerTestResult.setVisible("provider".equals(sourceKind));
    nmeaResult.setVisible("raw".equals(sourceKind));
    rawResult.setVisible("raw".equals(sourceKind));
    if ("provider".equals(sourceKind))
    {
      providerTest = new ProviderDiagnosticSession(context, providerName);
      providerTestButton.setEnabled(providerTest.available());
      providerTestButton.setOnPreferenceClickListener(pref -> {
        if (providerTest.running()) providerTest.stop();
        else if (!providerTest.start())
          android.widget.Toast.makeText(requireContext(), R.string.es_diag_test_failed, android.widget.Toast.LENGTH_SHORT).show();
        refreshProviderTest();
        return true;
      });
    }
    if ("sensor".equals(sourceKind))
    {
      int sensorIndex = args == null ? -1 : args.getInt(SENSOR_INDEX, -1);
      if (sensorIndex >= 0 && sensorIndex < available.size())
      {
        Sensor sensor = available.get(sensorIndex);
        if (identity(sensor).equals(args.getString(SENSOR_IDENTITY))) selected = sensor;
      }
      if (selected == null)
      {
        explanation.setSummary(R.string.es_diag_sensor_unavailable_now);
        live.setSummary(R.string.es_diag_sensor_unavailable_now);
      }
      else
      {
        explanation.setSummary(DiagnosticPurpose.sensor(selected.getType()));
        live.setTitle(selected.getName());
      }
      return;
    }
    if (!index) return;

    LocationManager manager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
    Set<String> names = new LinkedHashSet<>();
    if (manager != null)
      try { names.addAll(manager.getAllProviders()); }
      catch (RuntimeException ignored) {}
    LocationHelper helper = MwmApplication.from(context).getLocationHelper();
    if ("GoogleFusedLocationProvider".equals(helper.getProviderName())) names.add("fused");
    for (app.organicmaps.sdk.location.ProviderDiagnostics.Stats stats : helper.getProviderDiagnostics())
      names.add(stats.provider);
    for (String name : names)
    {
      Preference entry = new Preference(context);
      entry.setPersistent(false);
      entry.setTitle(app.organicmaps.maplayer.LocationSourceLabel.describe(context, name));
      entry.setSummary(name);
      entry.setFragment(MeasurementDiagnosticsFragment.class.getName());
      entry.getExtras().putString(KIND, "provider");
      entry.getExtras().putString(PROVIDER, name);
      position.addPreference(entry);
    }
    Preference gnss = new Preference(context);
    gnss.setPersistent(false);
    gnss.setTitle(R.string.es_diag_satellites);
    gnss.setFragment(MeasurementDiagnosticsFragment.class.getName());
    gnss.getExtras().putString(KIND, "gnss");
    position.addPreference(gnss);
    Preference raw = new Preference(context);
    raw.setPersistent(false);
    raw.setTitle(R.string.es_diag_raw_title);
    raw.setFragment(MeasurementDiagnosticsFragment.class.getName());
    raw.getExtras().putString(KIND, "raw");
    position.addPreference(raw);

    ArrayList<Integer> order=new ArrayList<>();
    for(int n=0;n<available.size();n++) order.add(n);
    java.text.Collator collator=java.text.Collator.getInstance();
    order.sort((a,b)->collator.compare(available.get(a).getName(),available.get(b).getName()));
    for(int n:order)
    {
      Sensor sensor = available.get(n);
      Preference entry = new Preference(context);
      entry.setPersistent(false);
      entry.setTitle(sensor.getName());
      // Keep hardware details on the individual diagnostic page, not repeated in the index.
      entry.setSummary(sensor.getVendor()+" · "+sensor.getStringType());
      entry.setFragment(MeasurementDiagnosticsFragment.class.getName());
      entry.getExtras().putString(KIND, "sensor");
      entry.getExtras().putInt(SENSOR_INDEX, n);
      entry.getExtras().putString(SENSOR_IDENTITY, identity(sensor));
      category.addPreference(entry);
    }
    category.setTitle(getString(R.string.es_diag_sensor_count, available.size()));
  }

  private static String identity(Sensor sensor)
  {
    return sensor.getType() + "|" + sensor.getStringType() + "|" + sensor.getName() + "|" +
        sensor.getVendor() + "|" + sensor.getVersion();
  }

  private String specifications(Sensor sensor)
  {
    return sensor.getVendor() + " · " + sensor.getStringType() + "\n" +
        getString(R.string.es_diag_sensor_specs, sensor.getMaximumRange(), sensor.getResolution(),
            sensor.getPower(), sensor.getMinDelay() / 1000.0, sensor.getReportingMode());
  }

  private void startSensor()
  {
    if (sensors == null || selected == null || registered) return;
    if (selected.getReportingMode() == Sensor.REPORTING_MODE_ONE_SHOT ||
        selected.getReportingMode() == Sensor.REPORTING_MODE_SPECIAL_TRIGGER) return;
    SensorEventListener listener=new SensorEventListener()
    {
      @Override public void onSensorChanged(SensorEvent event)
      {
        if(sensorListener==this && isResumed()) acceptSensor(event);
      }

      @Override public void onAccuracyChanged(Sensor sensor,int value)
      {
        if(sensorListener==this && isResumed() && registered && sensor==selected) accuracy=value;
      }
    };
    sensorListener=listener;
    try { registered = sensors.registerListener(listener, selected, 100_000, handler); }
    catch (RuntimeException ignored) { registered = false; }
    if(!registered) sensorListener=null;
  }

  private void stopSensor()
  {
    SensorEventListener old=sensorListener;
    sensorListener=null;
    registered = false;
    if (sensors != null && old!=null) sensors.unregisterListener(old);
    values = null;
    timestamp = -1;
    interval = -1;
    count = 0;
    accuracy = -1;
  }

  @Override public void onResume()
  {
    super.onResume();
    if ("index".equals(sourceKind)) return;
    location = MwmApplication.from(requireContext()).getLocationHelper();
    if ("provider".equals(sourceKind) || "gnss".equals(sourceKind))
      location.setDetailedDiagnostics(true);
    if ("sensor".equals(sourceKind)) startSensor();
    if ("raw".equals(sourceKind) && Build.VERSION.SDK_INT >= 24)
    {
      rawGnss = new RawGnssDiagnosticSession(requireContext());
      rawGnss.start();
    }
    refresh.run();
  }

  @Override public void onPause()
  {
    handler.removeCallbacks(refresh);
    stopSensor();
    if (providerTest != null) providerTest.stop();
    if (Build.VERSION.SDK_INT >= 24 && rawGnss != null) rawGnss.stop();
    rawGnss = null;
    chart.clear();
    providers.setSummary((CharSequence) null);
    satellites.setSummary((CharSequence) null);
    live.setSummary((CharSequence) null);
    providerTestResult.setSummary((CharSequence) null);
    nmeaResult.setSummary((CharSequence) null);
    rawResult.setSummary((CharSequence) null);
    if (location != null && ("provider".equals(sourceKind) || "gnss".equals(sourceKind)))
      location.setDetailedDiagnostics(false);
    location = null;
    super.onPause();
  }

  @Override public void onDestroyView()
  {
    handler.removeCallbacks(refresh);
    stopSensor();
    if (chart != null) chart.releaseView();
    super.onDestroyView();
  }

  private void acceptSensor(SensorEvent event)
  {
    if (!registered || event.sensor != selected || event.timestamp <= timestamp) return;
    if (timestamp > 0) interval = event.timestamp - timestamp;
    timestamp = event.timestamp;
    values = event.values.clone();
    accuracy = event.accuracy;
    ++count;
    chart.offer(timestamp, values);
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
      live.setSummary(R.string.es_diag_sensor_unavailable_now);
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
    chart.redraw();
  }

  private void refreshPosition()
  {
    if ("provider".equals(sourceKind))
    {
      refreshProvider();
      return;
    }
    GnssStatusCompat status = location.getDetailedGnssStatus();
    chart.updateSatellites(status, location.getDetailedGnssTimeNs());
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

  private void refreshProvider()
  {
    StringBuilder text = new StringBuilder(providerName == null ? "—" : providerName)
        .append("\n").append(location.getProviderName())
        .append("\n").append(getString(R.string.es_diag_requested_providers, location.getRegisteredProviders()));
    LocationManager manager = (LocationManager) requireContext().getSystemService(Context.LOCATION_SERVICE);
    if (manager != null && providerName != null)
    {
      try
      {
        if (manager.getAllProviders().contains(providerName))
          text.append("\n").append(getString(R.string.es_diag_provider_enabled,
              getString(manager.isProviderEnabled(providerName) ? R.string.es_diagnostic_yes : R.string.es_diagnostic_no)));
      }
      catch (RuntimeException ignored) {}
    }
    text.append("\n").append(getString(R.string.es_diag_provider_requested_interval, location.getRequestedIntervalMs()));
    for (app.organicmaps.sdk.location.ProviderDiagnostics.Stats stats : location.getProviderDiagnostics())
      if (stats.provider.equals(providerName))
      {
        text.append("\n").append(getString(R.string.es_provider_stats,
            stats.provider, stats.received, stats.accepted,
            stats.intervalNs < 0 ? "—" : number(stats.intervalNs / 1e6) + " ms",
            Float.isNaN(stats.accuracyM) ? "—" : number(stats.accuracyM) + " m",
            age(stats.lastFixNs)));
        break;
      }
    boolean found = false;
    for (Location fix : location.getDetailedFixes())
    {
      String name = fix.getProvider() == null ? "unknown" : fix.getProvider();
      if (!name.equals(providerName)) continue;
      found = true;
      text.append("\n\n").append(age(fix.getElapsedRealtimeNanos()))
          .append("\n").append(String.format(Locale.US, "%.7f, %.7f", fix.getLatitude(), fix.getLongitude()))
          .append("\n").append(getString(R.string.es_diag_hacc)).append(": ")
          .append(fix.hasAccuracy() ? number(fix.getAccuracy()) + " m" : "—")
          .append("\n").append(getString(R.string.es_diag_ellipsoid)).append(": ")
          .append(fix.hasAltitude() ? number(fix.getAltitude()) + " m" : "—")
          .append("\n").append(getString(R.string.es_diag_speed)).append(": ")
          .append(fix.hasSpeed() ? number(fix.getSpeed()) + " m/s" : "—")
          .append("\n").append(getString(R.string.es_diag_bearing)).append(": ")
          .append(fix.hasBearing() ? number(fix.getBearing()) + "°" : "—");
      if (Build.VERSION.SDK_INT >= 26)
        text.append("\n").append(getString(R.string.es_diag_vacc)).append(": ")
            .append(fix.hasVerticalAccuracy() ? number(fix.getVerticalAccuracyMeters()) + " m" : "—");
      if (Build.VERSION.SDK_INT >= 34)
        text.append("\n").append(getString(R.string.es_diag_msl)).append(": ")
            .append(fix.hasMslAltitude() ? number(fix.getMslAltitudeMeters()) + " m" : "—")
            .append(" · ").append(fix.hasMslAltitudeAccuracy() ? "±" + number(fix.getMslAltitudeAccuracyMeters()) + " m" : "—");
      break;
    }
    if (!found) text.append("\n\n").append(getString(R.string.es_diag_wait_source));
    providers.setSummary(text.toString());
  }

  private void refreshProviderTest()
  {
    if (providerTest == null) return;
    providerTestButton.setTitle(providerTest.running() ? R.string.es_diag_test_stop : R.string.es_diag_test_start);
    if (!providerTest.running())
    {
      providerTestResult.setSummary(providerTest.available() ? R.string.es_diag_test_idle : R.string.es_diag_test_unavailable);
      return;
    }
    StringBuilder text = new StringBuilder(getString(R.string.es_diag_test_stats,
        providerTest.count(), providerTest.intervalNs() > 0 ? number(providerTest.intervalNs() / 1e6) : "—",
        providerTest.firstFixNs() >= 0 ? number(providerTest.firstFixNs() / 1e9) : "—"));
    Location fix = providerTest.latest();
    if (fix != null)
    {
      text.append("\n").append(String.format(Locale.US, "%.7f, %.7f", fix.getLatitude(), fix.getLongitude()))
          .append(" · ").append(age(fix.getElapsedRealtimeNanos()))
          .append("\n").append(getString(R.string.es_diag_hacc)).append(": ")
          .append(fix.hasAccuracy() ? number(fix.getAccuracy()) + " m" : "—")
          .append("\n").append(getString(R.string.es_diag_ellipsoid)).append(": ")
          .append(fix.hasAltitude() ? number(fix.getAltitude()) + " m" : "—");
      if (Build.VERSION.SDK_INT >= 26)
        text.append("\n").append(getString(R.string.es_diag_vacc)).append(": ")
            .append(fix.hasVerticalAccuracy() ? number(fix.getVerticalAccuracyMeters()) + " m" : "—");
      if (Build.VERSION.SDK_INT >= 34)
        text.append("\n").append(getString(R.string.es_diag_msl)).append(": ")
            .append(fix.hasMslAltitude() ? number(fix.getMslAltitudeMeters()) + " m" : "—");
    }
    providerTestResult.setSummary(text.toString());
  }

  private void refreshRaw()
  {
    if (Build.VERSION.SDK_INT < 24 || rawGnss == null)
    {
      nmeaResult.setSummary(R.string.es_diag_raw_unavailable);
      rawResult.setSummary(R.string.es_diag_raw_unavailable);
      return;
    }
    nmeaResult.setSummary(rawGnss.nmeaSummary());
    rawResult.setSummary(rawGnss.rawSummary());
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
