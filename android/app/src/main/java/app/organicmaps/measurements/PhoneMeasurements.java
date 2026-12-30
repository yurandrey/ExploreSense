package app.organicmaps.measurements;

import android.content.Context;
import android.hardware.GeomagneticField;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import androidx.annotation.RequiresApi;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.SensorHelper;
import app.organicmaps.sdk.measurements.InstrumentMath;
import app.organicmaps.sdk.measurements.VerticalSpeedEstimator;
import app.organicmaps.sdk.measurements.AutomaticAltitudeReference;
import app.organicmaps.sdk.measurements.NativeAutomaticAltitudeReference;
import app.organicmaps.sdk.util.concurrency.ThreadPool;
import app.organicmaps.terrain.Egm2008Fix;
import app.organicmaps.terrain.GeoidData;
import app.organicmaps.terrain.HeightReference;
import app.organicmaps.terrain.TerrainGeometry;
import app.organicmaps.terrain.TerrainGrid;
import app.organicmaps.sdk.measurements.Measurement;
import app.organicmaps.sdk.measurements.Measurement.Quantity;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** App-owned, main-thread-only foreground measurement service.
 * One latest value per quantity; subscriptions never record or transmit data. */
public final class PhoneMeasurements implements SensorEventListener
{
  private static final String SOURCE = "phone";
  private final Context context;
  private final SensorManager sensors;
  private final SensorHelper compass;
  private final LocationHelper location;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final Map<Quantity, Integer> demand = new EnumMap<>(Quantity.class);
  private final Map<Quantity, Sensor> registered = new EnumMap<>(Quantity.class);
  private final Map<Quantity, Measurement> latest = new EnumMap<>(Quantity.class);
  private boolean compassAcquired;
  private final BarometerCalibration calibration;
  private final PhoneTilt tilt;
  private final VerticalSpeedEstimator verticalSpeed = new VerticalSpeedEstimator();
  private final NativeAutomaticAltitudeReference automaticReference = new NativeAutomaticAltitudeReference();
  private long lastAutoFixNs = -1;
  private long autoEpoch = -1, lastConversionAttemptNs = -1;
  private Egm2008Fix normalizedFix;
  private boolean geoidUnavailable;
  private int autoGeneration;
  private boolean autoDemand;
  private boolean autoConversionPending;

  public PhoneMeasurements(Context context, SensorHelper compass, LocationHelper location)
  {
    this.context = context.getApplicationContext();
    sensors = (SensorManager) this.context.getSystemService(Context.SENSOR_SERVICE);
    calibration = new BarometerCalibration(context);
    tilt = new PhoneTilt(this.context);
    this.compass = compass;
    this.location = location;
  }

  public final class Subscription implements AutoCloseable
  {
    private final Set<Quantity> quantities;
    private boolean closed;
    private Subscription(Set<Quantity> requested)
    {
      quantities = EnumSet.noneOf(Quantity.class);
      quantities.addAll(requested);
      for (Quantity q : quantities) demand.put(q, count(q) + 1);
      reconcile();
    }

    @Override public void close()
    {
      if (closed) return;
      closed = true;
      for (Quantity q : quantities)
      {
        int n = count(q);
        if (n <= 1) demand.remove(q);
        else demand.put(q, n - 1);
      }
      reconcile();
    }
  }

  public Subscription subscribe(Set<Quantity> requested) { return new Subscription(requested); }

  public BarometerCalibration barometerCalibration() { return calibration; }

  public PhoneTilt tilt() { return tilt; }

  private int count(Quantity q)
  {
    Integer n = demand.get(q);
    return n == null ? 0 : n;
  }

