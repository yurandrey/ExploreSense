package app.organicmaps.widget.placepage.sections;

import android.os.Bundle;
import android.widget.Button;
import app.organicmaps.location.TrackRestPresentation;
import app.organicmaps.location.TrackAnalysisPresentation;
import app.organicmaps.location.TrackMeasurementPresentation;
import app.organicmaps.sdk.location.TrackRecorder;
import app.organicmaps.sdk.location.TrackMeasurements;
import app.organicmaps.sdk.location.TrackMeasurementGraph;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import java.util.ArrayList;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import app.organicmaps.R;
import app.organicmaps.sdk.bookmarks.data.BookmarkManager;
import app.organicmaps.sdk.bookmarks.data.ElevationInfo;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.bookmarks.data.Track;
import app.organicmaps.util.UiUtils;
import app.organicmaps.widget.placepage.ElevationProfileViewRenderer;
import app.organicmaps.widget.placepage.PlacePageStateListener;
import app.organicmaps.widget.placepage.PlacePageViewModel;

public class PlacePageTrackFragment extends Fragment
    implements PlacePageStateListener, Observer<MapObject>, BookmarkManager.OnElevationActivePointChangedListener,
               BookmarkManager.OnElevationCurrentPositionChangedListener
{
  private PlacePageViewModel mViewModel;
  @Nullable
  private Track mTrack;
  private ElevationProfileViewRenderer mElevationProfileViewRenderer;
  private View mFrame;
  private View mElevationProfileView;
  private Button mRestStops;
  private Button mAnalysis;
  private Button mMeasurements;
  private Button mGraph;
  private boolean mShowingMeasurement;
  private TrackMeasurementGraph mOriginalProfile;
  private TrackMeasurementGraph mPreferredProfile;
  private String mPreferredProfileLabel;
  private androidx.appcompat.app.AlertDialog mGraphDialog;
  private long mSelectionGeneration;

  @Nullable
  @Override
  public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                           @Nullable Bundle savedInstanceState)
  {
    mViewModel = new ViewModelProvider(requireActivity()).get(PlacePageViewModel.class);
    return inflater.inflate(R.layout.placepage_track_fragment, container, false);
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);
    mElevationProfileViewRenderer = new ElevationProfileViewRenderer();

    mFrame = view;
    mElevationProfileView = mFrame.findViewById(R.id.elevation_profile);
    mElevationProfileViewRenderer.initialize(mElevationProfileView);
    mRestStops=mFrame.findViewById(R.id.es_saved_track_rests);
    mAnalysis=mFrame.findViewById(R.id.es_saved_track_analysis);
    mMeasurements=mFrame.findViewById(R.id.es_saved_track_measurements);
    mGraph=mFrame.findViewById(R.id.es_saved_track_graph);
  }

  @Override
  public void onStart()
  {
    super.onStart();
    BookmarkManager.INSTANCE.setElevationActivePointChangedListener(this);
    BookmarkManager.INSTANCE.setElevationCurrentPositionChangedListener(this);
    mViewModel.getMapObject().observe(requireActivity(), this);
  }

  @Override
  public void onStop()
  {
    super.onStop();
    BookmarkManager.INSTANCE.setElevationActivePointChangedListener(null);
    BookmarkManager.INSTANCE.setElevationCurrentPositionChangedListener(null);
    mViewModel.getMapObject().removeObserver(this);
  }

  @Override
  public void onDestroy()
  {
    super.onDestroy();
  }

  @Override
  public void onChanged(@Nullable MapObject mapObject)
  {
    // MapObject could be something else than a Track if the user already has the place page
    // opened and clicks on a non-Track POI.
    // This callback would be called before the fragment had time to be destroyed
    if (mapObject == null || !mapObject.isTrack())
    {
      invalidateGraphReview();
      mTrack = null;
      mOriginalProfile = null;
      mPreferredProfile = null;
      mPreferredProfileLabel = null;
      mShowingMeasurement = false;
      mElevationProfileViewRenderer.clear();
      UiUtils.hide(mElevationProfileView,mAnalysis,mRestStops,mMeasurements,mGraph);
      return;
    }

    Track track = (Track) mapObject;
    UiUtils.show(mAnalysis);
    mAnalysis.setOnClickListener(v->TrackAnalysisPresentation.show(requireContext(),track.getTrackId()));
    String rests=TrackRecorder.nativeSavedRestInfo(track.getTrackId());
    mRestStops.setVisibility(rests.isEmpty()?View.GONE:View.VISIBLE);
    mRestStops.setText(TrackRestPresentation.summary(requireContext(),rests,false));
    mRestStops.setOnClickListener(v->TrackRestPresentation.show(requireContext(),rests,false));
    boolean hasMeasurements = TrackRecorder.nativeHasSavedMeasurements(track.getTrackId());
    mMeasurements.setVisibility(hasMeasurements?View.VISIBLE:View.GONE);
    mMeasurements.setOnClickListener(v->TrackMeasurementPresentation.show(requireContext(),track.getTrackId()));
    mGraph.setVisibility(hasMeasurements?View.VISIBLE:View.GONE);
    mGraph.setOnClickListener(v->chooseGraph(track));
    boolean changed = mTrack == null || mTrack.getTrackId() != track.getTrackId();
    if(changed) invalidateGraphReview();
    mTrack = track;
    if (changed)
    {
      mElevationProfileViewRenderer.clear();
      mShowingMeasurement = false;
      mOriginalProfile = null;
      double[] original = TrackRecorder.nativeSavedElevationGraph(track.getTrackId());
      if (original != null && original.length > 0)
        try { mOriginalProfile = TrackMeasurementGraph.originalElevation(original,
            TrackRecorder.nativeSavedElevationDatum(track.getTrackId())); }
        catch (IllegalArgumentException ignored) {}
      loadPreferredElevation(track.getTrackId());
      showElevation(track);
    }
    else if (!mShowingMeasurement && mOriginalProfile == null)
      UiUtils.hide(mElevationProfileView);
  }

  private void loadPreferredElevation(long trackId)
  {
    mPreferredProfile=null;
    mPreferredProfileLabel=null;
    double[] summary=TrackRecorder.nativeSavedMeasurementSummary(trackId);
    var fields=TrackMeasurements.Field.values();
    if(summary==null || summary.length!=fields.length*7) return;
    // Prefer reliable direct GNSS; otherwise use the independent EGM2008 barometer.
    for(var field:new TrackMeasurements.Field[]{TrackMeasurements.Field.GNSS_EGM2008_ALTITUDE,
        TrackMeasurements.Field.BAROMETER_EGM2008_ALTITUDE})
    {
      if(summary[(field.id-1)*7]<2) continue;
      try
      {
        var candidate=TrackMeasurementGraph.altitudeProfile(field,
            TrackRecorder.nativeSavedMeasurementGraph(trackId,field.id));
        if(candidate.heightStatistics().knownIntervals()>0)
        {
          mPreferredProfile=candidate;
          mPreferredProfileLabel=getString(TrackMeasurementPresentation.label(field));
          return;
        }
      }
      catch(IllegalArgumentException ignored) {}
    }
  }

  private void showElevation(Track track)
  {
    if(mPreferredProfile!=null)
    {
      mShowingMeasurement=true;
      mElevationProfileViewRenderer.renderMeasurements(track.getTrackId(),mPreferredProfile,
          mPreferredProfileLabel);
      mGraph.setText(getString(R.string.es_track_graph_selected,mPreferredProfileLabel));
      UiUtils.show(mElevationProfileView);
      return;
    }
    showOriginalElevation(track);
  }

  private void showOriginalElevation(Track track)
  {
    mShowingMeasurement=false;
    mGraph.setText(R.string.es_track_graph_choose);
    if(mOriginalProfile!=null)
    {
      mElevationProfileViewRenderer.renderOriginalProfile(track,mOriginalProfile);
      UiUtils.show(mElevationProfileView);
    }
    else
    {
      mElevationProfileViewRenderer.clear();
      UiUtils.hide(mElevationProfileView);
    }
  }

  private void chooseGraph(Track track)
  {
    if (!isResumed() || mTrack == null || mTrack.getTrackId() != track.getTrackId()) return;
    invalidateGraphReview();
    final long token=mSelectionGeneration;
    final View reviewedView=getView();
    double[] summary = TrackRecorder.nativeSavedMeasurementSummary(track.getTrackId());
    var fields = TrackMeasurements.Field.values();
    if (summary == null || summary.length != fields.length * 7)
    {
      new PaletteAlertDialogBuilder(requireContext()).setMessage(R.string.es_track_measurements_invalid)
          .setPositiveButton(android.R.string.ok, null).show();
      return;
    }
    ArrayList<CharSequence> labels = new ArrayList<>();
    ArrayList<TrackMeasurements.Field> choices = new ArrayList<>();
    ArrayList<Boolean> byDistance = new ArrayList<>();
    if (mOriginalProfile != null)
    {
      labels.add(getString(R.string.es_track_graph_elevation));
      choices.add(null);
      byDistance.add(true);
    }
    for (var field : fields)
      if (summary[(field.id-1)*7] > 0)
      {
        String label = getString(TrackMeasurementPresentation.label(field));
        if (TrackMeasurementGraph.isAltitude(field))
        {
          labels.add(getString(R.string.es_track_graph_distance_choice,label));
          choices.add(field);
          byDistance.add(true);
        }
        labels.add(label);
        choices.add(field);
        byDistance.add(false);
      }
    mGraphDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_track_graph_choose)
        .setItems(labels.toArray(new CharSequence[0]), (dialog, which) -> {
          if (!isResumed() || getView()!=reviewedView || token!=mSelectionGeneration ||
              mGraphDialog!=dialog || mTrack == null || mTrack.getTrackId() != track.getTrackId()) return;
          var field = choices.get(which);
          if (field == null) { showOriginalElevation(mTrack); return; }
          try
          {
            double[] data = TrackRecorder.nativeSavedMeasurementGraph(track.getTrackId(), field.id);
            var graph = byDistance.get(which) ? TrackMeasurementGraph.altitudeProfile(field,data) :
                new TrackMeasurementGraph(field,data);
            mShowingMeasurement = true;
            String label = getString(TrackMeasurementPresentation.label(field));
            mElevationProfileViewRenderer.renderMeasurements(track.getTrackId(), graph, label);
            mGraph.setText(getString(R.string.es_track_graph_selected, byDistance.get(which) ?
                getString(R.string.es_track_graph_distance_choice,label) : label));
            UiUtils.show(mElevationProfileView);
          }
          catch (IllegalArgumentException ex)
          {
            new PaletteAlertDialogBuilder(requireContext()).setMessage(R.string.es_track_measurements_invalid)
                .setPositiveButton(android.R.string.ok, null).show();
          }
        }).setNegativeButton(android.R.string.cancel, null).create();
    mGraphDialog.setOnDismissListener(dialog->{
      if(mGraphDialog==dialog) invalidateGraphReview();
    });
    mGraphDialog.show();
  }

  private void invalidateGraphReview()
  {
    mSelectionGeneration++;
    var old=mGraphDialog;
    mGraphDialog=null;
    if(old!=null && old.isShowing()) old.dismiss();
  }

  @Override
  public void onPause()
  {
    invalidateGraphReview();
    super.onPause();
  }

  @Override
  public void onDestroyView()
  {
    invalidateGraphReview();
    mElevationProfileViewRenderer.clear();
    mTrack = null;
    mOriginalProfile = null;
    mPreferredProfile = null;
    mPreferredProfileLabel = null;
    mShowingMeasurement = false;
    super.onDestroyView();
  }

  @Override
  public void onElevationActivePointChanged()
  {
    if (mTrack == null)
      return;
    mElevationProfileViewRenderer.onChartElevationActivePointChanged();
    ElevationInfo.Point point = BookmarkManager.INSTANCE.getElevationActivePointCoordinates(mTrack.getTrackId());
    if (point != null)
    {
      mTrack.setLat(point.getLatitude());
      mTrack.setLon(point.getLongitude());
    }
  }

  @Override
  public void onCurrentPositionChanged()
  {
    mElevationProfileViewRenderer.onChartCurrentPositionChanged();
  }
}
