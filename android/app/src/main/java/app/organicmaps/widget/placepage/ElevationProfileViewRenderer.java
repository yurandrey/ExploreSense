package app.organicmaps.widget.placepage;

import android.content.Context;
import android.view.View;
import android.widget.RelativeLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.widget.NestedScrollView;
import app.organicmaps.ChartController;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.measurements.ProfileDisplayScale;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import app.organicmaps.sdk.bookmarks.data.ElevationInfo;
import app.organicmaps.sdk.bookmarks.data.Track;
import app.organicmaps.sdk.bookmarks.data.TrackStatistics;
import app.organicmaps.util.UiUtils;
import app.organicmaps.util.Utils;
import com.google.android.material.textview.MaterialTextView;
import java.util.Objects;

public class ElevationProfileViewRenderer implements PlacePageStateListener
{
  // Must be correspond to map/elevation_info.hpp constants.
  private static final int MAX_DIFFICULTY_LEVEL = 3;
  private static final int UNKNOWN_DIFFICULTY = 0;
  @NonNull
  private final View[] mDifficultyLevels = new View[MAX_DIFFICULTY_LEVEL];
  @SuppressWarnings("NullableProblems")
  @NonNull
  private NestedScrollView mScrollView;
  @SuppressWarnings("NullableProblems")
  @NonNull
  private MaterialTextView mTitle;
  @SuppressWarnings("NullableProblems")
  @NonNull
  private MaterialTextView mAscent;
  @SuppressWarnings("NullableProblems")
  @NonNull
  private MaterialTextView mDescent;
  @SuppressWarnings("NullableProblems")
  @NonNull
  private MaterialTextView mMaxAltitude;
  @SuppressWarnings("NullableProblems")
  @NonNull
  private MaterialTextView mMinAltitude;
  @SuppressWarnings("NullableProblems")
  @NonNull
  private MaterialTextView mTime;
  @SuppressWarnings("NullableProblems")
  @NonNull
  private ChartController mChartController;
  @Nullable
  private ElevationInfo mElevationInfo;
  @SuppressWarnings("NullableProblems")
  @NonNull
  private View mDifficultyContainer;
  @SuppressWarnings("NullableProblems")
  @NonNull
  private View mTimeContainer;
  private View mTitleContainer;
  private View mAltitudeStats;
  private ElevationProfileChart mProfileChart;
  private View mPlotArea;
  private android.widget.TextView mVerticalScale;
  private int mNormalPlotHeight,mFixedVerticalPixels;
  private ProfileDisplayScale mScale=ProfileDisplayScale.NORMAL;

  public void render(@NonNull Track track)
  {
    showVerticalScale(true);
    final Context context = mAscent.getContext();
    TrackStatistics stats = track.getTrackStatistics();

    UiUtils.show(mAltitudeStats);
    mElevationInfo = track.getElevationInfo();
    mChartController.setData(track);
    UiUtils.hide(mTitleContainer);
    mTitle.setText(track.getName());
    setDifficulty(mElevationInfo.getDifficulty());
    mAscent.setText(formatDistance(context, (int) stats.getAscent()));
    mDescent.setText(formatDistance(context, (int) stats.getDescent()));
    mMaxAltitude.setText(formatDistance(context, stats.getMaxElevation()));
    mMinAltitude.setText(formatDistance(context, stats.getMinElevation()));
    UiUtils.hide(mTimeContainer);
    mTime.setText(Utils.formatRoutingTime(mAscent.getContext(), (int) stats.getDuration(), R.dimen.text_size_body_2));
  }

  public void renderRoute(app.organicmaps.sdk.measurements.RouteElevation profile)
  {
    showVerticalScale(true);
    UiUtils.show(mAltitudeStats);
    mElevationInfo = null;
    mChartController.setRouteData(profile);
    UiUtils.hide(mTitleContainer,mDifficultyContainer,mTimeContainer);
    mAscent.setText(Framework.nativeFormatAltitude(profile.ascentM));
    mDescent.setText(Framework.nativeFormatAltitude(profile.descentM));
    mMaxAltitude.setText(Framework.nativeFormatAltitude(profile.maxM));
    mMinAltitude.setText(Framework.nativeFormatAltitude(profile.minM));
  }

  public void renderTerrainPartial(app.organicmaps.terrain.TerrainProfile.Result profile,
      java.util.List<java.util.List<app.organicmaps.terrain.TerrainProfile.Sample>> runs)
  {
    showVerticalScale(true);
    UiUtils.show(mAltitudeStats);
    mElevationInfo=null;
    mChartController.setTerrainRouteData(profile,runs);
    UiUtils.hide(mTitleContainer,mDifficultyContainer,mTimeContainer);
    var s=profile.statistics();
    mAscent.setText(Double.isFinite(s.knownAscentMeters())?
        Framework.nativeFormatAltitude(s.knownAscentMeters()):"—");
    mDescent.setText(Double.isFinite(s.knownDescentMeters())?
        Framework.nativeFormatAltitude(s.knownDescentMeters()):"—");
    mMaxAltitude.setText(Framework.nativeFormatAltitude(s.maximumMeters()));
    mMinAltitude.setText(Framework.nativeFormatAltitude(s.minimumMeters()));
  }

