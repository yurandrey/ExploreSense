package app.organicmaps.settings;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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

/** Controls an explicitly started foreground service; leaving this screen never starts counting. */
@Keep
public final class StepCounterFragment extends Fragment
{
  private final Handler handler = new Handler(Looper.getMainLooper());
  private TextView count, status;
  private Button start, reset;
  private int localStatus;
  private boolean permissionPending;
  private boolean requestingNotifications;
  private final ActivityResultLauncher<String> permission =
      registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
        permissionPending = false;
        localStatus = granted ? R.string.es_steps_press_start :
            requestingNotifications ? R.string.es_steps_notifications_required : R.string.es_steps_permission_denied;
        render();
      });
  private final Runnable refresh = new Runnable() {
    @Override public void run()
    {
      if (!isResumed()) return;
      render();
      handler.postDelayed(this, 250);
    }
  };

  @Nullable @Override public View onCreateView(@NonNull LayoutInflater inflater,
      @Nullable ViewGroup parent, @Nullable Bundle state)
  {
    Context context = requireContext();
    InstrumentPage page = new InstrumentPage(context);
    LinearLayout card=page.card(page.body);
    count = page.readout(card, 38, false);
    status = page.text(card, 15, true);
    LinearLayout row = page.buttonRow(card);
    start = page.primaryButton(row, R.string.es_instrument_start);
    reset = page.button(row, R.string.es_instrument_reset);
    page.description(page.body,R.string.es_steps_help);
    start.setOnClickListener(v -> {
      localStatus = 0;
      if (StepCountingService.running()) StepCountingService.pauseCounting(requireContext());
      else startWithPermission();
      render();
    });
    reset.setOnClickListener(v -> {
      localStatus = 0;
      StepCountingService.resetCount(requireContext());
      render();
    });
    render();
    return page.root;
  }

  private void startWithPermission()
  {
    if (!isResumed() || permissionPending || StepCountingService.starting()) return;
    Context context = requireContext();
    if (!StepCountingService.activityAllowed(context))
    {
      permissionPending = true;
      requestingNotifications = false;
      permission.launch(Manifest.permission.ACTIVITY_RECOGNITION);
      return;
    }
    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
        Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
    {
      permissionPending = true;
      requestingNotifications = true;
      permission.launch(Manifest.permission.POST_NOTIFICATIONS);
      return;
    }
    if (!StepCountingService.notificationsAllowed(context))
    {
      localStatus = R.string.es_steps_notifications_required;
      return;
    }
    StepCountingService.startCounting(context);
  }

  private void render()
  {
    if (count == null) return;
    boolean running = StepCountingService.running(), busy = StepCountingService.starting();
    count.setText(getString(R.string.es_steps_count, StepCountingService.count()));
    status.setText(busy ? R.string.es_steps_transition :
        localStatus != 0 ? localStatus : StepCountingService.status());
    start.setText(running ? R.string.es_instrument_pause : R.string.es_instrument_start);
    start.setEnabled(!permissionPending && !busy);
    reset.setEnabled(!permissionPending && !busy);
  }

  @Override public void onResume()
  {
    super.onResume();
    refresh.run();
  }

  @Override public void onPause()
  {
    handler.removeCallbacks(refresh);
    super.onPause();
  }

  @Override public void onDestroyView()
  {
    count = status = null;
    start = reset = null;
    super.onDestroyView();
  }
}
