package app.organicmaps.routing;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.terrain.RouteTerrainProfile;
import app.organicmaps.terrain.MwmRouteProfile;
import app.organicmaps.terrain.TerrainData;
import app.organicmaps.terrain.TerrainGeometry;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import app.organicmaps.widget.placepage.ElevationProfileViewRenderer;
import java.util.List;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** Calculate selected offline DSM and reuse the original chart.
 * No track is created and no route altitude is modified. */
public final class RouteElevationDialog
{
  private RouteElevationDialog() {}

  static boolean eligible()
  {
    RoutingController controller=RoutingController.get();
    return controller.isPlanning() && controller.isBuilt() && !controller.isPreviewingTurn() &&
        !controller.isRulerRouterType() && !controller.isVehicleRouterType() && !controller.isTransitType();
  }

  public static void show(Activity activity)
  {
    if(!eligible() || activity.isFinishing() || activity.isDestroyed()) return;
    long id=Framework.nativeGetRouteTerrainId();
    final List<TerrainGeometry.Point> vertices;
    try
    {
      if(id==0) throw new IllegalArgumentException("No route");
      vertices=RouteTerrainProfile.geometry(Framework.nativeGetRouteTerrainGeometry());
    }
    catch(IllegalArgumentException ex) { unavailable(activity);return; }
    var context=activity.getApplicationContext();
    String selected=TerrainData.selectedId(context);
    long revision=TerrainData.renderRevision();
    var stop=new AtomicBoolean();
    var main=new Handler(Looper.getMainLooper());
    var panel=new LinearLayout(activity);
    panel.setOrientation(LinearLayout.VERTICAL);
    var status=new TextView(activity);
    int pad=Math.round(16*activity.getResources().getDisplayMetrics().density);
    status.setPadding(pad,pad,pad,pad);
    status.setText(R.string.es_ui_route_dem_working);
    panel.addView(status);
    var dialog=new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_profile_title)
        .setView(panel).setPositiveButton(android.R.string.ok,null).create();
    var renderer=new ElevationProfileViewRenderer[1];
    dialog.setOnDismissListener(ignored->{
      stop.set(true);
      if(renderer[0]!=null) renderer[0].clear();
    });
    dialog.show();
    // Corridor acquisition remains useful even when the profile is complete,
    // unavailable, or too long for the high-resolution sampling limit.
    var download=new com.google.android.material.button.MaterialButton(activity);
    download.setText(R.string.es_ui_route_dem_download);
    panel.addView(download);
    download.setOnClickListener(v->{
      if(!valid(activity,dialog,id,selected,stop)) return;
      dialog.dismiss();
      RouteTerrainDownloadDialog.show(activity,id,selected,vertices);
    });

