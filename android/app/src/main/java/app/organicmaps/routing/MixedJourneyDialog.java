package app.organicmaps.routing;

import android.app.Activity;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.routing.MixedJourneyState;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.LocationUtils;
import app.organicmaps.util.PaletteAlertDialogBuilder;

/** Foreground step controls. No new location listener/service; use the existing fresh fix. */
public final class MixedJourneyDialog
{
  private final Activity activity;
  private final RoutingController controller = RoutingController.get();
  private final Handler handler = new Handler(Looper.getMainLooper());
  private AlertDialog dialog, cancelDialog;
  private TextView summary, guidance;
  private MixedJourneyState state;

  private MixedJourneyDialog(Activity activity) { this.activity = activity; }

  public static AlertDialog show(Activity activity)
  {
    if (!RoutingController.get().isMixedJourney() || !RoutingController.get().isPlanning())
      return null;
    return new MixedJourneyDialog(activity).open();
  }

  private AlertDialog open()
  {
    LinearLayout body = new LinearLayout(activity);
    body.setOrientation(LinearLayout.VERTICAL);
    int pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
    body.setPadding(pad,pad,pad,pad);
    summary = new TextView(activity);
    summary.setTextSize(17);
    body.addView(summary);
    guidance = new TextView(activity);
    guidance.setPadding(0,pad,0,0);
    body.addView(guidance);
    ScrollView scroll = new ScrollView(activity);
    scroll.addView(body);
    dialog = new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_mixed_journey_title)
        .setView(scroll).setPositiveButton(R.string.es_mixed_next_step,null)
        .setNegativeButton(R.string.es_mixed_to_map,null)
        .setNeutralButton(R.string.es_mixed_cancel_journey,null).create();
    dialog.setOnDismissListener(d -> {
      handler.removeCallbacks(tick);
      if (cancelDialog != null) cancelDialog.dismiss();
    });
    dialog.show();
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> action());
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> confirmCancel());
    refresh();
    handler.postDelayed(tick,1000);
    return dialog;
  }

  private final Runnable tick = new Runnable() {
    @Override public void run()
    {
      if (dialog == null || !dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
      refresh();
      if (dialog.isShowing()) handler.postDelayed(this,1000);
    }
  };

  private Location fix()
  {
    if (!LocationUtils.checkFineLocationPermission(activity)) return null;
    Location value = MwmApplication.from(activity).getLocationHelper().getSavedLocation();
    return RoutingController.validMixedFix(value) ? value : null;
  }

  private int modeLabel(MixedJourneyState value)
  {
    if (value.connection) return R.string.es_mixed_direct_walk;
    return switch (value.mode)
    {
      case Vehicle -> R.string.es_mixed_vehicle;
      case Pedestrian -> R.string.es_mixed_pedestrian;
      case Bicycle -> R.string.es_mixed_bicycle;
      case Ruler -> R.string.es_mixed_ruler;
      default -> R.string.es_mixed_unavailable;
    };
  }

  private void refresh()
  {
    state = controller.getMixedJourney();
    if (state == null || !controller.isPlanning())
    {
      dialog.dismiss();
      return;
    }
    Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
    positive.setEnabled(false);
    double[] step = state.step();
    String title = activity.getString(R.string.es_mixed_step_number, state.index+1,state.count,
        activity.getString(modeLabel(state)));
    if (step != null && step.length == 6)
      title += "\n" + activity.getString(R.string.es_mixed_step_length,step[4]/1000);
    summary.setText(title);
    Location fix = fix();
    switch (state.phase)
    {
      case READY:
        positive.setText(R.string.es_mixed_start_step);
        if (fix == null || step == null || step.length != 6)
          guidance.setText(R.string.es_mixed_location_missing);
        else
        {
          float[] distance = new float[1];
          Location.distanceBetween(fix.getLatitude(),fix.getLongitude(),step[0],step[1],distance);
          guidance.setText(activity.getString(R.string.es_mixed_approach_start,distance[0],fix.getAccuracy()));
          positive.setEnabled(distance[0]+fix.getAccuracy() <= 50);
        }
        break;
      case DIRECT:
        positive.setText(R.string.es_mixed_confirm_arrival);
        double[] info = fix == null ? null : state.directInfo(fix.getLatitude(),fix.getLongitude(),fix.getAccuracy());
        if (info == null || info.length != 3)
          guidance.setText(R.string.es_mixed_location_missing);
        else
        {
          String bearing = Double.isNaN(info[1]) ? "—" : activity.getString(R.string.es_mixed_bearing_deg,info[1]);
          guidance.setText(activity.getString(R.string.es_mixed_direct_guidance,info[0],bearing,fix.getAccuracy()));
          positive.setEnabled(info[2] == 1);
        }
        break;
      case TRANSITION:
        guidance.setText(R.string.es_mixed_transition_ready);
        positive.setText(R.string.es_mixed_next_step);
        positive.setEnabled(true);
        break;
      case AWAITING_LEG:
        guidance.setText(R.string.es_mixed_prepare_step);
        positive.setText(R.string.es_mixed_next_step);
        positive.setEnabled(true);
        break;
      case FAILED:
        guidance.setText(fix == null ? R.string.es_mixed_location_missing : R.string.es_mixed_retry_help);
        positive.setText(R.string.es_mixed_retry_step);
        positive.setEnabled(fix != null);
        break;
      case FINISHED:
        guidance.setText(R.string.es_mixed_journey_finished);
        positive.setText(R.string.es_mixed_finish_journey);
        positive.setEnabled(true);
        break;
      case PREPARING:
        guidance.setText(R.string.es_mixed_running);
        positive.setText(R.string.es_mixed_abort_retry);
        positive.setEnabled(true);
        break;
      default:
        dialog.dismiss();
    }
  }

  private void action()
  {
    MixedJourneyState expected = state;
    if (expected == null) return;
    Location current = fix();
    boolean ok;
    switch (expected.phase)
    {
      case READY:
        ok = controller.startMixedRoad(expected,current);
        if (ok) { dialog.dismiss(); return; }
        break;
      case DIRECT: ok = controller.confirmMixedDirect(expected,current); break;
      case TRANSITION:
      case AWAITING_LEG: ok = controller.nextMixedStep(expected); break;
      case FAILED: ok = controller.retryMixedRoad(expected,current); break;
      case PREPARING: ok = controller.abortMixedRetry(expected); break;
      case FINISHED:
        var actual = controller.getMixedJourney();
        if (actual != null && actual.sameAttempt(expected) && actual.phase == expected.phase)
        {
          controller.cancel();
          dialog.dismiss();
          return;
        }
        ok = false;
        break;
      default: ok = false;
    }
    if (!ok) Toast.makeText(activity,R.string.es_mixed_action_failed,Toast.LENGTH_SHORT).show();
    if (dialog.isShowing()) refresh();
  }

  private void confirmCancel()
  {
    MixedJourneyState expected = controller.getMixedJourney();
    if (expected == null) return;
    if (cancelDialog != null) cancelDialog.dismiss();
    cancelDialog = new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_mixed_cancel_journey)
        .setMessage(R.string.es_mixed_cancel_journey_confirm)
        .setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(android.R.string.ok,(d,w) -> {
          MixedJourneyState actual = controller.getMixedJourney();
          if (actual != null && actual.id == expected.id)
          {
            controller.cancel();
            dialog.dismiss();
          }
        }).create();
    cancelDialog.setOnDismissListener(d -> { if (cancelDialog == d) cancelDialog = null; });
    cancelDialog.show();
  }
}
