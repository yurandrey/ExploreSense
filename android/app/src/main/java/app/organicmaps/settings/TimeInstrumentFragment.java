package app.organicmaps.settings;

import android.content.Context;
import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.ContextCompat;
import app.organicmaps.sdk.measurements.DeadlineCountdown;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.TextView;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import app.organicmaps.R;
import app.organicmaps.sdk.measurements.MonotonicTimer;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Monotonic stopwatch and independently scheduled local countdown alarms. */
@Keep
public final class TimeInstrumentFragment extends Fragment
{
  static final String ARG_TIMERS = "timers";
  private static final MonotonicTimer STOPWATCH = new MonotonicTimer(false, 0);

  private final Handler handler = new Handler(Looper.getMainLooper());
  private final List<ClockCard> cards = new ArrayList<>();
  private boolean countdown;
  private TextView alarmStatus;
  private Button exactAccess;
  private long nextStatusRefresh;
  private androidx.appcompat.app.AlertDialog configureDialog;
  private final ActivityResultLauncher<String> notificationPermission =
      registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
        if (isAdded()) message(granted ? R.string.es_timer_press_start : R.string.es_timer_notifications_required);
      });
  private final Runnable refresh = new Runnable() {
    @Override public void run()
    {
      if (!isResumed()) return;
      render();
      handler.postDelayed(this, 100);
    }
  };

  private final class ClockCard
  {
    final int index;
    final TextView value, status;
    final Button toggle, reset, configureButton;

    ClockCard(InstrumentPage page, int index)
    {
      this.index = index;
      LinearLayout body = page.card(page.body);
      if (countdown) page.text(body, 18, false).setText(getString(R.string.es_timer_number, index + 1));
      value = page.readout(body, 32, true);
      status = page.text(body, 15, true);
      LinearLayout row = page.buttonRow(body);
      toggle = page.primaryButton(row, R.string.es_instrument_start);
      reset = page.button(row, R.string.es_instrument_reset);
      toggle.setOnClickListener(v -> {
        long now = SystemClock.elapsedRealtime();
        if (countdown)
        {
          Context context = requireContext();
          TimerAlarms.deliverIfDue(context, index);
          if (TimerAlarms.read(context, index).running(now))
          {
            if (!TimerAlarms.pause(context, index)) message(R.string.es_timer_save_failed);
          }
          else if (canStartAlarm() && !TimerAlarms.start(context, index))
            message(R.string.es_timer_schedule_failed);
        }
        else if (STOPWATCH.running(now)) STOPWATCH.pause(now);
        else STOPWATCH.start(now);
        render();
      });
      reset.setOnClickListener(v -> {
        if (countdown)
        {
          Context context = requireContext();
          if (!TimerAlarms.reset(context, index, TimerAlarms.read(context, index).durationMs))
            message(R.string.es_timer_save_failed);
        }
        else STOPWATCH.reset();
        render();
      });
      configureButton=countdown?page.button(body,R.string.es_timer_configure):null;
      if (countdown)
      {
        configureButton.setOnClickListener(v->configure(index));
        value.setOnClickListener(v -> configure(index));
        value.setFocusable(true);
        value.setClickable(true);
      }
    }

    void update(long now)
    {
      long ms;
      boolean running;
      if (countdown)
      {
        Context context = requireContext();
        TimerAlarms.deliverIfDue(context, index);
        DeadlineCountdown state = TimerAlarms.read(context, index);
        ms = state.value(now);
        running = state.running(now);
      }
      else
      {
        ms = STOPWATCH.value(now);
        running = STOPWATCH.running(now);
      }
      boolean finished = countdown && ms == 0;
      long seconds = countdown ? (ms + 999) / 1000 : ms / 1000;
      String formatted = String.format(Locale.ROOT, "%02d:%02d:%02d",
          seconds / 3600, seconds / 60 % 60, seconds % 60);
      if (!countdown) formatted += "." + ms / 100 % 10;
      if (!android.text.TextUtils.equals(value.getText(), formatted)) value.setText(formatted);
      int label = finished ? R.string.es_timer_finished :
          running ? R.string.es_timer_running : R.string.es_timer_stopped;
      if (!android.text.TextUtils.equals(status.getText(), getString(label))) status.setText(label);
      int action = finished ? R.string.es_timer_restart :
          running ? R.string.es_instrument_pause : R.string.es_instrument_start;
      if (!android.text.TextUtils.equals(toggle.getText(), getString(action))) toggle.setText(action);
      if (countdown)
      {
        configureButton.setEnabled(!running);
        value.setClickable(!running);
        value.setFocusable(!running);
        value.setContentDescription(formatted + (running ? "" : ", " + getString(R.string.es_timer_configure)));
      }
    }
  }

  @Nullable @Override public View onCreateView(@NonNull LayoutInflater inflater,
      @Nullable ViewGroup parent, @Nullable Bundle state)
  {
    countdown = getArguments() != null && getArguments().getBoolean(ARG_TIMERS);
    InstrumentPage page = new InstrumentPage(requireContext());
    if (countdown)
    {
      alarmStatus = page.text(page.body, 15, false);
      exactAccess = page.button(page.body, R.string.es_timer_exact_access);
      exactAccess.setOnClickListener(v -> requestExactAccess());
      for (int i = 0; i < TimerAlarms.COUNT; i++) cards.add(new ClockCard(page, i));
    }
    else cards.add(new ClockCard(page, 0));
    page.description(page.body,countdown?R.string.es_timers_help:R.string.es_stopwatch_help);
    render();
    return page.root;
  }

  private void message(int id)
  {
    if (isAdded()) android.widget.Toast.makeText(requireContext(), id, android.widget.Toast.LENGTH_SHORT).show();
  }

  private boolean canStartAlarm()
  {
    Context context = requireContext();
    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
        Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
    {
      notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS);
      return false;
    }
    if (!TimerAlarms.notificationsAllowed(context))
    {
      message(R.string.es_timer_notifications_required);
      return false;
    }
    return true;
  }

  private void requestExactAccess()
  {
    if (Build.VERSION.SDK_INT < 31) return;
    try
    {
      startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
          Uri.parse("package:" + requireContext().getPackageName())));
    }
    catch (RuntimeException ex) { message(R.string.es_timer_exact_unavailable); }
  }

  private void render()
  {
    long now = SystemClock.elapsedRealtime();
    for (ClockCard card : cards) card.update(now);
    if (alarmStatus != null && exactAccess != null && now >= nextStatusRefresh)
    {
      nextStatusRefresh = now + 1000;
      boolean exact = TimerAlarms.exactAllowed(requireContext());
      boolean visible = TimerAlarms.notificationsAllowed(requireContext());
      int label = !visible ? R.string.es_timer_notifications_required :
          exact ? R.string.es_timer_exact_enabled : R.string.es_timer_inexact;
      if (!android.text.TextUtils.equals(alarmStatus.getText(), getString(label))) alarmStatus.setText(label);
      exactAccess.setVisibility(Build.VERSION.SDK_INT >= 31 && !exact ? View.VISIBLE : View.GONE);
    }
  }

  private void configure(int index)
  {
    if (!isResumed() || getView()==null || configureDialog!=null) return;
    final View reviewedView=getView();
    Context context = requireContext();
    DeadlineCountdown timer = TimerAlarms.read(context, index);
    if (timer.running(SystemClock.elapsedRealtime())) return;
    LinearLayout content = new LinearLayout(context);
    content.setOrientation(LinearLayout.HORIZONTAL);
    content.setGravity(Gravity.CENTER);
    long seconds = timer.durationMs / 1000;
    NumberPicker hours = picker(content, 99, (int) (seconds / 3600), R.string.es_timer_hours);
    NumberPicker minutes = picker(content, 59, (int) (seconds / 60 % 60), R.string.es_timer_minutes);
    NumberPicker secs = picker(content, 59, (int) (seconds % 60), R.string.es_timer_seconds);
    androidx.appcompat.app.AlertDialog dialog = new PaletteAlertDialogBuilder(context)
        .setTitle(R.string.es_timer_configure)
        .setView(content)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, null).create();
    configureDialog=dialog;
    dialog.setOnDismissListener(d->{ if(configureDialog==dialog) configureDialog=null; });
    dialog.show();
    dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
      if (!isResumed() || getView()!=reviewedView || configureDialog!=dialog)
      { dialog.dismiss(); return; }
      DeadlineCountdown current=TimerAlarms.read(context,index);
      if(current.running(SystemClock.elapsedRealtime()) || current.durationMs!=timer.durationMs ||
          current.remainingMs!=timer.remainingMs || current.deadlineMs!=timer.deadlineMs)
      { dialog.dismiss(); render(); return; }
      hours.clearFocus();
      minutes.clearFocus();
      secs.clearFocus();
      long ms = (hours.getValue() * 3600L + minutes.getValue() * 60L + secs.getValue()) * 1000;
      if (ms == 0)
      {
        message(R.string.es_timer_invalid);
        return;
      }
      if (!TimerAlarms.reset(context, index, ms))
      {
        message(R.string.es_timer_save_failed);
        return;
      }
      render();
      dialog.dismiss();
    });
  }

  private NumberPicker picker(LinearLayout parent, int max, int value, int label)
  {
    Context context = parent.getContext();
    LinearLayout column = new LinearLayout(context);
    column.setOrientation(LinearLayout.VERTICAL);
    column.setGravity(Gravity.CENTER);
    parent.addView(column, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    TextView title = new TextView(context);
    title.setText(label);
    title.setGravity(Gravity.CENTER);
    column.addView(title);
    NumberPicker picker = new NumberPicker(context);
    picker.setMinValue(0);
    picker.setMaxValue(max);
    picker.setValue(value);
    picker.setFormatter(n -> String.format(Locale.ROOT, "%02d", n));
    picker.setContentDescription(getString(label));
    column.addView(picker, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    return picker;
  }

  @Override public void onResume()
  {
    super.onResume();
    nextStatusRefresh = 0;
    if (countdown) TimerAlarms.resumeAlarms(requireContext());
    render();
    handler.postDelayed(refresh, 100);
  }

  private void dismissConfigureDialog()
  {
    var old=configureDialog;
    configureDialog=null;
    if(old!=null) old.dismiss();
  }

  @Override public void onPause()
  {
    dismissConfigureDialog();
    handler.removeCallbacks(refresh);
    super.onPause();
  }

  @Override public void onDestroyView()
  {
    dismissConfigureDialog();
    handler.removeCallbacks(refresh);
    cards.clear();
    alarmStatus = null;
    exactAccess = null;
    super.onDestroyView();
  }
}