    TerrainData.execute(()->{
      try
      {
        if(stop.get()) return;
        var result=TerrainData.routeProfile(context,selected,vertices,stop::get);
        main.post(()->{
          if(!valid(activity,dialog,id,selected,stop)) return;
          if(revision!=TerrainData.renderRevision() || (revision&1)!=0)
          {
            status.setText(R.string.es_ui_route_dem_changed);return;
          }
          if(result.permitsMwmFallback())
          {
            status.setText(result.state()==RouteTerrainProfile.State.NO_SELECTION?
                R.string.es_ui_route_dem_no_selection:R.string.es_ui_route_dem_absent);
            readMwm(activity,dialog,id,selected,vertices,stop,main,panel,status,renderer);
            return;
          }
          switch(result.state())
          {
            case NO_SELECTION,ABSENT -> throw new IllegalStateException("Missing fallback dispatch");
            case ALL_MISSING -> status.setText(R.string.es_ui_route_dem_error);
            case INCOMPLETE -> {
              var p=result.profile();
              var s=p.statistics();
              status.setText(activity.getString(R.string.es_ui_route_dem_source,
                  p.source().dataset(),p.source().release(),p.requestedMaxStepMeters())+"\n"+
                  activity.getString(R.string.es_ui_route_dem_incomplete,s.availableSamples(),s.totalSamples()));
              appendSourceDetails(activity,status,p);
              var runs=RouteTerrainProfile.knownRuns(p);
              if(runs.size()>RouteTerrainProfile.MAX_DRAWABLE_RUNS)
                status.append("\n"+activity.getString(R.string.es_ui_route_dem_fragmented));
              else if(!runs.isEmpty())
              {
                View content=LayoutInflater.from(activity).inflate(R.layout.elevation_profile_bottom_sheet,panel,false);
                renderer[0]=new ElevationProfileViewRenderer();
                renderer[0].initialize(content);
                renderer[0].renderTerrainPartial(p,runs);
                panel.addView(content);
              }
            }
            case COMPLETE -> {
              var p=result.profile();
              status.setText(activity.getString(R.string.es_ui_route_dem_source,
                  p.source().dataset(),p.source().release(),p.requestedMaxStepMeters()));
              View content=LayoutInflater.from(activity).inflate(R.layout.elevation_profile_bottom_sheet,panel,false);
              renderer[0]=new ElevationProfileViewRenderer();
              renderer[0].initialize(content);
              appendSourceDetails(activity,status,p);
              if(p.fallbackSource()!=null)
                renderer[0].renderTerrainPartial(p,RouteTerrainProfile.knownRuns(p));
              else renderer[0].renderRoute(result.chart());
              panel.addView(content);
            }
          }
        });
      }
      catch(Exception ex)
      {
        android.util.Log.w("RouteElevation","DEM route profile failed",ex);
        main.post(()->{
          if(valid(activity,dialog,id,selected,stop))
            status.setText(R.string.es_ui_route_dem_error);
        });
      }
    });
  }

  private static void appendSourceDetails(Activity activity,TextView status,
      app.organicmaps.terrain.TerrainProfile.Result profile)
  {
    var s=profile.statistics();
    if(profile.fallbackSource()!=null)
      status.append("\n"+activity.getString(R.string.es_route_dem_pair_sources,
          s.availableSamples()-s.fallbackSamples(),s.fallbackSamples()));
    if(s.sourceTransitions()>0)
      status.append("\n"+activity.getString(R.string.es_route_dem_transitions,
          s.sourceTransitions(),100*s.sampledKnownDistanceMeters()/s.distanceMeters()));
    else if(!s.complete())
      status.append("\n"+activity.getString(R.string.es_route_dem_partial_stats,
          100*s.sampledKnownDistanceMeters()/s.distanceMeters()));
  }

  /** Only called on GUI after DEM explicitly permitted fallback. Snapshot
   * route references here, read immutable request on the terrain worker. */
  private static void readMwm(Activity activity,androidx.appcompat.app.AlertDialog dialog,long id,
      String selected,List<TerrainGeometry.Point> vertices,AtomicBoolean stop,Handler main,
      LinearLayout panel,TextView status,
      ElevationProfileViewRenderer[] renderer)
  {
    if(!valid(activity,dialog,id,selected,stop)) return;
    Object[] snapshot=Framework.nativeGetMwmRouteSnapshot();
    if(snapshot==null || snapshot.length!=3 ||
        !(snapshot[0] instanceof String[] names) ||
        !(snapshot[1] instanceof long[] refs) ||
        !(snapshot[2] instanceof double[] edges))
    {
      status.append("\n"+activity.getString(R.string.es_ui_route_mwm_unavailable));
      return;
    }
    status.append("\n"+activity.getString(R.string.es_ui_route_mwm_working));
    TerrainData.execute(()->{
      try
      {
        if(stop.get()) return;
        double[] samples=Framework.nativeReadMwmRouteProfile(names,refs,edges,stop);
        if(stop.get()) return;
        var profile=new MwmRouteProfile(samples);
        // A download queued between DEM evaluation and MWM reading may
        // change the same selected dataset. Reconfirm absence before delivery.
        if(selected!=null && !TerrainData.routeProfile(activity.getApplicationContext(),
            selected,vertices,stop::get).permitsMwmFallback())
        {
          main.post(()->{
            if(valid(activity,dialog,id,selected,stop))
              status.setText(R.string.es_ui_route_dem_changed);
          });
          return;
        }
        main.post(()->{
          if(!valid(activity,dialog,id,selected,stop)) return;
          // Route ID alone does not detect map replacement. Recheck the
          // bounded wire snapshot before showing results from the worker.
          if(!Arrays.deepEquals(snapshot,Framework.nativeGetMwmRouteSnapshot()))
          {
            status.setText(R.string.es_ui_route_mwm_changed);
            return;
          }
          if(profile.knownEdges==0)
          {
            status.setText(R.string.es_ui_route_mwm_unavailable);
            return;
          }
          status.setText(activity.getString(R.string.es_ui_route_mwm_source,
              100.0*profile.knownDistanceMeters/profile.distanceMeters,profile.discontinuities));
          if(profile.runs.size()>RouteTerrainProfile.MAX_DRAWABLE_RUNS)
          {
            status.append("\n"+activity.getString(R.string.es_ui_route_dem_fragmented));
            return;
          }
          View content=LayoutInflater.from(activity).inflate(R.layout.elevation_profile_bottom_sheet,panel,false);
          renderer[0]=new ElevationProfileViewRenderer();
          renderer[0].initialize(content);
          renderer[0].renderMwmRoute(profile);
          panel.addView(content);
        });
      }
      catch(Exception ex)
      {
        android.util.Log.w("RouteElevation","MWM route profile failed",ex);
        main.post(()->{
          if(valid(activity,dialog,id,selected,stop))
            status.setText(R.string.es_ui_route_mwm_unavailable);
        });
      }
    });
  }

  private static boolean valid(Activity activity,androidx.appcompat.app.AlertDialog dialog,long id,
      String selected,AtomicBoolean stop)
  {
    if(stop.get() || !dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return false;
    if(!eligible() || Framework.nativeGetRouteTerrainId()!=id ||
        !Objects.equals(selected,TerrainData.selectedId(activity.getApplicationContext())))
    {
      dialog.dismiss();
      return false;
    }
    return true;
  }

  private static void unavailable(Activity activity)
  {
    new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_profile_title)
        .setMessage(R.string.es_profile_unavailable).setPositiveButton(android.R.string.ok,null).show();
  }
}
