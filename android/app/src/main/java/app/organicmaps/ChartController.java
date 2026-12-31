package app.organicmaps;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Color;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.location.TrackMeasurementGraph;
import app.organicmaps.sdk.bookmarks.data.BookmarkManager;
import app.organicmaps.sdk.bookmarks.data.ElevationInfo;
import app.organicmaps.sdk.bookmarks.data.Track;
import app.organicmaps.sdk.bookmarks.data.TrackStatistics;
import app.organicmaps.util.ThemeUtils;
import app.organicmaps.util.Utils;
import app.organicmaps.widget.placepage.AxisValueFormatter;
import app.organicmaps.widget.placepage.CurrentLocationMarkerView;
import app.organicmaps.widget.placepage.FloatingMarkerView;
import com.github.mikephil.charting.charts.LineChart;
import com.github.mikephil.charting.components.Legend;
import com.github.mikephil.charting.components.MarkerView;
import com.github.mikephil.charting.components.XAxis;
import com.github.mikephil.charting.components.YAxis;
import com.github.mikephil.charting.data.Entry;
import com.github.mikephil.charting.data.LineData;
import com.github.mikephil.charting.data.LineDataSet;
import com.github.mikephil.charting.formatter.IAxisValueFormatter;
import com.github.mikephil.charting.highlight.Highlight;
import com.github.mikephil.charting.interfaces.datasets.ILineDataSet;
import com.github.mikephil.charting.listener.OnChartValueSelectedListener;
import com.google.android.material.textview.MaterialTextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.IdentityHashMap;

public class ChartController implements OnChartValueSelectedListener
{
  private static final int CHART_Y_LABEL_COUNT = 3;
  private static final int CHART_X_LABEL_COUNT = 6;
  private static final int CHART_ANIMATION_DURATION = 0;
  private static final int CHART_FILL_ALPHA = (int) (0.12 * 255);
  private static final int CHART_AXIS_GRANULARITY = 100;
  private static final float CUBIC_INTENSITY = 0.2f;
  private static final int CURRENT_POSITION_OUT_OF_TRACK = -1;
  private static final String ELEVATION_PROFILE_POINTS = "ELEVATION_PROFILE_POINTS";

  @SuppressWarnings("NullableProblems")
  @NonNull
  private LineChart mChart;
  @SuppressWarnings("NullableProblems")
  @NonNull
  private FloatingMarkerView mFloatingMarkerView;
  @SuppressWarnings("NullableProblems")
  @NonNull
  private MarkerView mCurrentLocationMarkerView;
  @SuppressWarnings("NullableProblems")
  @NonNull
  private MaterialTextView mMaxAltitude;
  @SuppressWarnings("NullableProblems")
  @NonNull
  private MaterialTextView mMinAltitude;
  @NonNull
  private final Context mContext;
  private long mTrackId = Utils.INVALID_ID;
  private boolean mCurrentPositionOutOfTrack = true;
  private boolean mInformSelectedActivePointToCore = true;
  private TrackMeasurementGraph mMeasurementGraph;
  private boolean mSyncingMeasurement;
  private final IdentityHashMap<TrackMeasurementGraph.Point, Highlight> mMeasurementHighlights = new IdentityHashMap<>();

  public ChartController(@NonNull Context context)
  {
    mContext = context;
  }

  public void initialize(@NonNull View view)
  {
    final Resources resources = mContext.getResources();
    mChart = view.findViewById(R.id.elevation_profile_chart);

    mFloatingMarkerView = view.findViewById(R.id.floating_marker);
    mCurrentLocationMarkerView = new CurrentLocationMarkerView(mContext);
    mFloatingMarkerView.setChartView(mChart);
    mCurrentLocationMarkerView.setChartView(mChart);

    mMaxAltitude = view.findViewById(R.id.highest_altitude);
    mMinAltitude = view.findViewById(R.id.lowest_altitude);

    mChart.setBackgroundColor(ThemeUtils.getColor(mContext, R.attr.cardBackground));
    mChart.setTouchEnabled(true);
    mChart.setOnChartValueSelectedListener(this);
    mChart.setDrawGridBackground(false);
    mChart.setScaleXEnabled(true);
    mChart.setScaleYEnabled(false);
    mChart.setExtraTopOffset(0);
    int sideOffset = resources.getDimensionPixelSize(R.dimen.margin_base);
    int topOffset = 0;
    mChart.setViewPortOffsets(sideOffset, topOffset, sideOffset,
                              resources.getDimensionPixelSize(R.dimen.margin_base_plus_quarter));
    mChart.getDescription().setEnabled(false);
    mChart.setDrawBorders(false);
    Legend l = mChart.getLegend();
    l.setEnabled(false);
    initAxises();
  }

