package app.organicmaps.location;

import android.content.Context;
import app.organicmaps.R;
import app.organicmaps.sdk.location.TrackMeasurements;
import app.organicmaps.sdk.location.TrackRecorder;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import java.text.NumberFormat;
import java.util.ArrayList;

/** Saved-track statistics. Native code validates point associations before aggregation. */
public final class TrackMeasurementPresentation
{
  private static final int STRIDE = 7;

  public static int label(TrackMeasurements.Field field)
  {
    return switch (field)
    {
      case PRESSURE -> R.string.es_track_field_pressure;
      case TEMPERATURE -> R.string.es_track_field_temperature;
      case HUMIDITY -> R.string.es_track_field_humidity;
      case LIGHT -> R.string.es_track_field_light;
      case VERTICAL_SPEED -> R.string.es_track_field_vertical_speed;
      case PRESSURE_ALTITUDE -> R.string.es_track_field_pressure_altitude;
      case CALIBRATED_ALTITUDE -> R.string.es_track_field_calibrated_altitude;
      case AUTO_ALTITUDE -> R.string.es_track_field_auto_altitude;
      case MAGNETIC_HEADING -> R.string.es_track_field_magnetic_heading;
      case TRUE_HEADING -> R.string.es_track_field_true_heading;
      case POSITION_SPEED -> R.string.es_track_field_position_speed;
      case ELLIPSOID_ALTITUDE -> R.string.es_track_field_ellipsoid_altitude;
      case GNSS_EGM2008_ALTITUDE -> R.string.es_track_field_gnss_egm2008;
      case BAROMETER_EGM2008_ALTITUDE -> R.string.es_track_field_baro_egm2008;
    };
  }

  private static String sources(Context context, int mask)
  {
    int[] labels = {R.string.es_track_source_phone, R.string.es_track_source_gnss,
        R.string.es_track_source_network, R.string.es_track_source_fused, R.string.es_track_source_other};
    ArrayList<String> names = new ArrayList<>();
    for (int i = 0; i < labels.length; ++i)
      if ((mask & (1 << i)) != 0) names.add(context.getString(labels[i]));
    return String.join(", ", names);
  }

  public static void show(Context context, long trackId)
  {
    var fields = TrackMeasurements.Field.values();
    double[] data = TrackRecorder.nativeSavedMeasurementSummary(trackId);
    var builder = new PaletteAlertDialogBuilder(context).setTitle(R.string.es_track_measurements_summary)
        .setPositiveButton(android.R.string.ok, null);
    if (data == null || (data.length != 0 && data.length != fields.length * STRIDE))
    {
      builder.setMessage(R.string.es_track_measurements_invalid).show();
      return;
    }
    if (data.length == 0)
    {
      builder.setMessage(R.string.es_track_measurements_empty).show();
      return;
    }
    NumberFormat number = NumberFormat.getNumberInstance();
    number.setMaximumFractionDigits(3);
    TrackReportView report=new TrackReportView(context);
    boolean any=false;
    for (var field : fields)
    {
      int i = (field.id - 1) * STRIDE;
      long count = (long)data[i];
      if (count == 0) continue;
      any=true;
      ArrayList<String> rows=new ArrayList<>();
      rows.add(context.getString(R.string.es_track_measurement_count,count));
      if (field != TrackMeasurements.Field.MAGNETIC_HEADING && field != TrackMeasurements.Field.TRUE_HEADING)
      {
        rows.add(context.getString(R.string.es_track_measurement_range,
            number.format(data[i+1]),number.format(data[i+2]),field.unit));
        rows.add(context.getString(R.string.es_track_measurement_mean,
            number.format(data[i+3]),field.unit));
      }
      rows.add(context.getString(R.string.es_track_measurement_sources,
          sources(context,(int)data[i+6])));
      rows.add(context.getString(R.string.es_track_measurement_quality,
          (long)data[i+4],(long)data[i+5]));
      report.section(label(field),rows.toArray(new String[0]));
    }
    if(!any)
    {
      builder.setMessage(R.string.es_track_measurements_empty).show();
      return;
    }
    report.help(R.string.es_track_measurements_statistics_help);
    builder.setView(report.root).show();
  }

  private TrackMeasurementPresentation() {}
}
