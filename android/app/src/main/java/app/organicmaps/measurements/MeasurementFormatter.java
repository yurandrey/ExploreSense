package app.organicmaps.measurements;

import android.content.Context;
import app.organicmaps.R;
import app.organicmaps.sdk.measurements.Measurement;
import java.util.Locale;

public final class MeasurementFormatter
{
  private MeasurementFormatter() {}

  public static String value(Context context, PhoneMeasurements measurements,
                             Measurement.Quantity quantity, long nowNs)
  {
    Measurement sample = measurements.latest(quantity);
    String result = value(context, sample, nowNs);
    if (quantity != Measurement.Quantity.AUTO_ALTITUDE_M || sample == null) return result;
    return switch (measurements.automaticReference().quality(nowNs))
    {
      case HELD -> context.getString(R.string.es_auto_altitude_held, result);
      case PROVISIONAL -> context.getString(R.string.es_auto_altitude_provisional, result);
      case TRACKING -> result;
      case UNAVAILABLE -> "—";
    };
  }

  public static String value(Context context, Measurement sample, long nowNs)
  {
    if (sample == null || sample.ageNs(nowNs) < 0) return "—";
    if (!sample.isFresh(nowNs) && (sample.quantity == Measurement.Quantity.MAGNETIC_HEADING_DEG ||
                                   sample.quantity == Measurement.Quantity.TRUE_HEADING_DEG ||
                                   sample.quantity == Measurement.Quantity.VERTICAL_SPEED_MPS ||
                                   sample.quantity == Measurement.Quantity.AUTO_ALTITUDE_M))
      return "—";
    Locale locale = Locale.getDefault();
    String result = switch (sample.quantity)
    {
      case PRESSURE_PA -> String.format(locale, "%.1f hPa", sample.value / 100.0);
      case TEMPERATURE_C -> String.format(locale, "%.1f °C", sample.value);
      case HUMIDITY_PERCENT -> String.format(locale, "%.1f %%", sample.value);
      case LIGHT_LX -> String.format(locale, "%.1f lx", sample.value);
      case MAGNETIC_HEADING_DEG, TRUE_HEADING_DEG -> String.format(locale, "%03d°", Math.round(sample.value) % 360);
      case PRESSURE_ALTITUDE_M, CALIBRATED_ALTITUDE_M, AUTO_ALTITUDE_M -> String.format(locale, "%.0f m", sample.value);
      case VERTICAL_SPEED_MPS -> String.format(locale, "%+.1f m/s", sample.value);
    };
    return sample.isFresh(nowNs) ? result : context.getString(R.string.es_instrument_last_value, result);
  }
}
