// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.widget.placepage;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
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

  PointSlopePresenter(TextView label)
  {
    this.label=Objects.requireNonNull(label);
    app=label.getContext().getApplicationContext();
  }

  void start() { started=true;refresh(); }
  void stop()
  {
    started=false;point=null;demand=null;settled=false;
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
