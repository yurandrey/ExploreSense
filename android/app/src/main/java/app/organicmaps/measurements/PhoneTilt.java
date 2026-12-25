package app.organicmaps.measurements;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import app.organicmaps.sdk.measurements.TiltReading;

/** Shared foreground-only vector, owned by PhoneMeasurements. No heading or location demand. */
public final class PhoneTilt implements SensorEventListener
{
  private final SensorManager sensors;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private Sensor active;
  private int demand;
  private long timestamp;
  private long lastEvent;
  private long startedAt;
  private double x, y, z;

  PhoneTilt(Context context)
  {
    sensors = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
  }

  public final class Subscription implements AutoCloseable
  {
    private boolean closed;
    private Subscription()
    {
      if (++demand == 1) start();
    }
    @Override public void close()
    {
      if (closed) return;
      closed = true;
      if (--demand == 0) stop();
    }
  }

  public Subscription subscribe() { return new Subscription(); }

  private void start()
  {
    timestamp = 0;
    lastEvent = 0;
    startedAt = SystemClock.elapsedRealtimeNanos();
    if (sensors == null) return;
    if (!register(Sensor.TYPE_GRAVITY)) register(Sensor.TYPE_ACCELEROMETER);
  }

  private boolean register(int type)
  {
    try
    {
      Sensor sensor = sensors.getDefaultSensor(type);
      if (sensor != null && sensors.registerListener(this, sensor, 50_000, handler))
      {
        active = sensor;
        return true;
      }
    }
    catch (RuntimeException ignored) { /* unavailable sensor */ }
    return false;
  }

  private void stop()
  {
    Sensor previous = active;
    active = null;
    timestamp = 0;
    if (previous != null) sensors.unregisterListener(this, previous);
  }

  public boolean available() { return active != null; }

  public boolean usesAccelerometer()
  {
    return active != null && active.getType() == Sensor.TYPE_ACCELEROMETER;
  }

  @Override public void onSensorChanged(SensorEvent event)
  {
    if (active == null || event.sensor != active || event.values.length < 3 ||
        event.timestamp <= lastEvent || event.timestamp < startedAt ||
        event.timestamp > SystemClock.elapsedRealtimeNanos()) return;
    lastEvent = event.timestamp;
    double a = event.values[0], b = event.values[1], c = event.values[2];
    // Reject implausible gravity magnitudes, including free fall and strong acceleration.
    if (TiltReading.fromGravity(a, b, c, 0) == null)
    {
      timestamp = 0;
      return;
    }
    if (!usesAccelerometer() || timestamp == 0 || event.timestamp - timestamp > 1_000_000_000L)
    {
      x = a;
      y = b;
      z = c;
    }
    else
    {
      // Time-based low pass, not a fixed number of samples.
      double alpha = 1 - Math.exp(-(event.timestamp - timestamp) / 300_000_000.0);
      x += alpha * (a - x);
      y += alpha * (b - y);
      z += alpha * (c - z);
    }
    timestamp = event.timestamp;
  }

  @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

  public TiltReading latest(int rotation, long now)
  {
    if (active == null || timestamp <= 0 || now < timestamp ||
        now - timestamp > 1_000_000_000L) return null;
    return TiltReading.fromGravity(x, y, z, rotation);
  }
}
