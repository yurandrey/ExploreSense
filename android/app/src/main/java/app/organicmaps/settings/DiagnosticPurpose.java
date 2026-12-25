package app.organicmaps.settings;

import androidx.annotation.StringRes;
import app.organicmaps.R;

/** Explanations of standard Android sensor types. Unknown vendor types remain unknown. */
final class DiagnosticPurpose
{
  private DiagnosticPurpose() {}

  @StringRes static int sensor(int type)
  {
    // Android sensor type IDs are stable; some standard HAL types are not public
    // constants in older SDKs. Use their IDs without accessing newer APIs.
    return switch (type)
    {
      case 1 -> R.string.es_purpose_accel;
      case 2 -> R.string.es_purpose_mag;
      case 3 -> R.string.es_purpose_orientation;
      case 4 -> R.string.es_purpose_gyro;
      case 5 -> R.string.es_purpose_light;
      case 6 -> R.string.es_purpose_pressure;
      case 7 -> R.string.es_purpose_temperature_legacy;
      case 8 -> R.string.es_purpose_proximity;
      case 9 -> R.string.es_purpose_gravity;
      case 10 -> R.string.es_purpose_linear_accel;
      case 11 -> R.string.es_purpose_rotation;
      case 12 -> R.string.es_purpose_humidity;
      case 13 -> R.string.es_purpose_ambient_temp;
      case 14 -> R.string.es_purpose_mag_raw;
      case 15 -> R.string.es_purpose_game_rotation;
      case 16 -> R.string.es_purpose_gyro_raw;
      case 17 -> R.string.es_purpose_significant;
      case 18 -> R.string.es_purpose_step_detector;
      case 19 -> R.string.es_purpose_step_counter;
      case 20 -> R.string.es_purpose_geomagnetic_rotation;
      case 21 -> R.string.es_purpose_heart_rate;
      case 22 -> R.string.es_purpose_tilt;
      case 23, 24, 25, 26 -> R.string.es_purpose_gesture;
      case 27 -> R.string.es_purpose_device_orientation;
      case 28 -> R.string.es_purpose_pose;
      case 29 -> R.string.es_purpose_stationary;
      case 30 -> R.string.es_purpose_motion;
      case 31 -> R.string.es_purpose_heartbeat;
      case 32 -> R.string.es_purpose_dynamic;
      case 33 -> R.string.es_purpose_additional;
      case 34 -> R.string.es_purpose_offbody;
      case 35 -> R.string.es_purpose_accel_raw;
      case 36 -> R.string.es_purpose_hinge;
      case 37 -> R.string.es_purpose_head;
      case 38, 40 -> R.string.es_purpose_limited_accel;
      case 39, 41 -> R.string.es_purpose_limited_gyro;
      case 42 -> R.string.es_purpose_heading;
      default -> R.string.es_purpose_unknown_sensor;
    };
  }

  @StringRes static int provider(String name)
  {
    if (name == null) return R.string.es_purpose_unknown_provider;
    return switch (name)
    {
      case "gps" -> R.string.es_purpose_gps;
      case "network" -> R.string.es_purpose_network;
      case "fused" -> R.string.es_purpose_fused;
      case "passive" -> R.string.es_purpose_passive;
      default -> R.string.es_purpose_unknown_provider;
    };
  }
}
