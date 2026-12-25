package app.organicmaps.settings;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Private receiver for explicit timer alarms and reboot invalidation. */
public final class TimerAlarmReceiver extends BroadcastReceiver
{
  @Override public void onReceive(Context context, Intent intent)
  {
    if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()))
      TimerAlarms.clearAfterBoot(context);
    else if (TimerAlarms.FIRE.equals(intent.getAction()))
      TimerAlarms.deliver(context, intent.getIntExtra("index", -1), intent.getStringExtra("token"));
  }
}