  public void renderMwmRoute(app.organicmaps.terrain.MwmRouteProfile profile)
  {
    showVerticalScale(true);
    UiUtils.show(mAltitudeStats);
    mElevationInfo=null;
    mChartController.setMwmRouteData(profile);
    UiUtils.hide(mTitleContainer,mDifficultyContainer,mTimeContainer);
    mAscent.setText(Framework.nativeFormatAltitude(profile.ascentMeters));
    mDescent.setText(Framework.nativeFormatAltitude(profile.descentMeters));
    mMaxAltitude.setText(Framework.nativeFormatAltitude(profile.maximumMeters));
    mMinAltitude.setText(Framework.nativeFormatAltitude(profile.minimumMeters));
  }

  public void renderOriginalProfile(Track track, app.organicmaps.sdk.location.TrackMeasurementGraph graph)
  {
    showVerticalScale(true);
    mElevationInfo = null;
    UiUtils.show(mAltitudeStats, mTitleContainer);
    UiUtils.hide(mDifficultyContainer, mTimeContainer);
    int title=switch(graph.heightDatum)
    {
      case app.organicmaps.sdk.location.TrackMeasurementGraph.DATUM_WGS84_ELLIPSOID ->
          R.string.es_track_graph_wgs84_ellipsoid;
      case app.organicmaps.sdk.location.TrackMeasurementGraph.DATUM_EGM2008 ->
          R.string.es_track_graph_egm2008;
      case app.organicmaps.sdk.location.TrackMeasurementGraph.DATUM_EGM96 ->
          R.string.es_track_graph_egm96;
      default -> R.string.es_track_graph_original_datum;
    };
    mTitle.setText(title);
    var stats=graph.heightStatistics();
    mAscent.setText(Double.isFinite(stats.ascentMeters())?
        Framework.nativeFormatAltitude(stats.ascentMeters()):"—");
    mDescent.setText(Double.isFinite(stats.descentMeters())?
        Framework.nativeFormatAltitude(stats.descentMeters()):"—");
    mMaxAltitude.setText(Framework.nativeFormatAltitude(graph.maximum));
    mMinAltitude.setText(Framework.nativeFormatAltitude(graph.minimum));
    mChartController.setMeasurementData(track.getTrackId(), graph);
  }

  public void renderMeasurements(long trackId, app.organicmaps.sdk.location.TrackMeasurementGraph graph, String label)
  {
    showVerticalScale(app.organicmaps.sdk.location.TrackMeasurementGraph.isAltitude(graph.field));
    mElevationInfo = null;
    UiUtils.hide(mAltitudeStats, mDifficultyContainer, mTimeContainer);
    UiUtils.show(mTitleContainer);
    mTitle.setText(mTitle.getContext().getString(graph.distanceAxis ? R.string.es_track_graph_distance_title :
        R.string.es_track_graph_title, label));
    if(app.organicmaps.sdk.location.TrackMeasurementGraph.isAltitude(graph.field))
    {
      var stats=graph.heightStatistics();
      UiUtils.show(mAltitudeStats);
      mTitle.append("\n"+mTitle.getContext().getString(R.string.es_track_graph_known_intervals,
          stats.knownIntervals()));
      mAscent.setText(Double.isFinite(stats.ascentMeters())?
          Framework.nativeFormatAltitude(stats.ascentMeters()):"—");
      mDescent.setText(Double.isFinite(stats.descentMeters())?
          Framework.nativeFormatAltitude(stats.descentMeters()):"—");
      mMinAltitude.setText(Framework.nativeFormatAltitude(graph.minimum));
      mMaxAltitude.setText(Framework.nativeFormatAltitude(graph.maximum));
    }
    mChartController.setMeasurementData(trackId, graph);
  }

  public void clear()
  {
    showVerticalScale(false);
    mChartController.onHide();
  }

  @NonNull
  private static String formatDistance(final Context context, int distance)
  {
    return Framework.nativeFormatAltitude(distance);
  }

