// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.routing;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import androidx.appcompat.app.AlertDialog;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.terrain.RouteTerrainDownload;
import app.organicmaps.terrain.TerrainData;
import app.organicmaps.terrain.TerrainDownload;
import app.organicmaps.terrain.TerrainGeometry;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** Explicit reviewed download for the immutable route snapshot. No automatic
 * download, source switch, background service or route modification. */
final class RouteTerrainDownloadDialog
{
  private static final long MIB=1024L*1024;
  private RouteTerrainDownloadDialog() {}

  static void show(Activity activity,long id,String selected,List<TerrainGeometry.Point> vertices)
  {
    if(!current(activity,id,selected)) return;
    String[] modes={activity.getString(R.string.es_ui_route_dem_profile_only),
        activity.getString(R.string.es_ui_route_dem_corridor)};
    new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_ui_route_dem_download)
        .setItems(modes,(dialog,index)->{
          if(!current(activity,id,selected)) return;
          if(index==0) chooseSource(activity,id,selected,vertices,0);
          else chooseRadius(activity,id,selected,vertices);
        }).setNegativeButton(android.R.string.cancel,null).show();
  }

  private static void chooseRadius(Activity activity,long id,String selected,List<TerrainGeometry.Point> vertices)
  {
    if(!current(activity,id,selected)) return;
    var panel=new LinearLayout(activity);
    panel.setOrientation(LinearLayout.VERTICAL);
    int padding=Math.round(24*activity.getResources().getDisplayMetrics().density);
    panel.setPadding(padding,0,padding,0);
    var radius=new EditText(activity);
    radius.setSingleLine(true);
    radius.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
    radius.setHint(R.string.es_ui_route_dem_radius_hint);
    // Match the astronomy tool’s default search radius; user may enlarge it.
    radius.setText("20");
    radius.setSelectAllOnFocus(true);
    panel.addView(radius);
    var dialog=new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_ui_route_dem_radius)
        .setMessage(R.string.es_ui_route_dem_radius_help).setView(panel)
        .setPositiveButton(android.R.string.ok,null)
        .setNegativeButton(android.R.string.cancel,null).create();
    dialog.show();
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
      if(!current(activity,id,selected)) { dialog.dismiss();return; }
      double km;
      try
      {
        km=Double.parseDouble(radius.getText().toString().trim().replace(',','.'));
        if(!(km>=0.1 && km<=500)) throw new NumberFormatException();
      }
      catch(NumberFormatException e)
      {
        radius.setError(activity.getString(R.string.es_ui_route_dem_radius_error));
        return;
      }
      dialog.dismiss();
      chooseSource(activity,id,selected,vertices,Math.ceil(km*1000));
    });
  }

  private static void chooseSource(Activity activity,long id,String selected,List<TerrainGeometry.Point> vertices,
      double radiusMeters)
  {
    if(!current(activity,id,selected)) return;
    if(selected!=null)
    {
      var provider=RouteTerrainDownload.providerForSelection(selected);
      if(provider==null)
      {
        new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_ui_route_dem_download)
            .setMessage(R.string.es_ui_route_dem_manual_source)
            .setPositiveButton(android.R.string.ok,null).show();
        return;
      }
      review(activity,id,selected,vertices,provider,radiusMeters);
      return;
    }
    String[] options={activity.getString(R.string.es_ui_dem_resolution_30),
        activity.getString(R.string.es_ui_dem_resolution_90)};
    new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_ui_route_dem_choose)
        .setItems(options,(dialog,index)->{
          if(current(activity,id,selected))
            review(activity,id,selected,vertices,index==0?TerrainDownload.Provider.GLO30:
                TerrainDownload.Provider.GLO90,radiusMeters);
        }).setNegativeButton(android.R.string.cancel,null).show();
  }

  private static boolean current(Activity activity,long id,String selected)
  {
    return !activity.isFinishing() && !activity.isDestroyed() &&
        RouteElevationDialog.eligible() && Framework.nativeGetRouteTerrainId()==id &&
        Objects.equals(selected,TerrainData.selectedId(activity.getApplicationContext()));
  }

  private static boolean active(Activity activity,AlertDialog dialog,long id,String selected,AtomicBoolean stop)
  {
    if(stop.get() || !dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return false;
    if(!current(activity,id,selected)) { dialog.dismiss();return false; }
    return true;
  }

  private static void review(Activity activity,long id,String selected,List<TerrainGeometry.Point> vertices,
      TerrainDownload.Provider provider,double radiusMeters)
  {
    if(!current(activity,id,selected)) return;
    Context context=activity.getApplicationContext();
    var stop=new AtomicBoolean();
    var main=new Handler(Looper.getMainLooper());
    var dialog=new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_ui_route_dem_download)
        .setMessage(R.string.es_ui_route_dem_plan_working)
        .setPositiveButton(R.string.es_ui_dem_download,null)
        .setNegativeButton(android.R.string.cancel,null).create();
    dialog.setOnDismissListener(ignored->stop.set(true));
    dialog.show();
    var action=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
    action.setEnabled(false);
    TerrainData.execute(()->{
      try
      {
        if(stop.get()) return;
        var request=TerrainData.prepareRouteDownload(context,selected,provider,vertices,radiusMeters,stop::get);
        main.post(()->{
          if(!active(activity,dialog,id,selected,stop)) return;
          var plan=request.coverage();
          String details=activity.getString(R.string.es_ui_route_dem_plan_counts,
              provider.name(),plan.primary().size(),request.missingCount(),
              (plan.missingRecordBytes()+MIB-1)/MIB,plan.remainingBudget()/MIB);
          if(radiusMeters>0)
            details=activity.getString(R.string.es_ui_route_dem_corridor_counts,
                provider.name(),radiusMeters/1000,plan.primary().size(),plan.halo().size(),
                request.missingCount(),(plan.missingRecordBytes()+MIB-1)/MIB,plan.remainingBudget()/MIB)
                +"\n"+activity.getString(R.string.es_ui_route_dem_corridor_notice);
          dialog.setMessage(details+"\n\n"+activity.getString(R.string.es_ui_dem_download_notice));
          if(request.missingCount()==0)
          {
            dialog.setMessage(details+"\n\n"+activity.getString(R.string.es_ui_dem_already)+
                "\n"+activity.getString(R.string.es_ui_route_dem_existing_voids));
            finishAction(activity,dialog,id,selected,provider,context,main,stop);
            return;
          }
          if(!request.allowed())
          {
            dialog.setMessage(details+"\n\n"+activity.getString(R.string.es_ui_dem_plan_blocked));
            return;
          }
          action.setEnabled(true);
          action.setOnClickListener(v->{
            if(!active(activity,dialog,id,selected,stop)) return;
            action.setEnabled(false);
            transfer(activity,dialog,id,selected,vertices,radiusMeters,request,context,main,stop);
          });
        });
      }
      catch(Exception e)
      {
        android.util.Log.w("RouteTerrainDownload","Route review failed",e);
        main.post(()->{
          if(active(activity,dialog,id,selected,stop))
            dialog.setMessage(activity.getString(R.string.es_ui_route_dem_plan_error));
        });
      }
    });
  }

  private static void transfer(Activity activity,AlertDialog dialog,long id,String selected,
      List<TerrainGeometry.Point> vertices,double radiusMeters,TerrainDownload.Review request,Context context,
      Handler main,AtomicBoolean stop)
  {
    dialog.setMessage(activity.getString(R.string.es_ui_dem_progress,0,request.missingCount(),""));
    TerrainData.execute(()->{
      try
      {
        if(stop.get()) return;
        var result=TerrainData.downloadRoute(context,selected,vertices,radiusMeters,request,(done,total,key)->
            main.post(()->{
              if(active(activity,dialog,id,selected,stop))
                dialog.setMessage(activity.getString(R.string.es_ui_dem_progress,done,total,key.fileName()));
            }),stop::get);
        main.post(()->{
          if(!active(activity,dialog,id,selected,stop)) return;
          String message=activity.getString(R.string.es_ui_dem_download_result,
              result.imported(),result.alreadyPresent(),result.unavailable().size());
          if(!result.unavailable().isEmpty())
          {
            var names=new StringBuilder();
            for(var key:result.unavailable())
            {
              if(names.length()>0) names.append(' ');
              names.append(key.fileName().replace(".hgt",""));
            }
            message+="\n\n"+activity.getString(R.string.es_ui_dem_unavailable_help)+"\n"+names;
          }
          dialog.setMessage(message);
          if(request.existing() || result.imported()>0 || result.alreadyPresent()>0)
            finishAction(activity,dialog,id,selected,request.provider(),context,main,stop);
        });
      }
      catch(Exception e)
      {
        android.util.Log.w("RouteTerrainDownload","Route transfer failed",e);
        main.post(()->{
          if(active(activity,dialog,id,selected,stop))
            dialog.setMessage(activity.getString(R.string.es_ui_route_dem_transfer_error));
        });
      }
    });
  }

  /** Reopen after download or existing coverage. An initially unselected
   * dataset is activated only by a separate explicitly labelled button. */
  private static void finishAction(Activity activity,AlertDialog dialog,long id,String selected,
      TerrainDownload.Provider provider,Context context,Handler main,AtomicBoolean stop)
  {
    var action=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
    action.setText(selected==null?R.string.es_ui_dem_select:R.string.es_ui_route_dem_recalculate);
    action.setEnabled(true);
    action.setOnClickListener(v->{
      if(!active(activity,dialog,id,selected,stop)) return;
      if(selected!=null)
      {
        dialog.dismiss();
        RouteElevationDialog.show(activity);
        return;
      }
      action.setEnabled(false);
      TerrainData.execute(()->{
        try
        {
          if(stop.get()) return;
          TerrainData.selectRouteSource(context,selected,provider);
          main.post(()->{
            if(stop.get() || !dialog.isShowing()) return;
            dialog.dismiss();
            if(current(activity,id,provider.id())) RouteElevationDialog.show(activity);
          });
        }
        catch(Exception e)
        {
          android.util.Log.w("RouteTerrainDownload","Route selection failed",e);
          main.post(()->{
            if(active(activity,dialog,id,selected,stop))
              dialog.setMessage(activity.getString(R.string.es_ui_route_dem_plan_error));
          });
        }
      });
    });
  }
}
