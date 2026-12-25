package app.organicmaps.settings;

import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import app.organicmaps.R;
import app.organicmaps.sdk.measurements.DeadlineCountdown;
import java.util.UUID;

/** Three local alarms. Only explicit user actions create countdowns; no polling service.
 * All access is on the application main thread. The receiver and UI share the same persisted token. */
final class TimerAlarms
{
  static final int COUNT = 3;
  static final String FIRE = "app.organicmaps.timers.FIRE";
  private static final String CHANNEL = "exploresense_timer_alarms";
  private static final String PREFS = "exploresense_timer_state";
  private static final int ID = 81640;
  private static Integer bootCount;

  private TimerAlarms() {}

  private static void validate(int index)
  {
    if (index < 0 || index >= COUNT) throw new IllegalArgumentException("Invalid timer");
  }

  private static SharedPreferences prefs(Context context)
  {
    return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
  }

  private static String key(int index, String field) { return index + "_" + field; }
  private static int boot(Context context)
  {
    if (bootCount == null)
      bootCount = Build.VERSION.SDK_INT >= 24 ?
          Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1) : -1;
    return bootCount;
  }

  static DeadlineCountdown read(Context context, int index)
  {
    validate(index);
    SharedPreferences p = prefs(context);
    long defaultDuration = (index + 1) * 5 * 60_000L;
    long duration = p.getLong(key(index, "duration"), defaultDuration);
    try
    {
      long remaining = p.getLong(key(index, "remaining"), duration);
      long deadline = p.getLong(key(index, "deadline"), 0);
      int boot = boot(context);
      if (deadline > 0 && boot >= 0 && p.getInt(key(index, "boot"), -1) != boot)
        return DeadlineCountdown.reset(duration);
      return new DeadlineCountdown(duration, remaining, deadline);
    }
    catch (IllegalArgumentException ex) { return DeadlineCountdown.reset(defaultDuration); }
  }

  private static String token(Context context, int index)
  {
    return prefs(context).getString(key(index, "token"), "");
  }

  private static boolean write(Context context, int index, DeadlineCountdown state, String token)
  {
    return prefs(context).edit()
        .putLong(key(index, "duration"), state.durationMs)
        .putLong(key(index, "remaining"), state.remainingMs)
        .putLong(key(index, "deadline"), state.deadlineMs)
        .putInt(key(index, "boot"), boot(context))
        .putString(key(index, "token"), token).commit();
  }

  private static int flags(int flags)
  {
    return flags | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
  }

  private static Intent alarmIntent(Context context, int index)
  {
    return new Intent(context, TimerAlarmReceiver.class).setAction(FIRE).putExtra("index", index);
  }

  private static PendingIntent pending(Context context, int index, String token)
  {
    return PendingIntent.getBroadcast(context, ID + index,
        alarmIntent(context, index).putExtra("token", token), flags(PendingIntent.FLAG_UPDATE_CURRENT));
  }

  private static void cancel(Context context, int index)
  {
    PendingIntent pi = PendingIntent.getBroadcast(context, ID + index,
        alarmIntent(context, index), flags(PendingIntent.FLAG_NO_CREATE));
    AlarmManager manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
    if (pi != null)
    {
      if (manager != null) manager.cancel(pi);
      pi.cancel();
    }
  }

  static boolean exactAllowed(Context context)
  {
    AlarmManager manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
    return manager != null && (Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms());
  }

  @SuppressLint("ScheduleExactAlarm") // guarded by exactAllowed; SecurityException falls back to inexact
  private static boolean schedule(Context context, int index, DeadlineCountdown state, String token)
  {
    AlarmManager manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
    if (manager == null || state.deadlineMs <= 0 || token.isEmpty()) return false;
    PendingIntent pi = pending(context, index, token);
    try
    {
      if (exactAllowed(context))
      {
        try
        {
          if (Build.VERSION.SDK_INT >= 23)
            manager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, state.deadlineMs, pi);
          else manager.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, state.deadlineMs, pi);
          return true;
        }
        catch (SecurityException ignored) { /* Exact-alarm access can change concurrently. */ }
      }
      if (Build.VERSION.SDK_INT >= 23)
        manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, state.deadlineMs, pi);
      else manager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, state.deadlineMs, pi);
      return true;
    }
    catch (RuntimeException ex)
    {
      cancel(context, index);
      return false;
    }
  }

  static boolean start(Context context, int index)
  {
    if (!notificationsAllowed(context)) return false;
    long now = SystemClock.elapsedRealtime();
    DeadlineCountdown old = read(context, index);
    if (old.running(now)) return true;
    DeadlineCountdown state = old.start(now);
    String token = UUID.randomUUID().toString();
    if (!write(context, index, state, token)) return false;
    cancel(context, index);
    NotificationManagerCompat.from(context).cancel(ID + index);
    if (schedule(context, index, state, token)) return true;
    write(context, index, state.pause(now), "");
    return false;
  }

  static boolean pause(Context context, int index)
  {
    return replace(context, index, read(context, index).pause(SystemClock.elapsedRealtime()));
  }

  static boolean reset(Context context, int index, long duration)
  {
    return replace(context, index, DeadlineCountdown.reset(duration));
  }

  private static boolean replace(Context context, int index, DeadlineCountdown state)
  {
    if (!write(context, index, state, "")) return false;
    cancel(context, index);
    NotificationManagerCompat.from(context).cancel(ID + index);
    return true;
  }

  static void resumeAlarms(Context context)
  {
    for (int i = 0; i < COUNT; i++)
    {
      DeadlineCountdown state = read(context, i);
      long now = SystemClock.elapsedRealtime();
      if (state.due(now)) deliver(context, i, token(context, i));
      else if (state.running(now)) schedule(context, i, state, token(context, i));
    }
  }

  static void deliverIfDue(Context context, int index)
  {
    if (read(context, index).due(SystemClock.elapsedRealtime()))
      deliver(context, index, token(context, index));
  }

  @SuppressLint("MissingPermission") // channel and app notification settings are checked
  static void deliver(Context context, int index, String expectedToken)
  {
    if (index < 0 || index >= COUNT || expectedToken == null || expectedToken.isEmpty() ||
        !expectedToken.equals(token(context, index))) return;
    DeadlineCountdown state = read(context, index);
    long now = SystemClock.elapsedRealtime();
    if (!state.due(now)) return;
    // Commit completion before notification: duplicate broadcasts or foreground checks do not ring twice.
    if (!write(context, index, state.pause(now), "")) return;
    cancel(context, index);
    if (!notificationsAllowed(context)) return;
    PendingIntent open = PendingIntent.getActivity(context, ID + index,
        new Intent(context, InstrumentsActivity.class), flags(PendingIntent.FLAG_UPDATE_CURRENT));
    NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_logo_small)
        .setContentTitle(context.getString(R.string.es_timer_number, index + 1))
        .setContentText(context.getString(R.string.es_timer_finished))
        .setContentIntent(open).setAutoCancel(true)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_ALARM);
    if (Build.VERSION.SDK_INT < 26) builder.setSound(alarmSound(), AudioManager.STREAM_ALARM);
    try { NotificationManagerCompat.from(context).notify(ID + index, builder.build()); }
    catch (SecurityException ignored) { /* permission revoked during delivery */ }
  }

  private static Uri alarmSound()
  {
    Uri sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
    return sound != null ? sound : RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
  }

  static boolean notificationsAllowed(Context context)
  {
    NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
    if (manager == null) return false;
    if (Build.VERSION.SDK_INT >= 26)
    {
      NotificationChannel current = manager.getNotificationChannel(CHANNEL);
      if (current == null)
      {
        NotificationChannel channel = new NotificationChannel(CHANNEL,
            context.getString(R.string.es_timers_title), NotificationManager.IMPORTANCE_HIGH);
        channel.setSound(alarmSound(), new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
        channel.enableVibration(false);
        manager.createNotificationChannel(channel);
        current = manager.getNotificationChannel(CHANNEL);
      }
      if (current == null || current.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
    }
    return NotificationManagerCompat.from(context).areNotificationsEnabled();
  }

  /** No countdown is restarted automatically after reboot. Keep only configured durations. */
  static void clearAfterBoot(Context context)
  {
    int currentBoot = boot(context);
    for (int i = 0; i < COUNT; i++)
    {
      // A late BOOT_COMPLETED must not cancel an alarm already started in this boot.
      if (currentBoot >= 0 && prefs(context).getInt(key(i, "boot"), -1) == currentBoot) continue;
      reset(context, i, read(context, i).durationMs);
    }
  }
}
