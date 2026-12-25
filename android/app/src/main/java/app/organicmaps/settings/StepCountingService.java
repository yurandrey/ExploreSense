package app.organicmaps.settings;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationChannelCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import app.organicmaps.R;
import app.organicmaps.sdk.measurements.StepSession;

/** Explicit user-started, local-only step session. All state and callbacks are on the main thread. */
public final class StepCountingService extends Service
{
  private static final String CHANNEL = "exploresense_steps";
  private static final String START = "app.organicmaps.steps.START";
  private static final String PAUSE = "app.organicmaps.steps.PAUSE";
  private static final String RESET = "app.organicmaps.steps.RESET";
  private static final int ID = 81620;
  private static final StepSession SESSION = new StepSession(0);
  private static int status = R.string.es_steps_idle;
  private static boolean starting;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private SensorManager manager;
  private Sensor activeSensor;
  private SensorEventListener listener;
  private boolean foreground;
  private boolean publishPending;
  private final Runnable publish = () -> {
    publishPending = false;
    publishNotification();
  };

  static long count() { return SESSION.count(); }
  static boolean running() { return SESSION.active(); }
  static boolean starting() { return starting; }
  static int status() { return status; }

  static void createChannel(Context context)
  {
    NotificationManagerCompat.from(context).createNotificationChannel(
        new NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(context.getString(R.string.es_steps_title))
            .setVibrationEnabled(false).setSound(null, null).build());
  }

  static boolean notificationsAllowed(Context context)
  {
    createChannel(context);
    NotificationManagerCompat nm = NotificationManagerCompat.from(context);
    if (!nm.areNotificationsEnabled()) return false;
    NotificationChannelCompat channel = nm.getNotificationChannelCompat(CHANNEL);
    return channel == null || channel.getImportance() != NotificationManagerCompat.IMPORTANCE_NONE;
  }

