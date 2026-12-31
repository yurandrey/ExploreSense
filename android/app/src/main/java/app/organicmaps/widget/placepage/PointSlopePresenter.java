// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.widget.placepage;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import app.organicmaps.R;
import app.organicmaps.MwmApplication;
import app.organicmaps.measurements.PhoneMeasurements;
import app.organicmaps.sdk.measurements.Measurement;
import app.organicmaps.sdk.terrain.NativeTerrain;
import app.organicmaps.terrain.TerrainData;
import app.organicmaps.terrain.TerrainGeometry;
import java.io.IOException;
import java.util.Objects;
import java.util.EnumSet;
import java.util.concurrent.atomic.AtomicBoolean;

/** Main-thread presentation of one selected coordinate. At most one
 * pending/running job per presenter; superseded points never publish.
 * The worker uses only application context and immutable request data. */
final class PointSlopePresenter
{
  private record Demand(TerrainGeometry.Point point,String dataset,long revision) {}
  private record Job(Demand demand,AtomicBoolean cancelled) {}
  private final TextView label;
  private final Context app;
  private final Handler main=new Handler(Looper.getMainLooper());
  private final Runnable poll=this::refresh;
  private boolean started;
  private TerrainGeometry.Point point;
  private Demand demand;
  private Job active;
  private boolean settled;
  private NativeTerrain.PointSlope current;
  private AlertDialog directionDialog;
  private PhoneMeasurements.Subscription headingSubscription;
  private final Runnable headingPoll=this::refreshHeading;
  private TextView headingValue;
  private boolean resumed;

  PointSlopePresenter(TextView label)
  {
    this.label=Objects.requireNonNull(label);
    app=label.getContext().getApplicationContext();
    label.setOnClickListener(v->showDirectionDialog());
    label.setClickable(false);
  }

  void start() { started=true;refresh(); }
  void resume() { resumed=true; }
  void pause() { resumed=false;closeDirectionDialog(); }
  void stop()
  {
    started=false;resumed=false;point=null;demand=null;settled=false;
    invalidateResult();
    main.removeCallbacks(poll);
    if(active!=null) active.cancelled().set(true);
    label.setVisibility(View.GONE);
    label.setText("");
  }

  void setPoint(TerrainGeometry.Point value)
  {
    point=value;
    refresh();
  }

  private void refresh()
  {
    main.removeCallbacks(poll);
    if(!started || point==null)
    {
      demand=null;settled=false;
      invalidateResult();
      if(active!=null) active.cancelled().set(true);
      label.setVisibility(View.GONE);label.setText("");
      return;
    }
    long rev=TerrainData.renderRevision();
    String id=TerrainData.selectedId(app);
    if(rev!=TerrainData.renderRevision()) rev=-1;
    var next=new Demand(point,id,rev);
    if(!next.equals(demand))
    {
      demand=next;settled=false;
      invalidateResult();
      if(active!=null) active.cancelled().set(true);
      label.setVisibility(View.VISIBLE);
      label.setText((rev&1)!=0?R.string.es_point_slope_busy:
          id==null?R.string.es_point_slope_select_dem:R.string.es_point_slope_calculating);
    }
    if(!settled && active==null && id!=null && (rev&1)==0)
    {
      var job=new Job(next,new AtomicBoolean());
      active=job;
      try
      {
        TerrainData.execute(()->{
          NativeTerrain.SourcedPointSlope result=null;
          try
          {
            if(!job.cancelled().get())
              result=TerrainData.preferredPointSlope(app,job.demand().dataset(),job.demand().revision(),
                  job.demand().point(),job.cancelled()::get);
          }
          catch(IOException | RuntimeException failure)
          {
            // No path, coordinate or exception detail in diagnostics.
          }
          finally
          {
            var completed=result;
            main.post(()->complete(job,completed));
          }
        });
      }
      catch(RuntimeException failure)
      {
        active=null;settled=true;label.setText(R.string.es_point_slope_error);
      }
    }
    main.postDelayed(poll,500);
  }

  private void complete(Job job,NativeTerrain.SourcedPointSlope result)
  {
    if(active!=job) return;
    active=null;
    // Recheck the selection and revision independently of scheduled poll.
    if(started && job.demand().equals(demand) && !job.cancelled().get() &&
        job.demand().revision()==TerrainData.renderRevision() &&
        Objects.equals(job.demand().dataset(),TerrainData.selectedId(app)))
    {
      settled=true;
      show(result);
    }
    refresh();
  }

  private void invalidateResult()
  {
    current=null;
    label.setClickable(false);
    closeDirectionDialog();
  }

