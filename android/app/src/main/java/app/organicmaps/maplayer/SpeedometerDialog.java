package app.organicmaps.maplayer;

import android.app.Dialog;
import android.location.Location;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.widget.TextViewCompat;
import androidx.fragment.app.DialogFragment;
import app.organicmaps.MwmActivity;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.LocationState;
import app.organicmaps.sdk.settings.UnitLocale;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.Locale;

/** Live speed display only: no tracking, persistent history or network requests. */
public final class SpeedometerDialog extends DialogFragment
{
  public static final String TAG = "ExploreSenseSpeedometer";
  private static final long MAX_FIX_AGE_NS = 30_000_000_000L;
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final Runnable mRefresh = this::refresh;
  private TextView mSpeed;
  private TextView mUnit;
  private TextView mDetails;
  private View mEnableLocation;
  private LocationHelper mLocation;

  @NonNull
  @Override
  public Dialog onCreateDialog(@Nullable Bundle savedInstanceState)
  {
    mLocation = MwmApplication.from(requireContext()).getLocationHelper();
    LinearLayout content = new LinearLayout(requireContext());
    content.setOrientation(LinearLayout.VERTICAL);
    content.setGravity(Gravity.CENTER_HORIZONTAL);
    int padding = dp(20);
    content.setPadding(padding, padding, padding, padding);
    LinearLayout readout=new LinearLayout(requireContext());
    readout.setOrientation(LinearLayout.VERTICAL);
    readout.setGravity(Gravity.CENTER_HORIZONTAL);
    readout.setPadding(dp(12),dp(10),dp(12),dp(12));
    android.graphics.drawable.GradientDrawable surface=new android.graphics.drawable.GradientDrawable();
    surface.setColor(app.organicmaps.util.ThemeUtils.getColor(requireContext(),
        com.google.android.material.R.attr.colorSurfaceContainerLow));
    surface.setCornerRadius(dp(16));
    readout.setBackground(surface);
    content.addView(readout,new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT));

    mSpeed = new androidx.appcompat.widget.AppCompatTextView(requireContext());
    mSpeed.setTextSize(64);
    mSpeed.setGravity(Gravity.CENTER);
    mSpeed.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
    mSpeed.setSingleLine(true);
    TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(mSpeed, 32, 96, 2,
        android.util.TypedValue.COMPLEX_UNIT_SP);
    mSpeed.setText("—");
    readout.addView(mSpeed, new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, dp(120)));

    mUnit = new TextView(requireContext());
    mUnit.setGravity(Gravity.CENTER);
    mUnit.setTextSize(20);
    readout.addView(mUnit, new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

    mDetails = new TextView(requireContext());
    mDetails.setGravity(Gravity.CENTER);
    mDetails.setTextSize(16);
    mDetails.setPadding(0, dp(16), 0, dp(8));
    readout.addView(mDetails, new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

    com.google.android.material.button.MaterialButton enable =
        (com.google.android.material.button.MaterialButton)android.view.LayoutInflater.from(requireContext()).inflate(
            R.layout.es_instrument_button_primary,content,false);
    enable.setText(getActivity() instanceof MwmActivity ? R.string.es_speedometer_enable_location :
        R.string.es_speedometer_return_map);
    enable.setOnClickListener(v -> {
      // Reuse the map's permission and location-mode handling.
      if (getActivity() instanceof MwmActivity activity && Map.isEngineCreated())
      {
        dismiss();
        if (LocationState.getMode() == LocationState.NOT_FOLLOW_NO_POSITION)
          LocationState.nativeSwitchToNextMode();
        else
          activity.onMyPositionModeChanged(LocationState.getMode());
      }
      else if (getActivity() != null)
      {
        // Location permissions and provider activation remain owned by the map activity.
        dismiss();
        requireActivity().finish();
      }
    });
    mEnableLocation = enable;
    LinearLayout.LayoutParams actionParams=new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT);
    actionParams.topMargin=dp(12);
    content.addView(enable,actionParams);
    ScrollView scroll = new ScrollView(requireContext());
    scroll.setFillViewport(true);
    scroll.addView(content);

    return new MaterialAlertDialogBuilder(requireContext())
        .setTitle(R.string.es_speedometer_title)
        .setView(scroll)
        .setPositiveButton(android.R.string.ok, null)
        .create();
  }

  private int dp(int value)
  {
    return Math.round(value * getResources().getDisplayMetrics().density);
  }

  @Override
  public void onStart()
  {
    super.onStart();
    Dialog dialog = getDialog();
    if (dialog != null && dialog.getWindow() != null)
      app.organicmaps.util.Utils.keepScreenOn(app.organicmaps.sdk.util.Config.isKeepScreenOnEnabled(),
          dialog.getWindow());
    refresh();
  }

  @Override
  public void onStop()
  {
    mHandler.removeCallbacks(mRefresh);
    super.onStop();
  }

  private void refresh()
  {
    if (!isAdded() || mSpeed == null)
      return;
    mHandler.removeCallbacks(mRefresh);
    boolean metric = UnitLocale.getUnits() != UnitLocale.UNITS_FOOT;
    double factor = metric ? 3.6 : 2.2369362920544;
    mUnit.setText(metric ? R.string.es_speedometer_kmh : R.string.es_speedometer_mph);
    boolean active = mLocation.isActive();
    Location fix = active ? mLocation.getSavedLocation() : null;
    long age = fix == null ? Long.MAX_VALUE :
        SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos();
    boolean valid = fix != null && age >= 0 && age <= MAX_FIX_AGE_NS &&
        fix.hasSpeed() && Float.isFinite(fix.getSpeed()) && fix.getSpeed() >= 0;
    mEnableLocation.setVisibility(active ? View.GONE : View.VISIBLE);
    if (!valid)
    {
      mSpeed.setText("—");
      mDetails.setText(!active ? R.string.es_speedometer_location_off :
          fix == null || age < 0 || age > MAX_FIX_AGE_NS ? R.string.es_speedometer_waiting :
          R.string.es_speedometer_unavailable);
    }
    else
    {
      mSpeed.setText(String.format(Locale.getDefault(), "%.1f", fix.getSpeed() * factor));
      String details = getString(R.string.es_speedometer_fix_age, age / 1_000_000_000L);
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && fix.hasSpeedAccuracy() &&
          Float.isFinite(fix.getSpeedAccuracyMetersPerSecond()) && fix.getSpeedAccuracyMetersPerSecond() >= 0)
      {
        details += "\n" + getString(R.string.es_speedometer_accuracy,
            fix.getSpeedAccuracyMetersPerSecond() * factor, mUnit.getText());
      }
      mDetails.setText(details);
    }
    mHandler.postDelayed(mRefresh, 500);
  }
}