  private void reconcile()
  {
    boolean heading = count(Quantity.MAGNETIC_HEADING_DEG) > 0 || count(Quantity.TRUE_HEADING_DEG) > 0;
    if (heading != compassAcquired)
    {
      compassAcquired = heading;
      if (heading) compass.acquireInstrumentCompass();
      else compass.releaseInstrumentCompass();
    }
    boolean needsAuto = count(Quantity.AUTO_ALTITUDE_M) > 0;
    if (needsAuto != autoDemand)
    {
      autoDemand = needsAuto;
      location.setBarometerGpsDemand(needsAuto && supportsAutomaticAltitude());
      ++autoGeneration;
      resetAltitudeSession();
    }
    update(Quantity.PRESSURE_PA, Sensor.TYPE_PRESSURE,
        count(Quantity.PRESSURE_PA) > 0 || count(Quantity.PRESSURE_ALTITUDE_M) > 0 ||
            count(Quantity.CALIBRATED_ALTITUDE_M) > 0 || count(Quantity.VERTICAL_SPEED_MPS) > 0 ||
            autoDemand);
    if (count(Quantity.VERTICAL_SPEED_MPS) == 0) verticalSpeed.clear();
    update(Quantity.TEMPERATURE_C, Sensor.TYPE_AMBIENT_TEMPERATURE, count(Quantity.TEMPERATURE_C) > 0);
    update(Quantity.HUMIDITY_PERCENT, Sensor.TYPE_RELATIVE_HUMIDITY, count(Quantity.HUMIDITY_PERCENT) > 0);
    update(Quantity.LIGHT_LX, Sensor.TYPE_LIGHT, count(Quantity.LIGHT_LX) > 0);
  }

  private void update(Quantity q, int type, boolean needed)
  {
    if (sensors == null) return;
    Sensor active = registered.get(q);
    if (!needed)
    {
      if (active != null) sensors.unregisterListener(this, active);
      registered.remove(q);
      latest.remove(q);
    }
    else if (active == null)
    {
      try
      {
        Sensor sensor = sensors.getDefaultSensor(type);
        if (sensor != null && sensors.registerListener(this, sensor, 200_000, handler))
          registered.put(q, sensor);
      }
      catch (RuntimeException ignored)
      {
        // Missing permission or unavailable hardware is missing data, not a fatal error.
        registered.remove(q);
        latest.remove(q);
      }
    }
  }

  @Override public void onSensorChanged(SensorEvent event)
  {
    Quantity q;
    double value;
    if (event.values.length == 0) return;
    value = event.values[0];
    switch (event.sensor.getType())
    {
      case Sensor.TYPE_PRESSURE: q = Quantity.PRESSURE_PA; value *= 100.0; break;
      case Sensor.TYPE_AMBIENT_TEMPERATURE: q = Quantity.TEMPERATURE_C; break;
      case Sensor.TYPE_RELATIVE_HUMIDITY: q = Quantity.HUMIDITY_PERCENT; break;
      case Sensor.TYPE_LIGHT: q = Quantity.LIGHT_LX; break;
      default: return;
    }
    if (registered.get(q) != event.sensor) return;
    Measurement old = latest.get(q);
    if (old != null && old.monotonicNs > event.timestamp) return;
    // Environmental scalar sensor events have no required HAL status field.
    // Do not mistake an unset accuracy status for a failed measurement.
    // Physical range and finite-value checks remain mandatory; uncertainty is unknown.
    try
    {
      latest.put(q, new Measurement(SOURCE, q, value, Double.NaN, event.timestamp, false));
      if (q == Quantity.PRESSURE_PA && count(Quantity.VERTICAL_SPEED_MPS) > 0)
        verticalSpeed.offer(value, event.timestamp);
      if (q == Quantity.PRESSURE_PA && autoDemand) considerAutomaticFix();
    }
    catch (IllegalArgumentException ignored)
    {
      latest.remove(q);
      if (q == Quantity.PRESSURE_PA) verticalSpeed.clear();
    }
  }

  @Override public void onAccuracyChanged(Sensor sensor, int accuracy)
  {
    // Environmental readings do not have a specified numerical accuracy.
  }

  /** API 26 exposes GNSS vertical accuracy; API 34 MSL is not required. */
  public boolean supportsAutomaticAltitude() { return Build.VERSION.SDK_INT >= 26; }
  public boolean isGeoidUnavailable() { return geoidUnavailable; }

  public NativeAutomaticAltitudeReference automaticReference() { return automaticReference; }

  private void resetAltitudeSession()
  {
    autoEpoch = location.getBarometerGpsEpoch();
    lastAutoFixNs = -1;
    lastConversionAttemptNs = -1;
    normalizedFix = null;
    geoidUnavailable = false;
    automaticReference.clear();
  }