  public void initialize(@Nullable View view)
  {
    Objects.requireNonNull(view);
    mChartController = new ChartController(view.getContext());
    mChartController.initialize(view);
    mProfileChart=view.findViewById(R.id.elevation_profile_chart);
    mPlotArea=(View)mProfileChart.getParent();
    mNormalPlotHeight=mPlotArea.getLayoutParams().height;
    // Match ChartController's fixed vertical viewport offsets.
    mFixedVerticalPixels=view.getResources().getDimensionPixelSize(R.dimen.margin_base_plus_quarter);
    mVerticalScale=view.findViewById(R.id.es_chart_vertical_scale);
    if(mVerticalScale!=null)
    {
      mVerticalScale.setOnClickListener(v->chooseVerticalScale());
      showVerticalScale(false);
    }
    View reset=view.findViewById(R.id.es_chart_reset_zoom);
    if(reset!=null) reset.setOnClickListener(v->{
      setVerticalScale(ProfileDisplayScale.NORMAL);
      mProfileChart.fitScreen();
      mProfileChart.invalidate();
    });
    mScrollView = (NestedScrollView) view;
    mTitle = view.findViewById(R.id.title);
    mTitleContainer = view.findViewById(R.id.title_container);
    mAltitudeStats = view.findViewById(R.id.es_elevation_statistics);
    mAscent = view.findViewById(R.id.ascent);
    mDescent = view.findViewById(R.id.descent);
    mMaxAltitude = view.findViewById(R.id.max_altitude);
    mMinAltitude = view.findViewById(R.id.min_altitude);
    mTimeContainer = view.findViewById(R.id.time_container);
    mTime = mTimeContainer.findViewById(R.id.time);
    mDifficultyContainer = view.findViewById(R.id.difficulty_container);
    mDifficultyLevels[0] = mDifficultyContainer.findViewById(R.id.difficulty_level_1);
    mDifficultyLevels[1] = mDifficultyContainer.findViewById(R.id.difficulty_level_2);
    mDifficultyLevels[2] = mDifficultyContainer.findViewById(R.id.difficulty_level_3);
  }

  private void showVerticalScale(boolean available)
  {
    if(mVerticalScale==null) return;
    available=available && mNormalPlotHeight>mFixedVerticalPixels;
    if(!available) setVerticalScale(ProfileDisplayScale.NORMAL);
    mVerticalScale.setVisibility(available?View.VISIBLE:View.GONE);
  }

  private void setVerticalScale(ProfileDisplayScale scale)
  {
    mScale=scale;
    if(mVerticalScale==null || mNormalPlotHeight<=mFixedVerticalPixels) return;
    var params=mPlotArea.getLayoutParams();
    int height=scale.chartHeight(mNormalPlotHeight,mFixedVerticalPixels);
    if(params.height!=height)
    {
      params.height=height;
      mPlotArea.setLayoutParams(params);
      mProfileChart.invalidate();
    }
    // Values, data sets, statistics and chart's horizontal transform are
    // untouched. The full height range stays in the chart; the containing
    // scroll view handles a taller layout.
    mVerticalScale.setText(mVerticalScale.getContext().getString(
        R.string.es_profile_vertical_scale_value,scale.percent()));
  }

  private void chooseVerticalScale()
  {
    if(mVerticalScale==null || mVerticalScale.getVisibility()!=View.VISIBLE) return;
    var context=mVerticalScale.getContext();
    var options=ProfileDisplayScale.values();
    var labels=new String[options.length];
    for(int i=0;i<options.length;i++)
      labels[i]=context.getString(R.string.es_profile_vertical_scale_option,options[i].percent());
    new PaletteAlertDialogBuilder(context).setTitle(R.string.es_profile_vertical_scale)
        .setSingleChoiceItems(labels,mScale.ordinal(),(dialog,index)->{
          setVerticalScale(options[index]);
          dialog.dismiss();
        })
        .setNegativeButton(android.R.string.cancel,null).show();
  }

  private void setDifficulty(int level)
  {
    for (View levelView : mDifficultyLevels)
      levelView.setEnabled(false);

    boolean invalidDifficulty = level > MAX_DIFFICULTY_LEVEL || level == UNKNOWN_DIFFICULTY;
    UiUtils.hideIf(invalidDifficulty, mDifficultyContainer);
    RelativeLayout.LayoutParams params = (RelativeLayout.LayoutParams) mTimeContainer.getLayoutParams();
    params.removeRule(RelativeLayout.ALIGN_PARENT_END);
    params.removeRule(RelativeLayout.ALIGN_PARENT_RIGHT);
    params.removeRule(RelativeLayout.ALIGN_PARENT_START);
    params.removeRule(RelativeLayout.ALIGN_PARENT_LEFT);
    params.addRule(invalidDifficulty ? RelativeLayout.ALIGN_PARENT_START : RelativeLayout.ALIGN_PARENT_END);
    mTimeContainer.setLayoutParams(params);

    if (invalidDifficulty)
      return;

    for (int i = 0; i < level; i++)
      mDifficultyLevels[i].setEnabled(true);
  }

  public void onChartElevationActivePointChanged()
  {
    mChartController.onElevationActivePointChanged();
  }

  public void onChartCurrentPositionChanged()
  {
    mChartController.onCurrentPositionChanged();
  }
}
