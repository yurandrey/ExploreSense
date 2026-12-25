package app.organicmaps.settings;

import android.os.Handler;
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
  private final Runnable refresh = new Runnable() {
    @Override public void run()
    {
      if (!isResumed() || subscription == null) return;
      long now = SystemClock.elapsedRealtimeNanos();
      for (Quantity quantity : Quantity.values())
      {
        Measurement sample = measurements.latest(quantity);
        String value = MeasurementFormatter.value(requireContext(), sample, now);
        if (sample != null && sample.ageNs(now) >= 0)
          value += "  ·  " + getString(R.string.es_panel_seconds, sample.ageNs(now) / 1_000_000_000L);
        getPreference("instrument_" + quantity.name()).setSummary(value);
      }
      int quality = switch (measurements.compassQuality(now))
      {
        case LOW -> R.string.es_compass_quality_low;
        case MEDIUM -> R.string.es_compass_quality_medium;
        case HIGH -> R.string.es_compass_quality_high;
        case UNKNOWN -> R.string.es_compass_quality_unknown;
        case UNAVAILABLE -> R.string.es_sensor_unavailable;
      };
      getPreference("instrument_compass_quality").setSummary(quality);
      handler.postDelayed(this, 500);
    }
  };

  @Override protected int getXmlResources() { return R.xml.prefs_live_instruments; }

  @Override public void onResume()
  {
    super.onResume();
    measurements = MwmApplication.from(requireContext()).getPhoneMeasurements();
    subscription = measurements.subscribe(EnumSet.allOf(Quantity.class));
    refresh.run();
  }

  @Override public void onPause()
  {
    handler.removeCallbacks(refresh);
    if (subscription != null) subscription.close();
    subscription = null;
    measurements = null;
    super.onPause();
  }
}