  private void highlightChartCurrentLocation()
  {
    mChart.highlightValues(Collections.singletonList(getCurrentPosHighlight()),
                           Collections.singletonList(mCurrentLocationMarkerView));
  }

  private void initAxises()
  {
    XAxis x = mChart.getXAxis();
    x.setLabelCount(CHART_X_LABEL_COUNT, false);
    x.setDrawGridLines(false);
    x.setGranularity(CHART_AXIS_GRANULARITY);
    x.setGranularityEnabled(true);
    x.setTextColor(ThemeUtils.getColor(mContext, R.attr.elevationProfileAxisLabelColor));
    x.setPosition(XAxis.XAxisPosition.BOTTOM);
    x.setAxisLineColor(ThemeUtils.getColor(mContext, androidx.appcompat.R.attr.dividerHorizontal));
    x.setAxisLineWidth(mContext.getResources().getDimensionPixelSize(R.dimen.divider_height));
    IAxisValueFormatter xAxisFormatter = new AxisValueFormatter(mChart);
    x.setValueFormatter(xAxisFormatter);

    YAxis y = mChart.getAxisLeft();
    y.setLabelCount(CHART_Y_LABEL_COUNT, false);
    y.setPosition(YAxis.YAxisLabelPosition.INSIDE_CHART);
    y.setDrawGridLines(true);
    y.setGridColor(androidx.core.graphics.ColorUtils.setAlphaComponent(
        ThemeUtils.getColor(mContext, R.attr.elevationProfileAxisLabelColor), 48));
    y.setEnabled(true);
    y.setTextColor(Color.TRANSPARENT);
    y.setAxisLineColor(Color.TRANSPARENT);
    int lineLength = mContext.getResources().getDimensionPixelSize(R.dimen.margin_eighth);
    y.enableGridDashedLine(lineLength, 2 * lineLength, 0);

    mChart.getAxisRight().setEnabled(false);
  }

  public void setData(Track track)
  {
    resetMeasurementMode();
    mTrackId = track.getTrackId();
    ElevationInfo info = track.getElevationInfo();
    TrackStatistics stats = track.getTrackStatistics();
    List<Entry> values = new ArrayList<>();

    for (ElevationInfo.Point point : info.getPoints())
      values.add(new Entry((float) point.getDistance(), point.getAltitude(), point));
    setProfile(values,stats.getMinElevation(),stats.getMaxElevation());
    highlightActivePointManually();
  }

  /** Calculated route data uses the identical chart renderer, without a fake saved track. */
  public void setRouteData(app.organicmaps.sdk.measurements.RouteElevation profile)
  {
    resetMeasurementMode();
    mTrackId = Utils.INVALID_ID;
    mCurrentPositionOutOfTrack = true;
    List<Entry> values = new ArrayList<>();
    for (int i = 0; i < profile.size(); ++i)
      values.add(new Entry((float)profile.distance(i),(float)profile.altitude(i)));
    setProfile(values,profile.minM,profile.maxM);
  }