  static boolean activityAllowed(Context context)
  {
    return Build.VERSION.SDK_INT < 29 || ContextCompat.checkSelfPermission(context,
        Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED;
  }

  static void startCounting(Context context)
  {
    if (starting || running()) return;
    if (!activityAllowed(context) || !notificationsAllowed(context)) return;
    starting = true;
    try
    {
      ContextCompat.startForegroundService(context,
          new Intent(context, StepCountingService.class).setAction(START));
    }
    catch (RuntimeException ex)
    {
      starting = false;
      status = R.string.es_steps_start_failed;
    }
  }

  static void pauseCounting(Context context)
  {
    // The service owns the listener. UI disables actions during the start/stop transition.
    if (!running()) return;
    starting = true;
    if (!context.stopService(new Intent(context, StepCountingService.class)))
    {
      SESSION.pause();
      starting = false;
      status = R.string.es_steps_paused;
    }
  }

  static void resetCount(Context context)
  {
    if (starting) return;
    SESSION.resetCount();
    if (!running())
      status = R.string.es_steps_idle;
    else
    {
      // The service is already running; update its notification without restarting counting.
      try { context.startService(new Intent(context, StepCountingService.class).setAction(RESET)); }
      catch (RuntimeException ignored) { /* next sensor update refreshes notification */ }
    }
  }

  @Nullable @Override public IBinder onBind(Intent intent) { return null; }

  @Override public int onStartCommand(Intent intent, int flags, int startId)
  {
    String action = intent == null ? null : intent.getAction();
    if (RESET.equals(action))
    {
      if (foreground && SESSION.active()) publishNotification();
      else stopSelf();
      return START_NOT_STICKY;
    }
    if (PAUSE.equals(action))
    {
      stopCounting();
      return START_NOT_STICKY;
    }
    if (!START.equals(action))
    {
      stopCounting();
      return START_NOT_STICKY;
    }
    starting = false;
    if (foreground && SESSION.active()) return START_NOT_STICKY;
    if (!activityAllowed(this) || !notificationsAllowed(this))
    {
      status = R.string.es_steps_start_failed;
      stopSelf();
      return START_NOT_STICKY;
    }
    status = R.string.es_steps_wait_baseline;
    try
    {
      int type = Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH : 0;
      ServiceCompat.startForeground(this, ID, notification(), type);
      foreground = true;
    }
    catch (RuntimeException ex)
    {
      status = R.string.es_steps_start_failed;
      stopSelf();
      return START_NOT_STICKY;
    }
    manager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
    SESSION.start();
    if (register(Sensor.TYPE_STEP_COUNTER))
      status = R.string.es_steps_wait_baseline;
    else if (register(Sensor.TYPE_STEP_DETECTOR))
      status = R.string.es_steps_detector;
    else
    {
      SESSION.pause();
      status = R.string.es_steps_unavailable;
      stopCounting();
      return START_NOT_STICKY;
    }
    publishNotification();
    return START_NOT_STICKY;
  }

  @SuppressLint("MissingPermission") // activity permission checked before registering
  private boolean register(int type)
  {
    if (manager == null) return false;
    try
    {
      Sensor sensor = manager.getDefaultSensor(type);
      if (sensor == null) return false;
      final long startedNs = SystemClock.elapsedRealtimeNanos();
      SensorEventListener callback = new SensorEventListener() {
        private long lastEvent;
        @Override public void onSensorChanged(SensorEvent event)
        {
          if (listener != this || event.sensor != activeSensor || event.values.length == 0 ||
              event.timestamp <= lastEvent || event.timestamp <= 0 ||
              event.timestamp > SystemClock.elapsedRealtimeNanos()) return;
          if (!activityAllowed(StepCountingService.this))
          {
            stopCounting();
            return;
          }
          if (type == Sensor.TYPE_STEP_DETECTOR && event.timestamp < startedNs) return;
          lastEvent = event.timestamp;
          if (type == Sensor.TYPE_STEP_COUNTER)
          {
            if (!SESSION.acceptCounter(event.values[0])) return;
            status = R.string.es_steps_counter;
          }
          else if (event.values[0] != 1f || !SESSION.acceptStep()) return;
          if (!publishPending)
          {
            publishPending = true;
            handler.postDelayed(publish, 1000);
          }
        }
        @Override public void onAccuracyChanged(Sensor s, int accuracy) {}
      };
      activeSensor = sensor;
      listener = callback;
      if (manager.registerListener(callback, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler))
        return true;
    }
    catch (RuntimeException ignored) { /* unavailable sensor */ }
    activeSensor = null;
    listener = null;
    return false;
  }

  private Notification notification()
  {
    int flags = PendingIntent.FLAG_UPDATE_CURRENT |
        (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
    PendingIntent open = PendingIntent.getActivity(this, ID,
        new Intent(this, InstrumentsActivity.class), flags);
    PendingIntent pause = PendingIntent.getService(this, ID + 1,
        new Intent(this, StepCountingService.class).setAction(PAUSE), flags);
    return new NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_logo_small)
        .setContentTitle(getString(R.string.es_steps_title))
        .setContentText(getString(R.string.es_steps_count, SESSION.count()))
        .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .addAction(0, getString(R.string.es_instrument_pause), pause).build();
  }

  @SuppressLint("MissingPermission") // notification settings explicitly checked
  private void publishNotification()
  {
    if (!foreground || !SESSION.active()) return;
    if (!notificationsAllowed(this) || !activityAllowed(this))
    {
      stopCounting();
      return;
    }
    try { NotificationManagerCompat.from(this).notify(ID, notification()); }
    catch (SecurityException ex) { stopCounting(); }
  }

  private void cleanup()
  {
    handler.removeCallbacks(publish);
    publishPending = false;
    SensorEventListener old = listener;
    Sensor sensor = activeSensor;
    listener = null;
    activeSensor = null;
    if (old != null && manager != null && sensor != null) manager.unregisterListener(old, sensor);
    if (SESSION.active()) status = R.string.es_steps_paused;
    SESSION.pause();
    starting = false;
    if (foreground)
    {
      foreground = false;
      ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
    }
  }

  private void stopCounting()
  {
    cleanup();
    stopSelf();
  }

  @Override public void onDestroy()
  {
    cleanup();
    super.onDestroy();
  }
}
