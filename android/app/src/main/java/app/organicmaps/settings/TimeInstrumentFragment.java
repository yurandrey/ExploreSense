package app.organicmaps.settings;

import android.content.Context;
import android.media.AudioManager;
import android.media.ToneGenerator;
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

/** Process-local tools. No scheduled alarm or service, even when a timer is running. */
@Keep
public final class TimeInstrumentFragment extends Fragment
{
  static final String ARG_TIMERS = "timers";
  private static final MonotonicTimer STOPWATCH = new MonotonicTimer(false, 0);
  private static final MonotonicTimer[] TIMERS = {
      new MonotonicTimer(true, 5 * 60_000L),
      new MonotonicTimer(true, 10 * 60_000L),
      new MonotonicTimer(true, 15 * 60_000L)
  };
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final List<ClockCard> cards = new ArrayList<>();
  private ToneGenerator tone;
  private boolean countdown;
  private final Runnable releaseTone = this::stopTone;
  private final Runnable refresh = new Runnable() {
    @Override public void run()
    {
      if (!isResumed()) return;
      render(true);
      handler.postDelayed(this, 100);
    }
  };

  private final class ClockCard
  {
    final MonotonicTimer model;
    final TextView value, status;
    final Button toggle, reset;
    Button configure;
    boolean wasRunning;

    ClockCard(InstrumentPage page, MonotonicTimer model, int index)
    {
      this.model = model;
      LinearLayout body = page.body;
      if (countdown)
        page.text(body, 19, false).setText(getString(R.string.es_timer_number, index));
      value = page.text(body, 32, true);
      status = page.text(body, 15, true);
      LinearLayout row = page.row(body);
      toggle = page.button(row, R.string.es_instrument_start);
      reset = page.button(row, R.string.es_instrument_reset);
      toggle.setOnClickListener(v -> {
        long now = SystemClock.elapsedRealtime();
        if (model.running(now)) model.pause(now);
        else
        {
          if (model.finished(now)) model.reset();
          model.start(now);
        }
        render(false);
      });
      reset.setOnClickListener(v -> {
        model.reset();
        render(false);
      });
      if (countdown)
      {
        configure = page.button(body, R.string.es_timer_configure);
        configure.setOnClickListener(v -> configure(model));
      }
    }

    boolean update(long now, boolean signal)
    {
      boolean running = model.running(now), finished = model.finished(now);
      long ms = model.value(now);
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
      if (configure != null) configure.setEnabled(!running);
      boolean completed = signal && wasRunning && finished;
      wasRunning = running;
      return completed;
    }
  }

  @Nullable @Override public View onCreateView(@NonNull LayoutInflater inflater,
      @Nullable ViewGroup parent, @Nullable Bundle state)
  {
    countdown = getArguments() != null && getArguments().getBoolean(ARG_TIMERS);
    InstrumentPage page = new InstrumentPage(requireContext());
    page.text(page.body, 15, false).setText(countdown ?
        R.string.es_timers_help : R.string.es_stopwatch_help);
    if (countdown)
    {
      for (int i = 0; i < TIMERS.length; i++) cards.add(new ClockCard(page, TIMERS[i], i + 1));
    }
    else cards.add(new ClockCard(page, STOPWATCH, 0));
    render(false);
    return page.root;
  }

  private void render(boolean signal)
  {
    long now = SystemClock.elapsedRealtime();
    boolean finished = false;
    for (ClockCard card : cards) finished |= card.update(now, signal);
    if (finished && isResumed()) playTone();
  }

  private void configure(MonotonicTimer timer)
  {
    if (!isResumed() || timer.running(SystemClock.elapsedRealtime())) return;
    Context context = requireContext();
    LinearLayout content = new LinearLayout(context);
    content.setOrientation(LinearLayout.HORIZONTAL);
    content.setGravity(Gravity.CENTER);
    long seconds = timer.duration() / 1000;
    NumberPicker hours = picker(content, 99, (int) (seconds / 3600), R.string.es_timer_hours);
    NumberPicker minutes = picker(content, 59, (int) (seconds / 60 % 60), R.string.es_timer_minutes);
    NumberPicker secs = picker(content, 59, (int) (seconds % 60), R.string.es_timer_seconds);
    androidx.appcompat.app.AlertDialog dialog = new PaletteAlertDialogBuilder(context)
        .setTitle(R.string.es_timer_configure)
        .setView(content)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, null).create();
    dialog.show();
    dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
      if (!isResumed()) { dialog.dismiss(); return; }
      hours.clearFocus();
      minutes.clearFocus();
      secs.clearFocus();
      long ms = (hours.getValue() * 3600L + minutes.getValue() * 60L + secs.getValue()) * 1000;
      if (ms == 0)
      {
        android.widget.Toast.makeText(context, R.string.es_timer_invalid, android.widget.Toast.LENGTH_SHORT).show();
        return;
      }
      timer.setDuration(ms);
      render(false);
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

  private void playTone()
  {
    stopTone();
    try
    {
      tone = new ToneGenerator(AudioManager.STREAM_ALARM, 40);
      tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 300);
      handler.postDelayed(releaseTone, 400);
    }
    catch (RuntimeException ignored) { stopTone(); }
  }

  private void stopTone()
  {
    handler.removeCallbacks(releaseTone);
    if (tone != null)
    {
      tone.release();
      tone = null;
    }
  }

  @Override public void onResume()
  {
    super.onResume();
    // An expiration while away is displayed but does not play an unexpected late alarm.
    render(false);
    handler.postDelayed(refresh, 100);
  }

  @Override public void onPause()
  {
    handler.removeCallbacks(refresh);
    stopTone();
    super.onPause();
  }

  @Override public void onDestroyView()
  {
    cards.clear();
    super.onDestroyView();
  }
}
