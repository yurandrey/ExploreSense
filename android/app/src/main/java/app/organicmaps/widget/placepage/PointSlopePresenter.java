// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.widget.placepage;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import app.organicmaps.R;
import app.organicmaps.sdk.terrain.NativeTerrain;
import app.organicmaps.terrain.TerrainData;
import app.organicmaps.terrain.TerrainGeometry;
import java.io.IOException;
import java.util.Objects;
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

  PointSlopePresenter(TextView label)
  {
    this.label=Objects.requireNonNull(label);
    app=label.getContext().getApplicationContext();
    label.setOnClickListener(v->showDirectionDialog());
    label.setClickable(false);
  }

  void start() { started=true;refresh(); }
  void stop()
  {
    started=false;point=null;demand=null;settled=false;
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
          NativeTerrain.PointSlope result=null;
          try
          {
            if(!job.cancelled().get())
              result=TerrainData.pointSlope(app,job.demand().dataset(),job.demand().revision(),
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

  private void complete(Job job,NativeTerrain.PointSlope result)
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
    if(directionDialog!=null)
    {
      directionDialog.dismiss();
      directionDialog=null;
    }
  }

  private void showDirectionDialog()
  {
    var value=current;
    if(!started || value==null || !value.available() || demand==null) return;
    if(demand.revision()!=TerrainData.renderRevision() ||
        !Objects.equals(demand.dataset(),TerrainData.selectedId(app)))
    { refresh();return; }
    if(directionDialog!=null) return;
    Context context=label.getContext();
    var content=new LinearLayout(context);
    content.setOrientation(LinearLayout.VERTICAL);
    int pad=Math.round(24*context.getResources().getDisplayMetrics().density);
    content.setPadding(pad,pad/2,pad,pad/2);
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
    dialog.setOnDismissListener(d->{if(directionDialog==dialog) directionDialog=null;});
    dialog.show();
  }

  private void show(NativeTerrain.PointSlope result)
  {
    if(result==null) { label.setText(R.string.es_point_slope_error);return; }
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
      }
    }
  }
}
