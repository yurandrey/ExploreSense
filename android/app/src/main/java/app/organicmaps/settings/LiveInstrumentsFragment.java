package app.organicmaps.settings;

import android.os.Bundle;
import android.os.Handler;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import app.organicmaps.measurements.BarometerCalibration;
import app.organicmaps.sdk.measurements.InstrumentMath;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import java.text.DateFormat;
import java.util.Date;
import java.util.Locale;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.Keep;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.measurements.MeasurementFormatter;
import app.organicmaps.measurements.PhoneMeasurements;
import app.organicmaps.sdk.measurements.Measurement;
import app.organicmaps.sdk.measurements.Measurement.Quantity;
import java.util.EnumSet;

@Keep
public final class LiveInstrumentsFragment extends BaseXmlSettingsFragment
{
  private final Handler handler = new Handler(Looper.getMainLooper());
  private PhoneMeasurements.Subscription subscription;
  private PhoneMeasurements measurements;
  private final Runnable refreshCompass = new Runnable() {
    @Override public void run()
    {
      if (!isResumed() || subscription == null || measurements == null) return;
      InstrumentDisplayPreference display = getPreference("instrument_display");
      display.update(measurements.latest(Quantity.MAGNETIC_HEADING_DEG),
          measurements.latest(Quantity.TRUE_HEADING_DEG), measurements.latest(Quantity.VERTICAL_SPEED_MPS));
      handler.postDelayed(this, 40);
    }
  };
  private final Runnable refresh = new Runnable() {
    @Override public void run()
    {
      if (!isResumed() || subscription == null) return;
      long now = SystemClock.elapsedRealtimeNanos();
      for (Quantity quantity : Quantity.values())
      {
        Measurement sample = measurements.latest(quantity);
        String value = quantity == Quantity.AUTO_ALTITUDE_M ?
            MeasurementFormatter.value(requireContext(), measurements, quantity, now) :
            MeasurementFormatter.value(requireContext(), sample, now);
        if (sample != null && sample.ageNs(now) >= 0)
          value += "  ·  " + getString(R.string.es_panel_seconds, sample.ageNs(now) / 1_000_000_000L);
        getPreference("instrument_" + quantity.name()).setSummary(value);
      }
      var gnss = measurements.latestGnssHeight();
      getPreference("instrument_gnss_egm2008").setSummary(gnss == null ? "—" :
          getString(R.string.es_ui_gnss_egm2008_value, gnss.height().meters(), gnss.inputAccuracyM()));
      int quality = switch (measurements.compassQuality(now))
      {
        case LOW -> R.string.es_compass_quality_low;
        case MEDIUM -> R.string.es_compass_quality_medium;
        case HIGH -> R.string.es_compass_quality_high;
        case UNKNOWN -> R.string.es_compass_quality_unknown;
        case UNAVAILABLE -> R.string.es_sensor_unavailable;
      };
      getPreference("instrument_compass_quality").setSummary(quality);
      BarometerCalibration calibration = measurements.barometerCalibration();
      double reference = calibration.referencePa();
      long time = calibration.calibrationTimeMs();
      getPreference("instrument_calibration_status").setSummary(Double.isNaN(reference) ?
          getString(R.string.es_calibration_none) :
          getString(R.string.es_calibration_status, reference / 100.0,
              time > 0 ? DateFormat.getDateTimeInstance().format(new Date(time)) : "—"));
      getPreference("instrument_calibration_reset").setEnabled(!Double.isNaN(reference));
      app.organicmaps.sdk.measurements.AutomaticAltitudeReference auto = measurements.automaticReference();
      String autoStatus;
      if (!measurements.supportsAutomaticAltitude())
        autoStatus = getString(R.string.es_auto_altitude_unsupported);
      else if (measurements.isGeoidUnavailable())
        autoStatus = getString(R.string.es_ui_geoid_altitude_missing);
      else if (auto.quality(now) == app.organicmaps.sdk.measurements.AutomaticAltitudeReference.Quality.UNAVAILABLE)
        autoStatus = getString(R.string.es_auto_altitude_wait);
      else
        autoStatus = getString(R.string.es_auto_altitude_status, auto.referencePa(now) / 100.0,
            auto.referenceAgeNs(now) / 1_000_000_000L, auto.sampleCount(now), auto.inputAccuracyM(now));
      getPreference("instrument_auto_reference").setSummary(autoStatus);
      handler.postDelayed(this, 500);
    }
  };

  @Override protected int getXmlResources() { return R.xml.prefs_live_instruments; }