  /** Partial DSM profile: each known run has its own linear dataset.
   * Keep the full route's horizontal extent including missing endpoints. */
  public void setTerrainRouteData(app.organicmaps.terrain.TerrainProfile.Result profile,
      List<List<app.organicmaps.terrain.TerrainProfile.Sample>> runs)
  {
    resetMeasurementMode();
    mTrackId=Utils.INVALID_ID;
    mCurrentPositionOutOfTrack=true;
    mChart.highlightValues(Collections.emptyList(),Collections.emptyList());
    List<ILineDataSet> sets=new ArrayList<>();
    for(var run:runs)
    {
      List<Entry> values=new ArrayList<>(run.size());
      for(var sample:run)
        values.add(new Entry((float)sample.distanceMeters(),(float)sample.reading().heightMeters()));
      var set=new LineDataSet(values,ELEVATION_PROFILE_POINTS);
      styleDataSet(set,true,run.size()==1);
      if(run.get(0).source()==app.organicmaps.terrain.TerrainProfile.Source.FALLBACK)
      {
        int color=android.graphics.Color.rgb(183,125,43);
        set.setColor(color);set.setCircleColor(color);
      }
      sets.add(set);
    }
    var data=new LineData(sets);
    data.setDrawValues(false);
    mChart.getXAxis().setAxisMinimum(0);
    mChart.getXAxis().setAxisMaximum((float)profile.statistics().distanceMeters());
    mChart.setData(data);
    mChart.fitScreen();
    mMinAltitude.setText(Framework.nativeFormatAltitude(profile.statistics().minimumMeters()));
    mMaxAltitude.setText(Framework.nativeFormatAltitude(profile.statistics().maximumMeters()));
    mChart.invalidate();
  }

  /** MWM is a separate, approximate source; never combine it with DSM. */
  public void setMwmRouteData(app.organicmaps.terrain.MwmRouteProfile profile)
  {
    resetMeasurementMode();
    mTrackId=Utils.INVALID_ID;
    mCurrentPositionOutOfTrack=true;
    mChart.highlightValues(Collections.emptyList(),Collections.emptyList());
    List<ILineDataSet> sets=new ArrayList<>();
    for(var run:profile.runs)
    {
      List<Entry> values=new ArrayList<>(run.size());
      for(var p:run)
        values.add(new Entry((float)p.distanceMeters(),(float)p.heightMeters()));
      var set=new LineDataSet(values,ELEVATION_PROFILE_POINTS);
      styleDataSet(set,true,run.size()==1);
      sets.add(set);
    }
    var data=new LineData(sets);
    data.setDrawValues(false);
    mChart.getXAxis().setAxisMinimum(0);
    mChart.getXAxis().setAxisMaximum((float)profile.distanceMeters);
    mChart.setData(data);
    mChart.fitScreen();
    mMinAltitude.setText(Framework.nativeFormatAltitude(profile.minimumMeters));
    mMaxAltitude.setText(Framework.nativeFormatAltitude(profile.maximumMeters));
    mChart.invalidate();
  }

  private void resetMeasurementMode()
  {
    mChart.getXAxis().resetAxisMinimum();
    mChart.getXAxis().resetAxisMaximum();
    if (mMeasurementGraph == null) return;
    mMeasurementGraph = null;
    mMeasurementHighlights.clear();
    mFloatingMarkerView.setMeasurementMode(null);
    mChart.getXAxis().setValueFormatter(new AxisValueFormatter(mChart));
    mChart.getXAxis().setGranularity(CHART_AXIS_GRANULARITY);
    mChart.highlightValues(Collections.emptyList(), Collections.emptyList());
    mChart.fitScreen();
  }

