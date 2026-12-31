// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.widget.placepage;

import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.FragmentActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import app.organicmaps.R;
import app.organicmaps.sdk.terrain.NativeTerrain;
import app.organicmaps.terrain.*;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** A selected coordinate is an explicit simulation observer, not a live
 * position subscription. The dialog owns the calculation until publication. */
final class PointViewshedPresenter
{
  private final View button;
  private final FragmentActivity activity;
  private final Handler main=new Handler(Looper.getMainLooper());
  private TerrainGeometry.Point point;
  private AlertDialog dialog;
  private boolean resumed;
  private Job active;
  private record Job(long request,long revision,String dataset,AtomicBoolean cancelled) {}
  private record Preview(NativeTerrain.ViewshedGrid grid,String description) {}

  PointViewshedPresenter(View button,FragmentActivity activity)
  {
    this.button=button;this.activity=activity;
    button.setOnClickListener(v->show());
  }
  void resume() { resumed=true; }
  void pause() { resumed=false;close(); }
  void setPoint(TerrainGeometry.Point next)
  {
    if(!Objects.equals(point,next)) close();
    point=next;button.setVisibility(point==null?View.GONE:View.VISIBLE);
  }
  private void close()
  {
    if(dialog!=null) dialog.dismiss();
  }
  private EditText field(LinearLayout content,int title,String initial,boolean signed)
  {
    var label=new TextView(activity);label.setText(title);content.addView(label);
    var edit=new EditText(activity);
    edit.setSingleLine(true);
    edit.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL |
        (signed?InputType.TYPE_NUMBER_FLAG_SIGNED:0));
    edit.setContentDescription(label.getText());edit.setText(initial);
    content.addView(edit,new LinearLayout.LayoutParams(-1,-2));return edit;
  }
  private static double number(EditText field)
  { return Double.parseDouble(field.getText().toString().trim().replace(',','.')); }

  private void show()
  {
    if(!resumed || point==null || dialog!=null || active!=null) return;
    var origin=point;
    var content=new LinearLayout(activity);content.setOrientation(LinearLayout.VERTICAL);
    int pad=Math.round(24*activity.getResources().getDisplayMetrics().density);
    content.setPadding(pad,pad/2,pad,pad/2);
    var coordinate=new TextView(activity);
    coordinate.setText(activity.getString(R.string.es_viewshed_coordinate,origin.latitude(),origin.longitude()));
    content.addView(coordinate);
    var radius=field(content,R.string.es_viewshed_radius,"5",false);
    var height=field(content,R.string.es_viewshed_observer_height,"",true);
    height.setHint(R.string.es_viewshed_auto_height);
    var target=field(content,R.string.es_viewshed_target_height,"0",false);
    var detailLabel=new TextView(activity);detailLabel.setText(R.string.es_viewshed_bearings);
    content.addView(detailLabel);
    var detail=new Spinner(activity);
    var choices=new ArrayAdapter<String>(activity,android.R.layout.simple_spinner_item,
        new String[]{"180","360","720"});
    choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    detail.setAdapter(choices);detail.setSelection(1);content.addView(detail);
    var info=new TextView(activity);info.setText(R.string.es_viewshed_note);content.addView(info);
    var scroll=new ScrollView(activity);scroll.addView(content);
    var opened=new MaterialAlertDialogBuilder(activity).setTitle(R.string.es_viewshed_title).setView(scroll)
        .setPositiveButton(R.string.es_viewshed_calculate,null)
        .setNegativeButton(android.R.string.cancel,null).create();
    dialog=opened;
    var preview=new Preview[1];
    var request=new long[1];
    opened.setOnDismissListener(d->{
      if(dialog!=opened) return;
      dialog=null;
      if(active!=null) active.cancelled().set(true);
      TerrainViewshedController.cancel(activity,request[0]);
    });
    opened.show();
    var action=opened.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
    action.setOnClickListener(v->{
      if(preview[0]!=null)
      {
        if(TerrainViewshedController.publish(activity,request[0],preview[0].grid(),45,preview[0].description()))
        { opened.dismiss();return; }
        preview[0]=null;info.setText(R.string.es_viewshed_stale);
        action.setText(R.string.es_viewshed_calculate);
        radius.setEnabled(true);height.setEnabled(true);target.setEnabled(true);detail.setEnabled(true);
        return;
      }
      if(active!=null) return;
      final TerrainViewshed.Settings settings;
      final HeightReference.Height actual;
      final double targetOffset;
      try
      {
        double km=number(radius);
        if(!(km>=.1 && km<=50)) throw new IllegalArgumentException("Radius");
        int bearings=new int[]{180,360,720}[detail.getSelectedItemPosition()];
        double meters=km*1000;
        settings=new TerrainViewshed.Settings(meters,bearings,Math.min(512,(int)Math.ceil(meters/80)),1);
        String manual=height.getText().toString().trim();
        if(manual.isEmpty()) actual=null;
        else
        {
          double entered=number(height);
          if(!(entered>=-1000 && entered<=12106.8)) throw new IllegalArgumentException("Height");
          actual=new HeightReference.Height(entered,TerrainGrid.Datum.EGM2008);
        }
        targetOffset=number(target);
        if(!(targetOffset>=0 && targetOffset<=100)) throw new IllegalArgumentException("Target");
      }
      catch(IllegalArgumentException failure)
      { info.setText(R.string.es_viewshed_invalid);return; }
      var app=activity.getApplicationContext();
      String dataset=TerrainData.selectedId(app);
      long rev=TerrainData.renderRevision();
      if(dataset==null) { info.setText(R.string.es_raster_layer_select_dem);return; }
      request[0]=TerrainViewshedController.begin(activity,rev);
      if(request[0]==0) { info.setText(R.string.es_viewshed_stale);return; }
      var job=new Job(request[0],rev,dataset,new AtomicBoolean());active=job;
      action.setEnabled(false);radius.setEnabled(false);height.setEnabled(false);
      target.setEnabled(false);detail.setEnabled(false);
      info.setText(R.string.es_viewshed_calculating);
      try
      {
        TerrainData.execute(()->{
          TerrainObserverTools.Result<TerrainViewshed.Result> result=null;
          NativeTerrain.ViewshedGrid grid=null;
          try
          {
            result=TerrainData.viewshed(app,job.dataset(),job.revision(),origin,actual,targetOffset,settings,
                ()->job.cancelled().get() || !TerrainViewshedController.isCurrentRequest(job.request()));
            if(!job.cancelled().get()) grid=result.calculation().mapGrid();
          }
          catch(IOException | RuntimeException failure) { /* Report unavailable, not hidden. */ }
          finally
          {
            var computed=result;var projected=grid;
            main.post(()->{
              if(active==job) active=null;
              if(dialog!=opened || !resumed || job.cancelled().get()) return;
              action.setEnabled(true);
              if(computed==null || projected==null || !TerrainViewshedController.isCurrentRequest(job.request()) ||
                  job.revision()!=TerrainData.renderRevision() ||
                  !Objects.equals(job.dataset(),TerrainData.selectedId(app)))
              {
                info.setText(R.string.es_viewshed_error);
                radius.setEnabled(true);height.setEnabled(true);target.setEnabled(true);detail.setEnabled(true);
                TerrainViewshedController.cancel(activity,job.request());return;
              }
              var calculation=computed.calculation();
              int total=settings.bearings()*settings.rings();
              String observer=computed.observer().map(o->activity.getString(
                  o.raised()?R.string.es_viewshed_raised:R.string.es_viewshed_effective,o.effectiveMeters()))
                  .orElse(activity.getString(R.string.es_viewshed_no_observer));
              String description=activity.getString(R.string.es_viewshed_summary,
                  computed.source().dataset(),computed.source().release(),settings.radiusMeters()/1000,
                  settings.radialSpacingMeters(),settings.angularSpacingDegrees(),observer,
                  100.0*calculation.count(TerrainVisibility.Status.VISIBLE)/total,
                  100.0*calculation.count(TerrainVisibility.Status.BLOCKED)/total,
                  100.0*calculation.count(TerrainVisibility.Status.UNKNOWN)/total);
              preview[0]=new Preview(projected,description);
              info.setText(description);action.setText(R.string.es_viewshed_show);
            });
          }
        });
      }
      catch(RuntimeException failure)
      {
        active=null;action.setEnabled(true);radius.setEnabled(true);height.setEnabled(true);
        target.setEnabled(true);detail.setEnabled(true);info.setText(R.string.es_viewshed_error);
        TerrainViewshedController.cancel(activity,job.request());
      }
    });
  }
}
