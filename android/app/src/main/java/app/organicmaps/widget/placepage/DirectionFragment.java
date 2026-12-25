package app.organicmaps.widget.placepage;

import android.location.Location;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import app.organicmaps.MwmActivity;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.bookmarks.data.DistanceAndAzimut;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.util.UiUtils;
import app.organicmaps.util.Utils;
import app.organicmaps.widget.TargetCompassView;
import app.organicmaps.measurements.PhoneMeasurements;
import app.organicmaps.sdk.measurements.Measurement;
import app.organicmaps.sdk.measurements.Measurement.Quantity;
import app.organicmaps.sdk.measurements.TargetDirection;
import app.organicmaps.sdk.location.LocationHelper;
import java.util.EnumSet;
import java.util.Locale;
import com.google.android.material.textview.MaterialTextView;

public class DirectionFragment extends DialogFragment
{
  private static final String EXTRA_MAP_OBJECT = "MapObject";

  private TargetCompassView mAvDirection;
  private MaterialTextView mTvTitle;
  private MaterialTextView mTvSubtitle;
  private MaterialTextView mTvDistance;
  private MaterialTextView mTvAzimuth;

  private MapObject mMapObject;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final Runnable refreshDirection = this::refreshDirection;
  private PhoneMeasurements measurements;
  private PhoneMeasurements.Subscription subscription;
  private LocationHelper location;

  @Override
  public void onCreate(@Nullable Bundle savedInstanceState)
  {
    super.onCreate(savedInstanceState);
    setStyle(STYLE_NORMAL, R.style.MwmTheme_DialogFragment_Fullscreen_Translucent);
  }

  @Override
  public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState)
  {
    final View root = inflater.inflate(R.layout.fragment_direction, container, false);
    root.setOnTouchListener((v, event) -> {
      root.performClick();
      dismiss();
      return false;
    });
    initViews(root);
    if (savedInstanceState != null)
      setMapObject(Utils.getParcelable(savedInstanceState, EXTRA_MAP_OBJECT, MapObject.class));

    return root;
  }

  @Override
  public void onSaveInstanceState(Bundle outState)
  {
    outState.putParcelable(EXTRA_MAP_OBJECT, mMapObject);
    super.onSaveInstanceState(outState);
  }

  private void initViews(View root)
  {
    mAvDirection = root.findViewById(R.id.av__direction);
    mTvTitle = root.findViewById(R.id.tv__title);
    mTvSubtitle = root.findViewById(R.id.tv__subtitle);
    mTvDistance = root.findViewById(R.id.tv__straight_distance);
    mTvAzimuth = root.findViewById(R.id.tv__azimuth);
    mAvDirection.setInk(mTvDistance.getCurrentTextColor());
    mTvDistance.setText("—");
    mTvAzimuth.setText(R.string.es_target_wait_position);

    UiUtils.waitLayout(mTvTitle, () -> {
      final int height = mTvTitle.getHeight();
      final int lineHeight = mTvTitle.getLineHeight();
      mTvTitle.setMaxLines(height / lineHeight);
    });
  }

  public void setMapObject(MapObject object)
  {
    mMapObject = object;
    refreshViews();
  }

  private void refreshViews()
  {
    if (mMapObject != null && isResumed())
    {
      mTvTitle.setText(mMapObject.getTitle());
      mTvSubtitle.setText(mMapObject.getSubtitle());
    }
  }

  @Override
  public void onResume()
  {
    super.onResume();
    MwmApplication app = MwmApplication.from(requireContext());
    location = app.getLocationHelper();
    measurements = app.getPhoneMeasurements();
    subscription = measurements.subscribe(EnumSet.of(Quantity.TRUE_HEADING_DEG, Quantity.MAGNETIC_HEADING_DEG));
    ((MwmActivity) requireActivity()).hideOrShowUIWithoutClosingPlacePage(true);
    refreshViews();
    refreshDirection();
  }

  @Override
  public void onPause()
  {
    handler.removeCallbacks(refreshDirection);
    if (mAvDirection != null) mAvDirection.update(null, Double.NaN);
    if (subscription != null) subscription.close();
    subscription = null;
    measurements = null;
    location = null;
    super.onPause();
  }

  @Override
  public void onStop()
  {
    super.onStop();
    ((MwmActivity) requireActivity()).hideOrShowUIWithoutClosingPlacePage(false);
  }

  private void refreshDirection()
  {
    handler.removeCallbacks(refreshDirection);
    if (!isResumed() || measurements == null || mMapObject == null || mAvDirection == null) return;
    long now = SystemClock.elapsedRealtimeNanos();
    Location fix = location.isActive() ? location.getSavedLocation() : null;
    long age = fix == null ? Long.MAX_VALUE : now - fix.getElapsedRealtimeNanos();
    double targetBearing = Double.NaN;
    Measurement heading = measurements.latest(Quantity.TRUE_HEADING_DEG);
    if (heading != null && !heading.isFresh(now)) heading = null;
    String distanceText = "—";
    String details = getString(R.string.es_target_wait_position);
    if (fix != null && fix.getElapsedRealtimeNanos() > 0 && age >= 0 && age <= 30_000_000_000L)
    {
      try
      {
        TargetDirection target = TargetDirection.between(fix.getLatitude(), fix.getLongitude(),
            mMapObject.getLat(), mMapObject.getLon());
        DistanceAndAzimut distance = Framework.nativeGetDistanceAndAzimuthFromLatLon(
            mMapObject.getLat(), mMapObject.getLon(), fix.getLatitude(), fix.getLongitude(), 0.0);
        distanceText = distance.getDistance().toString(requireContext());
        if (!target.isDirectionUsable(fix.hasAccuracy() ? fix.getAccuracy() : Double.NaN))
          details = getString(R.string.es_target_direction_uncertain);
        else
        {
          String bearing = String.format(Locale.getDefault(), "%03d°", Math.round(target.bearingDeg) % 360);
          details = getString(R.string.es_target_true_bearing, bearing);
          if (heading == null)
            details += "\n" + getString(R.string.es_target_wait_compass);
          else
          {
            double nativeBearing = distance.getAzimuth();
            if (Double.isFinite(nativeBearing) && nativeBearing >= 0)
              targetBearing = Math.toDegrees(nativeBearing);
            details += "\n" + getString(R.string.es_target_map_bearing,
                Double.isFinite(targetBearing) ? String.format(Locale.getDefault(), "%03d°",
                    Math.round(targetBearing) % 360) : "—");
            details += "\n" + getString(R.string.es_target_phone_heading,
                String.format(Locale.getDefault(), "%03d°", Math.round(heading.value) % 360));
          }
        }
      }
      catch (IllegalArgumentException ignored)
      {
        targetBearing = Double.NaN;
        distanceText = "—";
        details = getString(R.string.es_target_wait_position);
      }
    }
    mAvDirection.update(heading, targetBearing);
    if (!android.text.TextUtils.equals(mTvDistance.getText(), distanceText))
      mTvDistance.setText(distanceText);
    if (!android.text.TextUtils.equals(mTvAzimuth.getText(), details))
      mTvAzimuth.setText(details);
    handler.postDelayed(refreshDirection, 40);
  }
}