  private void considerAutomaticFix()
  {
    if (!autoDemand || Build.VERSION.SDK_INT < 26) return;
    if (autoEpoch != location.getBarometerGpsEpoch()) resetAltitudeSession();
    if (!location.isActive() || !"AndroidNativeProvider".equals(location.getProviderName()))
    {
      normalizedFix = null;
      automaticReference.clear();
      return;
    }

    long now = SystemClock.elapsedRealtimeNanos();
    Measurement pressure = latest.get(Quantity.PRESSURE_PA);
    if (normalizedFix != null && pressure != null && normalizedFix.timeNs() > lastAutoFixNs &&
        normalizedFix.pairsWith(pressure.monotonicNs, now))
    {
      lastAutoFixNs = normalizedFix.timeNs();
      automaticReference.offer(pressure.value, pressure.monotonicNs, normalizedFix.height().meters(),
          normalizedFix.inputAccuracyM(), normalizedFix.timeNs(), now);
    }
    if (autoConversionPending) return;
    Location fix = location.getBarometerGpsObservation();
    if (fix == null || !LocationManager.GPS_PROVIDER.equals(fix.getProvider()) ||
        fix.isFromMockProvider() || !fix.hasAltitude() || !fix.hasVerticalAccuracy() ||
        !Double.isFinite(fix.getAltitude()) ||
        !(fix.getVerticalAccuracyMeters() > 0 && fix.getVerticalAccuracyMeters() <= 30) ||
        !Egm2008Fix.fresh(fix.getElapsedRealtimeNanos(), now) ||
        normalizedFix != null && fix.getElapsedRealtimeNanos() <= normalizedFix.timeNs() ||
        lastConversionAttemptNs >= 0 && now-lastConversionAttemptNs < 2_000_000_000L)
      return;

    lastConversionAttemptNs = now;
    queueEgm2008Conversion(fix);
  }

  @RequiresApi(26)
  private void queueEgm2008Conversion(Location copy)
  {
    int generation = autoGeneration;
    long locationEpoch = location.getBarometerGpsEpoch();
    autoConversionPending = true;
    ThreadPool.getStorage().execute(() -> {
      Egm2008Fix observation = null;
      try
      {
        var point = new TerrainGeometry.Point(copy.getLatitude(), copy.getLongitude());
        var height = GeoidData.normalize(context,
            new HeightReference.Height(copy.getAltitude(), TerrainGrid.Datum.WGS84_ELLIPSOID), point);
        observation = new Egm2008Fix(point, height, copy.getVerticalAccuracyMeters(),
            copy.getElapsedRealtimeNanos());
      }
      catch (java.io.IOException | RuntimeException ignored) { /* Unavailable, never fall back to another datum. */ }
      final Egm2008Fix converted = observation;
      handler.post(() -> {
        autoConversionPending = false;
        if (!autoDemand || generation != autoGeneration || locationEpoch != location.getBarometerGpsEpoch() ||
            !location.isActive() || !"AndroidNativeProvider".equals(location.getProviderName()))
          return;
        geoidUnavailable = converted == null;
        if (converted == null)
        {
          normalizedFix = null;
          automaticReference.clear();
          return;
        }
        if (!converted.fresh(SystemClock.elapsedRealtimeNanos())) return;
        normalizedFix = converted;
        considerAutomaticFix();
      });
    });
  }

  /** Fresh independent GPS height, available even when no barometer is present.
   * Main-thread only, while an automatic-height subscription is active. */
  public Egm2008Fix latestGnssHeight()
  {
    if (!autoDemand) return null;
    considerAutomaticFix();
    return normalizedFix != null && normalizedFix.fresh(SystemClock.elapsedRealtimeNanos()) ?
        normalizedFix : null;
  }

  /** Actual EGM2008 height for future terrain consumers, never raised to DSM.
   * Only a tracking pressure reference may override a fresh GPS height. */
  public HeightReference.Height latestActualHeight()
  {
    var gps = latestGnssHeight();
    var pressureHeight = latest(Quantity.AUTO_ALTITUDE_M);
    if (pressureHeight != null && automaticReference.quality(SystemClock.elapsedRealtimeNanos()) ==
        AutomaticAltitudeReference.Quality.TRACKING)
      return new HeightReference.Height(pressureHeight.value, TerrainGrid.Datum.EGM2008);
    return gps == null ? null : gps.height();
  }

  public enum CompassQuality { UNAVAILABLE, LOW, MEDIUM, HIGH, UNKNOWN }

