package app.organicmaps.settings;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import app.organicmaps.R;
import app.organicmaps.sdk.measurements.StepSession;

/** Explicit foreground-only session. No activity history, background service or location. */
@Keep
public final class StepCounterFragment extends Fragment
{
  private static final String STATE_COUNT = "step_count";
  private final Handler handler = new Handler(Looper.getMainLooper());
  private StepSession session;
  private SensorManager manager;
  private Sensor activeSensor;
  private SensorEventListener activeListener;
  private TextView count, status;
  private Button start;
  private int statusId = R.string.es_steps_idle;
  private boolean permissionPending;

  private final ActivityResultLauncher<String> permission =
      registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
        permissionPending = false;
        if (!granted) statusId = R.string.es_steps_permission_denied;
        else if (isResumed()) startSession();
        else statusId = R.string.es_steps_idle;
        render();
      });

  @Override public void onCreate(@Nullable Bundle state)
  {
    super.onCreate(state);
    long saved = state == null ? 0 : Math.max(0, state.getLong(STATE_COUNT, 0));
    session = new StepSession(saved);
    if (saved != 0) statusId = R.string.es_steps_paused;
  }

  @Nullable @Override public View onCreateView(@NonNull LayoutInflater inflater,
      @Nullable ViewGroup parent, @Nullable Bundle state)
  {
    Context context = requireContext();
    manager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
    InstrumentPage page = new InstrumentPage(context);
    page.text(page.body, 15, false).setText(R.string.es_steps_help);
    count = page.text(page.body, 38, true);
    status = page.text(page.body, 15, true);
    LinearLayout row = page.row(page.body);
    start = page.button(row, R.string.es_instrument_start);
    Button reset = page.button(row, R.string.es_instrument_reset);
    start.setOnClickListener(v -> {
      if (session.active()) stopSession();
      else startWithPermission();
      render();
    });
    reset.setOnClickListener(v -> {
      stopSession();
      session.reset();
      statusId = R.string.es_steps_idle;
      render();
    });
    render();
    return page.root;
  }

  private boolean allowed()
  {
    return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
        ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACTIVITY_RECOGNITION) ==
            PackageManager.PERMISSION_GRANTED;
  }

  private void startWithPermission()
  {
    if (!isResumed() || permissionPending) return;
    if (!allowed())
    {
      permissionPending = true;
      permission.launch(Manifest.permission.ACTIVITY_RECOGNITION);
      render();
      return;
    }
    startSession();
  }

  private void startSession()
  {
    if (!isResumed() || session.active() || !allowed()) return;
    session.start();
    if (tryRegister(Sensor.TYPE_STEP_COUNTER))
      statusId = R.string.es_steps_wait_baseline;
    else if (tryRegister(Sensor.TYPE_STEP_DETECTOR))
      statusId = R.string.es_steps_detector;
    else
    {
      session.pause();
      statusId = R.string.es_steps_unavailable;
    }
    render();
  }

  @SuppressLint("MissingPermission") // checked by startSession before either registration
  private boolean tryRegister(int type)
  {
    if (manager == null) return false;
    try
    {
      Sensor sensor = manager.getDefaultSensor(type);
      if (sensor == null) return false;
      final long startedNs = SystemClock.elapsedRealtimeNanos();
      SensorEventListener listener = new SensorEventListener() {
        private long lastEvent;
        @Override public void onSensorChanged(SensorEvent event)
        {
          if (activeListener != this || event.sensor != activeSensor || event.values.length == 0 ||
              event.timestamp <= lastEvent || event.timestamp <= 0 ||
              event.timestamp > SystemClock.elapsedRealtimeNanos()) return;
          // The first lifetime-counter snapshot can describe a step before registration.
          // Detector events, unlike the baseline snapshot, must belong to this session.
          if (type == Sensor.TYPE_STEP_DETECTOR && event.timestamp < startedNs) return;
          lastEvent = event.timestamp;
          if (type == Sensor.TYPE_STEP_COUNTER)
          {
            if (!session.acceptCounter(event.values[0])) return;
            statusId = R.string.es_steps_counter;
          }
          else
          {
            if (event.values[0] != 1f || !session.acceptStep()) return;
          }
          render();
        }
        @Override public void onAccuracyChanged(Sensor s, int accuracy) {}
      };
      activeSensor = sensor;
      activeListener = listener;
      if (manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler))
        return true;
    }
    catch (RuntimeException ignored) { /* unavailable or revoked sensor */ }
    activeSensor = null;
    activeListener = null;
    return false;
  }

  private void stopSession()
  {
    SensorEventListener listener = activeListener;
    Sensor sensor = activeSensor;
    activeListener = null;
    activeSensor = null;
    if (listener != null && manager != null && sensor != null)
      manager.unregisterListener(listener, sensor);
    if (session.active()) statusId = R.string.es_steps_paused;
    session.pause();
    render();
  }

  private void render()
  {
    if (count == null || status == null || start == null || session == null) return;
    count.setText(getString(R.string.es_steps_count, session.count()));
    status.setText(statusId);
    start.setText(session.active() ? R.string.es_instrument_pause : R.string.es_instrument_start);
    start.setEnabled(!permissionPending);
  }

  @Override public void onPause()
  {
    stopSession();
    super.onPause();
  }

  @Override public void onSaveInstanceState(@NonNull Bundle out)
  {
    out.putLong(STATE_COUNT, session.count());
    super.onSaveInstanceState(out);
  }

  @Override public void onDestroyView()
  {
    count = null;
    status = null;
    start = null;
    manager = null;
    super.onDestroyView();
  }
}