  @Override public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);
    getPreference("instrument_help").setOnPreferenceClickListener(pref -> {
      new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_ui_instruments_help)
          .setMessage(R.string.es_instruments_explanation)
          .setPositiveButton(android.R.string.ok,null).show();
      return true;
    });
    getPreference("instrument_inclinometer").setOnPreferenceClickListener(pref -> openTilt(false));
    getPreference("instrument_level").setOnPreferenceClickListener(pref -> openTilt(true));
    getPreference("instrument_steps").setOnPreferenceClickListener(pref ->
        openInstrument(StepCounterFragment.class, R.string.es_steps_title, null));
    getPreference("instrument_stopwatch").setOnPreferenceClickListener(pref -> openTime(false));
    getPreference("instrument_timers").setOnPreferenceClickListener(pref -> openTime(true));
    getPreference("instrument_speedometer").setOnPreferenceClickListener(pref -> {
      var manager = getParentFragmentManager();
      if (isResumed() && !manager.isStateSaved() &&
          manager.findFragmentByTag(app.organicmaps.maplayer.SpeedometerDialog.TAG) == null)
        new app.organicmaps.maplayer.SpeedometerDialog().show(manager,app.organicmaps.maplayer.SpeedometerDialog.TAG);
      return true;
    });
    getPreference("instrument_geodesy").setOnPreferenceClickListener(pref ->
        openInstrument(GeodesyFragment.class, R.string.es_geo_title, null));
    getPreference("instrument_calibration_height").setOnPreferenceClickListener(pref -> {
      showCalibration(true);
      return true;
    });
    getPreference("instrument_calibration_pressure").setOnPreferenceClickListener(pref -> {
      showCalibration(false);
      return true;
    });
    getPreference("instrument_calibration_reset").setOnPreferenceClickListener(pref -> {
      if (measurements != null)
        new PaletteAlertDialogBuilder(requireContext())
            .setMessage(R.string.es_calibration_reset_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, (dialog, which) -> {
              if (measurements != null && !measurements.barometerCalibration().clear())
                showCalibrationError();
            }).show();
      return true;
    });
  }

  private boolean openTilt(boolean level)
  {
    Bundle args = new Bundle();
    args.putBoolean(TiltInstrumentFragment.ARG_LEVEL, level);
    return openInstrument(TiltInstrumentFragment.class, level ? R.string.es_level : R.string.es_inclinometer, args);
  }

  private boolean openTime(boolean timers)
  {
    Bundle args = new Bundle();
    args.putBoolean(TimeInstrumentFragment.ARG_TIMERS, timers);
    return openInstrument(TimeInstrumentFragment.class,
        timers ? R.string.es_timers_title : R.string.es_stopwatch_title, args);
  }

  private boolean openInstrument(Class<? extends androidx.fragment.app.Fragment> type, int title, Bundle args)
  {
    if (!isResumed() || !(requireActivity() instanceof app.organicmaps.base.BaseToolbarActivity activity))
      return false;
    activity.stackFragment(type, getString(title), args);
    return true;
  }

  private void showCalibrationError()
  {
    if (isAdded())
      new PaletteAlertDialogBuilder(requireContext()).setMessage(R.string.es_calibration_save_error)
          .setPositiveButton(android.R.string.ok, null).show();
  }

  private void showCalibration(boolean fromHeight)
  {
    if (measurements == null || !isResumed()) return;
    EditText input = new EditText(requireContext());
    input.setSingleLine(true);
    input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL |
        (fromHeight ? InputType.TYPE_NUMBER_FLAG_SIGNED : 0));
    input.setHint(fromHeight ? R.string.es_calibration_height_hint : R.string.es_calibration_pressure_hint);
    if (!fromHeight)
    {
      double reference = measurements.barometerCalibration().referencePa();
      if (!Double.isNaN(reference))
        input.setText(String.format(Locale.getDefault(), "%.2f", reference / 100.0));
    }
    FrameLayout container = new FrameLayout(requireContext());
    int padding = Math.round(24 * getResources().getDisplayMetrics().density);
    container.setPadding(padding, 0, padding, 0);
    container.addView(input, new FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
    AlertDialog dialog = new PaletteAlertDialogBuilder(requireContext())
        .setTitle(fromHeight ? R.string.es_calibration_height : R.string.es_calibration_pressure)
        .setMessage(fromHeight ? R.string.es_calibration_height_help : R.string.es_calibration_pressure_help)
        .setView(container)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, null).create();
    dialog.show();
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
      if (measurements == null || !isResumed()) { dialog.dismiss(); return; }
      double entered;
      try
      {
        entered = Double.parseDouble(input.getText().toString().trim().replace(',', '.'));
      }
      catch (NumberFormatException ignored) { entered = Double.NaN; }
      double reference = entered * 100.0;
      if (fromHeight)
      {
        if (!(entered >= -500 && entered <= 11000))
        {
          input.setError(getString(R.string.es_calibration_height_range));
          return;
        }
        Measurement pressure = measurements.latest(Quantity.PRESSURE_PA);
        long now = SystemClock.elapsedRealtimeNanos();
        if (pressure == null || pressure.ageNs(now) < 0 || pressure.ageNs(now) > 5_000_000_000L)
        {
          input.setError(getString(R.string.es_calibration_need_pressure));
          return;
        }
        reference = InstrumentMath.referencePressure(pressure.value, entered);
      }
      if (!InstrumentMath.validReferencePressure(reference))
      {
        input.setError(getString(fromHeight ? R.string.es_calibration_inconsistent : R.string.es_calibration_pressure_range));
        return;
      }
      if (!measurements.barometerCalibration().setReferencePa(reference))
      {
        input.setError(getString(R.string.es_calibration_save_error));
        return;
      }
      dialog.dismiss();
    });
  }

  @Override public void onResume()
  {
    super.onResume();
    measurements = MwmApplication.from(requireContext()).getPhoneMeasurements();
    subscription = measurements.subscribe(EnumSet.allOf(Quantity.class));
    refresh.run();
    refreshCompass.run();
  }

  @Override public void onPause()
  {
    handler.removeCallbacks(refresh);
    handler.removeCallbacks(refreshCompass);
    InstrumentDisplayPreference display = getPreference("instrument_display");
    display.clear();
    if (subscription != null) subscription.close();
    subscription = null;
    measurements = null;
    super.onPause();
  }

  @Override public void onDestroyView()
  {
    InstrumentDisplayPreference display = getPreference("instrument_display");
    display.releaseView();
    super.onDestroyView();
  }
}