  public CompassQuality compassQuality(long nowNs)
  {
    long timestamp = compass.getNorthTimestampNs();
    if (!compassAcquired || timestamp <= 0 || timestamp > nowNs || nowNs - timestamp > 5_000_000_000L)
      return CompassQuality.UNAVAILABLE;
    return switch (compass.getCompassAccuracy())
    {
      case SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> CompassQuality.HIGH;
      case SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> CompassQuality.MEDIUM;
      case SensorManager.SENSOR_STATUS_ACCURACY_LOW -> CompassQuality.LOW;
      default -> CompassQuality.UNKNOWN;
    };
  }

  /** Recording cannot currently persist reference-quality states, so only archive
   * automatic altitude when the existing estimator is TRACKING. Live instruments
   * continue to expose provisional and held values with their quality labels. */
  public Measurement latestForTrack(Quantity q)
  {
    Measurement m = latest(q);
    if (q == Quantity.AUTO_ALTITUDE_M &&
        automaticReference.quality(SystemClock.elapsedRealtimeNanos()) != AutomaticAltitudeReference.Quality.TRACKING)
      return null;
    return m;
  }

  /** Null means missing or invalid; caller may explicitly label stale readings. */
  public Measurement latest(Quantity q)
  {
    if (count(q) == 0) return null;
    if (q == Quantity.VERTICAL_SPEED_MPS) return verticalSpeed.latest(SystemClock.elapsedRealtimeNanos());
    if (q == Quantity.AUTO_ALTITUDE_M)
    {
      long now = SystemClock.elapsedRealtimeNanos();
      considerAutomaticFix();
      Measurement pressure = latest.get(Quantity.PRESSURE_PA);
      if (pressure == null || !pressure.isFresh(now)) return null;
      double reference = automaticReference.referencePa(now);
      double altitude = InstrumentMath.pressureAltitude(pressure.value, reference);
      if (!(altitude >= -500 && altitude <= 11000)) return null;
      return derived(q, altitude, pressure.monotonicNs);
    }
    if (q == Quantity.PRESSURE_ALTITUDE_M || q == Quantity.CALIBRATED_ALTITUDE_M)
    {
      Measurement pressure = latest.get(Quantity.PRESSURE_PA);
      if (pressure == null) return null;
      double reference = q == Quantity.CALIBRATED_ALTITUDE_M ?
          calibration.referencePa() : InstrumentMath.STANDARD_PRESSURE_PA;
      if (Double.isNaN(reference)) return null;
      double altitude = InstrumentMath.pressureAltitude(pressure.value, reference);
      // The formula assumes the standard tropospheric temperature profile.
      if (altitude < -500 || altitude > 11000) return null;
      return derived(q, altitude, pressure.monotonicNs);
    }
    if (q == Quantity.MAGNETIC_HEADING_DEG || q == Quantity.TRUE_HEADING_DEG)
    {
      long timestamp = compass.getNorthTimestampNs();
      double magnetic = InstrumentMath.normalizeHeading(Math.toDegrees(compass.getSavedNorth()));
      if (timestamp <= 0 || Double.isNaN(magnetic) || compassQuality(SystemClock.elapsedRealtimeNanos()) == CompassQuality.UNAVAILABLE) return null;
      if (q == Quantity.MAGNETIC_HEADING_DEG)
        return derived(q, magnetic, timestamp);
      Location fix = location.isActive() ? location.getSavedLocation() : null;
      long now = SystemClock.elapsedRealtimeNanos();
      if (fix == null || fix.getElapsedRealtimeNanos() <= 0 ||
          now < fix.getElapsedRealtimeNanos() || now - fix.getElapsedRealtimeNanos() > 30_000_000_000L ||
          !fix.hasAccuracy() || fix.getAccuracy() > 10000f)
        return null;
      // Model declination is a geographic correction, not a course over ground.
      // Zero elevation is only a model input when the location has no altitude.
      GeomagneticField field = new GeomagneticField((float) fix.getLatitude(), (float) fix.getLongitude(),
          fix.hasAltitude() ? (float) fix.getAltitude() : 0f, System.currentTimeMillis());
      return derived(q, InstrumentMath.trueHeading(magnetic, field.getDeclination()), timestamp);
    }
    return latest.get(q);
  }

  private static Measurement derived(Quantity q, double value, long timestamp)
  {
    try { return new Measurement(SOURCE, q, value, Double.NaN, timestamp, true); }
    catch (IllegalArgumentException ignored) { return null; }
  }
}
