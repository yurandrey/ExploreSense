package app.organicmaps.settings;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import app.organicmaps.R;
import app.organicmaps.util.PaletteAlertDialogBuilder;

/** Local, read-only inventory. No listener registration or measurement recording. */
final class PhoneSensorsDialog
{
  private PhoneSensorsDialog() {}

  private static final int[] TYPES = {
    Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_MAGNETIC_FIELD,
    Sensor.TYPE_PRESSURE, Sensor.TYPE_AMBIENT_TEMPERATURE, Sensor.TYPE_RELATIVE_HUMIDITY,
    Sensor.TYPE_LIGHT
  };
  private static final int[] LABELS = {
    R.string.es_sensor_acceleration, R.string.es_sensor_gyro, R.string.es_sensor_magnetic,
    R.string.es_sensor_pressure, R.string.es_sensor_temperature, R.string.es_sensor_humidity,
    R.string.es_sensor_light
  };
  private static final String[] UNITS = {"m/s²", "rad/s", "µT", "hPa", "°C", "%", "lx"};

  static void show(Context context)
  {
    SensorManager manager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
    StringBuilder message = new StringBuilder(context.getString(R.string.es_phone_sensors_info));
    for (int i = 0; i < TYPES.length; ++i)
    {
      message.append("\n\n").append(context.getString(LABELS[i])).append(": ");
      Sensor sensor = manager == null ? null : manager.getDefaultSensor(TYPES[i]);
      if (sensor == null)
      {
        message.append(context.getString(R.string.es_sensor_unavailable));
        continue;
      }
      message.append(sensor.getName()).append("\n")
          .append(context.getString(R.string.es_sensor_specs, sensor.getMaximumRange(),
              sensor.getResolution(), UNITS[i]));
      if (sensor.getMinDelay() > 0)
        message.append("\n").append(context.getString(R.string.es_sensor_min_interval,
            sensor.getMinDelay() / 1000.0));
    }
    new PaletteAlertDialogBuilder(context)
        .setTitle(R.string.es_phone_sensors)
        .setMessage(message.toString())
        .setPositiveButton(android.R.string.ok, null).show();
  }
}