  private void showDirectionDialog()
  {
    var value=current;
    if(!started || !resumed || value==null || !value.available() || demand==null) return;
    if(demand.revision()!=TerrainData.renderRevision() ||
        !Objects.equals(demand.dataset(),TerrainData.selectedId(app)))
    { refresh();return; }
    if(directionDialog!=null) return;
    Context context=label.getContext();
    var content=new LinearLayout(context);
    content.setOrientation(LinearLayout.VERTICAL);
    int pad=Math.round(24*context.getResources().getDisplayMetrics().density);
    content.setPadding(pad,pad/2,pad,pad/2);
    var live=new TextView(context);
    live.setText(R.string.es_point_heading_wait);
    content.addView(live,new LinearLayout.LayoutParams(-1,-2));
    var hint=new TextView(context);
    hint.setText(R.string.es_point_heading_hint);
    var hintParams=new LinearLayout.LayoutParams(-1,-2);
    hintParams.bottomMargin=pad;
    content.addView(hint,hintParams);
    var manualTitle=new TextView(context);
    manualTitle.setText(R.string.es_point_direction_manual);
    content.addView(manualTitle,new LinearLayout.LayoutParams(-1,-2));
    var result=new TextView(context);
    content.addView(result,new LinearLayout.LayoutParams(-1,-2));
    var slider=new SeekBar(context);
    slider.setMax(359);
    slider.setContentDescription(context.getString(R.string.es_point_direction_title));
    content.addView(slider,new LinearLayout.LayoutParams(-1,-2));
    int start=Double.isFinite(value.uphillAzimuth())?
        (int)Math.round(value.uphillAzimuth())%360:0;
    java.util.function.IntConsumer display=azimuth->{
      var slope=value.along(azimuth);
      result.setText(context.getString(R.string.es_point_direction_value,azimuth,
          slope.degrees(),slope.percent()));
    };
    slider.setProgress(start);
    display.accept(start);
    slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener()
    {
      @Override public void onProgressChanged(SeekBar bar,int progress,boolean fromUser)
      { display.accept(progress); }
      @Override public void onStartTrackingTouch(SeekBar bar) {}
      @Override public void onStopTrackingTouch(SeekBar bar) {}
    });
    var dialog=new MaterialAlertDialogBuilder(context)
        .setTitle(R.string.es_point_direction_title).setView(content)
        .setPositiveButton(android.R.string.ok,null).create();
    directionDialog=dialog;
    headingValue=live;
    dialog.setOnDismissListener(d->{
      if(directionDialog==dialog)
      {
        directionDialog=null;
        releaseHeading();
      }
    });
    try
    {
      dialog.show();
      headingSubscription=MwmApplication.from(app).getPhoneMeasurements()
          .subscribe(EnumSet.of(Measurement.Quantity.TRUE_HEADING_DEG));
      refreshHeading();
    }
    catch(RuntimeException failure)
    {
      closeDirectionDialog();
    }
  }

  private void releaseHeading()
  {
    main.removeCallbacks(headingPoll);
    headingValue=null;
    if(headingSubscription!=null)
    {
      var subscription=headingSubscription;
      headingSubscription=null;
      subscription.close();
    }
  }

  private void closeDirectionDialog()
  {
    var dialog=directionDialog;
    directionDialog=null;
    releaseHeading();
    if(dialog!=null) dialog.dismiss();
  }

  private void refreshHeading()
  {
    main.removeCallbacks(headingPoll);
    if(!started || !resumed || directionDialog==null || headingValue==null ||
        current==null || demand==null)
    {
      closeDirectionDialog();
      return;
    }
    if(demand.revision()!=TerrainData.renderRevision() ||
        !Objects.equals(demand.dataset(),TerrainData.selectedId(app)))
    {
      invalidateResult();
      refresh();
      return;
    }

    Context context=headingValue.getContext();
    var measurements=MwmApplication.from(app).getPhoneMeasurements();
    long now=SystemClock.elapsedRealtimeNanos();
    String text;
    var quality=measurements.compassQuality(now);
    if(quality==PhoneMeasurements.CompassQuality.LOW ||
        quality==PhoneMeasurements.CompassQuality.UNKNOWN)
      text=context.getString(R.string.es_point_heading_low_quality);
    else
    {
      var sample=measurements.latest(Measurement.Quantity.TRUE_HEADING_DEG);
      // Read clock after obtaining the sample so a just-arrived measurement
      // is never treated as being from the future.
      var live=current.alongHeading(sample,SystemClock.elapsedRealtimeNanos());
      if(live==null || quality==PhoneMeasurements.CompassQuality.UNAVAILABLE)
        text=context.getString(R.string.es_point_heading_wait);
      else
        text=context.getString(R.string.es_point_heading_value,
            (int)Math.round(live.trueAzimuth())%360,live.slope().degrees(),live.slope().percent());
    }
    if(!text.contentEquals(headingValue.getText())) headingValue.setText(text);
    main.postDelayed(headingPoll,100);
  }

  private void show(NativeTerrain.SourcedPointSlope sourced)
  {
    if(sourced==null) { label.setText(R.string.es_point_slope_error);return; }
    var result=sourced.slope();
    Context context=label.getContext();
    switch(result.status())
    {
      case NO_TILE -> label.setText(R.string.es_point_slope_no_tile);
      case NO_DATA -> label.setText(R.string.es_point_slope_no_data);
      case UNSUPPORTED_GEOMETRY -> label.setText(R.string.es_point_slope_unsupported);
      case AVAILABLE ->
      {
        current=result;
        label.setClickable(true);
        if(!Double.isFinite(result.downhillAzimuth()))
          label.setText(R.string.es_point_slope_flat);
        else
          label.setText(context.getString(R.string.es_point_slope_value,result.slopeDegrees(),
              result.slopePercent(),(int)Math.round(result.uphillAzimuth())%360,
              (int)Math.round(result.downhillAzimuth())%360));
        label.append("\n"+context.getString(sourced.usedFallback()?R.string.es_point_slope_dem_fallback:
            R.string.es_point_slope_dem_source,sourced.resolutionMeters()));
      }
    }
  }
}