  public void setMeasurementData(long trackId, TrackMeasurementGraph graph)
  {
    mChart.getXAxis().resetAxisMinimum();
    mChart.getXAxis().resetAxisMaximum();
    mTrackId = trackId;
    mMeasurementGraph = graph;
    mMeasurementHighlights.clear();
    mFloatingMarkerView.setMeasurementMode(graph);
    mChart.getXAxis().setGranularity(graph.distanceAxis ? CHART_AXIS_GRANULARITY : 1f);
    mChart.getXAxis().setValueFormatter(graph.distanceAxis ? new AxisValueFormatter(mChart) :
        (value, axis) -> FloatingMarkerView.formatGraphTime(value));
    mChart.highlightValues(Collections.emptyList(), Collections.emptyList());
    List<ILineDataSet> sets = new ArrayList<>();
    for (var run : graph.runs)
    {
      List<Entry> values = new ArrayList<>();
      int dataSetIndex = sets.size();
      for (var p : run)
      {
        float x = (float)graph.x(p), y = (float)p.value;
        values.add(new Entry(x, y, p));
        mMeasurementHighlights.put(p, new Highlight(x, y, dataSetIndex));
      }
      LineDataSet set = new LineDataSet(values, graph.geometry ? ELEVATION_PROFILE_POINTS : graph.field.name());
      styleDataSet(set, true, run.size() == 1);
      sets.add(set);
    }
    LineData data = new LineData(sets);
    data.setDrawValues(false);
    mChart.setData(data);
    mChart.fitScreen();
    mMinAltitude.setText(graph.geometry ? Framework.nativeFormatAltitude(graph.minimum) :
        FloatingMarkerView.formatMeasurement(graph.minimum, graph.field.unit));
    mMaxAltitude.setText(graph.geometry ? Framework.nativeFormatAltitude(graph.maximum) :
        FloatingMarkerView.formatMeasurement(graph.maximum, graph.field.unit));
    mChart.invalidate();
    syncMeasurementFromMap();
  }

  private void styleDataSet(LineDataSet set, boolean measurement, boolean singleton)
  {
    set.setMode(measurement ? LineDataSet.Mode.LINEAR : LineDataSet.Mode.CUBIC_BEZIER);
    set.setCubicIntensity(CUBIC_INTENSITY);
    set.setDrawFilled(!measurement);
    set.setDrawCircles(singleton);
    int lineThickness = mContext.getResources().getDimensionPixelSize(R.dimen.divider_width);
    set.setLineWidth(lineThickness);
    int color = ThemeUtils.getColor(mContext, R.attr.elevationProfileColor);
    set.setCircleColor(color);
    set.setColor(color);
    set.setFillAlpha(CHART_FILL_ALPHA);
    set.setFillColor(color);
    set.setDrawHorizontalHighlightIndicator(false);
    set.setHighlightLineWidth(lineThickness);
    set.setHighLightColor(ContextCompat.getColor(mContext, R.color.base_accent_transparent));

  }

  private void setProfile(List<Entry> values,double minimum,double maximum)
  {
    LineDataSet set = new LineDataSet(values, ELEVATION_PROFILE_POINTS);
    styleDataSet(set, false, false);
    LineData data = new LineData(set);
    data.setValueTextSize(mContext.getResources().getDimensionPixelSize(R.dimen.text_size_icon_title));
    data.setDrawValues(false);

    mChart.setData(data);
    mChart.animateX(CHART_ANIMATION_DURATION);

    mMinAltitude.setText(Framework.nativeFormatAltitude(minimum));
    mMaxAltitude.setText(Framework.nativeFormatAltitude(maximum));
  }

  @Override
  public void onValueSelected(Entry e, Highlight h)
  {
    mFloatingMarkerView.updateOffsets(e, h);
    if (mMeasurementGraph != null)
    {
      Highlight live = getGraphLiveHighlight();
      if (live == null)
        mChart.highlightValues(Collections.singletonList(h), Collections.singletonList(mFloatingMarkerView));
      else
        mChart.highlightValues(Arrays.asList(live,h), Arrays.asList(mCurrentLocationMarkerView,mFloatingMarkerView));
      if (!mSyncingMeasurement && e.getData() instanceof TrackMeasurementGraph.Point p)
      {
        mSyncingMeasurement = true;
        try
        {
          BookmarkManager.INSTANCE.setElevationActivePoint(mTrackId, p.distance,
              new ElevationInfo.Point(p.distance, 0, p.lat, p.lon));
        }
        finally { mSyncingMeasurement = false; }
      }
      return;
    }
    if (mTrackId == Utils.INVALID_ID || mCurrentPositionOutOfTrack)
      mChart.highlightValues(Collections.singletonList(h), Collections.singletonList(mFloatingMarkerView));
    else
      mChart.highlightValues(Arrays.asList(getCurrentPosHighlight(), h), Arrays.asList(mCurrentLocationMarkerView, mFloatingMarkerView));
    if (mTrackId == Utils.INVALID_ID)
      return;

    if (mInformSelectedActivePointToCore)
      BookmarkManager.INSTANCE.setElevationActivePoint(mTrackId, e.getX(), (ElevationInfo.Point) e.getData());
    mInformSelectedActivePointToCore = true;
  }

  @NonNull
  private Highlight getCurrentPosHighlight()
  {
    double activeX = BookmarkManager.INSTANCE.getElevationCurPositionDistance(mTrackId);
    return new Highlight((float) activeX, 0f, 0);
  }

  @Override
  public void onNothingSelected()
  {
    if (mMeasurementGraph != null)
    {
      showGraphLiveOnly();
      return;
    }
    if (mTrackId == Utils.INVALID_ID || mCurrentPositionOutOfTrack)
      return;

    highlightChartCurrentLocation();
  }

  public void onCurrentPositionChanged()
  {
    if (mMeasurementGraph != null)
    {
      if (mMeasurementGraph.distanceAxis) syncMeasurementFromMap();
      return;
    }
    if (mTrackId == Utils.INVALID_ID)
      return;

    double distance = BookmarkManager.INSTANCE.getElevationCurPositionDistance(mTrackId);
    mCurrentPositionOutOfTrack = distance == CURRENT_POSITION_OUT_OF_TRACK;
    highlightActivePointManually();
  }

  public void onElevationActivePointChanged()
  {
    if (mMeasurementGraph != null)
    {
      syncMeasurementFromMap();
      return;
    }
    if (mTrackId == Utils.INVALID_ID)
      return;

    highlightActivePointManually();
  }

  private Highlight getGraphLiveHighlight()
  {
    // Restore the inherited current-location marker on distance profiles only.
    // The core supplies distance, not segment identity, so ambiguity is hidden.
    if (mMeasurementGraph == null || !mMeasurementGraph.distanceAxis || mTrackId == Utils.INVALID_ID)
      return null;
    var p = mMeasurementGraph.atUnambiguousDistance(
        BookmarkManager.INSTANCE.getElevationCurPositionDistance(mTrackId));
    return p == null ? null : mMeasurementHighlights.get(p);
  }

  private void showGraphLiveOnly()
  {
    Highlight live = getGraphLiveHighlight();
    if (live == null) mChart.highlightValues(Collections.emptyList(),Collections.emptyList());
    else mChart.highlightValues(Collections.singletonList(live),Collections.singletonList(mCurrentLocationMarkerView));
  }

  private void syncMeasurementFromMap()
  {
    if (mSyncingMeasurement || mTrackId == Utils.INVALID_ID || mMeasurementGraph == null) return;
    double distance = BookmarkManager.INSTANCE.getElevationActivePointDistance(mTrackId);
    ElevationInfo.Point coords = BookmarkManager.INSTANCE.getElevationActivePointCoordinates(mTrackId);
    if (coords == null || distance < 0)
    {
      showGraphLiveOnly();
      return;
    }
    var p = mMeasurementGraph.nearest(distance, coords.getLatitude(), coords.getLongitude());
    mSyncingMeasurement = true;
    try
    {
      if (p == null) showGraphLiveOnly();
      else mChart.highlightValue(mMeasurementHighlights.get(p), true);
    }
    finally { mSyncingMeasurement = false; }
  }

  private void highlightActivePointManually()
  {
    Highlight highlight = getActivePoint();
    if (highlight.getX() < 0)
    {
      mChart.highlightValues(Collections.emptyList(), Collections.emptyList());
      return;
    }
    mInformSelectedActivePointToCore = false;
    mChart.highlightValue(highlight, true);
  }

  @NonNull
  private Highlight getActivePoint()
  {
    double activeX = BookmarkManager.INSTANCE.getElevationActivePointDistance(mTrackId);
    return new Highlight((float) activeX, 0f, 0);
  }

  public void onHide()
  {
    resetMeasurementMode();
    mChart.fitScreen();
    mTrackId = Utils.INVALID_ID;
  }
}
