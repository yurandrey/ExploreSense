// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.terrain.NativeTerrain;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Single app main-thread owner. The storage worker never touches Drape
 * or a live Activity. At most one physical DEM request is queued/running
 * across pause/resume and Activity recreation. No automatic download. */
public final class TerrainRasterController
{
  private static final Handler MAIN=new Handler(Looper.getMainLooper());
  private static final long POLL_MS=250;
  private static final String PREFS="exploresense_raster_layer",LAYER="layer",OPACITY="opacity";
  public enum Lighting { FIXED, CURRENT_SUN, SELECTED_SUN }
  public static Lighting lighting(Context context)
  {
    try
    {
      return Lighting.valueOf(context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
          .getString("lighting",Lighting.FIXED.name()));
    }
    catch(IllegalArgumentException failure) { return Lighting.FIXED; }
  }
  public static long selectedSunTime(Context context)
  {
    long value=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        .getLong("solar_utc",System.currentTimeMillis());
    return NativeTerrain.validSolarTime(value)?value:System.currentTimeMillis();
  }
  public static boolean usesLighting(NativeTerrain.RasterLayer layer)
  {
    return layer==NativeTerrain.RasterLayer.HILLSHADE ||
        layer==NativeTerrain.RasterLayer.SHADED_SLOPE || layer==NativeTerrain.RasterLayer.SHADED_ASPECT;
  }
  private static long lightingTime(Context context,NativeTerrain.RasterLayer layer)
  {
    if(!usesLighting(layer)) return NativeTerrain.FIXED_MAP_LIGHTING;
    return switch(lighting(context))
    {
      case FIXED -> NativeTerrain.FIXED_MAP_LIGHTING;
      // A shared time bucket, not per-tile wall-clock sampling.
      case CURRENT_SUN -> Math.floorDiv(System.currentTimeMillis(),300_000L)*300_000L;
      case SELECTED_SUN -> selectedSunTime(context);
    };
  }
  private static Object owner;
  private static Context app;
  private static boolean ready;
  private static Request active;
  private record Request(long ticket,AtomicBoolean cancelled) {}
  private record Demand(String id,long revision,NativeTerrain.RasterLayer layer) {}
  private static final Runnable POLL=TerrainRasterController::tick;
  private TerrainRasterController() {}

  private static void requireMain()
  {
    if(Looper.myLooper()!=Looper.getMainLooper()) throw new IllegalStateException("Terrain UI owner");
  }
  public static NativeTerrain.RasterLayer layer(Context context)
  {
    String value=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getString(LAYER,"");
    try { return NativeTerrain.RasterLayer.valueOf(value); }
    catch(IllegalArgumentException failure) { return null; }
  }
  public static int opacityPercent(Context context)
  {
    int value=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getInt(OPACITY,45);
    return value>=10 && value<=100?value:45;
  }
  public static void setLayer(Context context,NativeTerrain.RasterLayer layer)
  {
    configure(context,layer,opacityPercent(context));
  }
  public static void configure(Context context,NativeTerrain.RasterLayer layer,int opacity)
  {
    configure(context,layer,opacity,lighting(context),selectedSunTime(context));
  }
  public static void configure(Context context,NativeTerrain.RasterLayer layer,int opacity,
      Lighting lighting,long selectedUtcMs)
  {
    requireMain();
    if(opacity<10 || opacity>100 || lighting==null || !NativeTerrain.validSolarTime(selectedUtcMs))
      throw new IllegalArgumentException("Terrain display settings");
    context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit()
        .putString(LAYER,layer==null?"":layer.name()).putInt(OPACITY,opacity)
        .putString("lighting",lighting.name()).putLong("solar_utc",selectedUtcMs).apply();
    if(owner!=null) tick();
  }
  public static void resume(Object token,Context context,boolean rendering)
  {
    requireMain();
    if(owner!=token) clear();
    owner=token;app=context.getApplicationContext();ready=rendering;
    tick();
  }
  public static void renderingReady(Object token)
  {
    requireMain();
    if(owner==token)
    {
      clear();ready=true;tick();
    }
  }
  public static void pause(Object token)
  {
    requireMain();
    if(owner!=token) return;
    owner=null;ready=false;
    MAIN.removeCallbacks(POLL);
    clear();app=null;
  }
  private static void clear()
  {
    if(active!=null) active.cancelled().set(true);
    Framework.nativeTerrainUpdate(0,2,0,NativeTerrain.FIXED_MAP_LIGHTING);
  }
  private static Demand update()
  {
    var layer=owner!=null && ready && Map.isEngineCreated()?layer(app):null;
    long rev=layer==null?0:TerrainData.renderRevision();
    String id=rev!=0 && (rev&1)==0?TerrainData.selectedId(app):null;
    if(id==null || rev!=TerrainData.renderRevision()) rev=0;
    long utc=rev==0?NativeTerrain.FIXED_MAP_LIGHTING:lightingTime(app,layer);
    if(utc!=NativeTerrain.FIXED_MAP_LIGHTING && !NativeTerrain.validSolarTime(utc))
    { rev=0;utc=NativeTerrain.FIXED_MAP_LIGHTING; }
    Framework.nativeTerrainUpdate(rev,layer==null?2:layer.code(),rev==0?0:opacityPercent(app)/100f,utc);
    if(active!=null && !Framework.nativeTerrainWants(active.ticket()))
      active.cancelled().set(true);
    return new Demand(id,rev,layer);
  }

  private static void tick()
  {
    requireMain();
    MAIN.removeCallbacks(POLL);
    if(owner==null) return;
    var demand=update();
    if(demand.layer()==null) return;
    if(demand.revision()!=0 && active==null)
    {
      long[] job=Framework.nativeTerrainNext();
      if(job!=null)
      {
        var request=new Request(job[0],new AtomicBoolean());
        active=request;
        var context=app;
        try
        {
          var raster=new NativeTerrain.RasterRequest((int)job[1],(int)job[2],(int)job[3],(int)job[4],315,45,job[5]);
          TerrainData.execute(()->{
            int[] pixels=null;
            try
            {
              if(!request.cancelled().get())
                pixels=TerrainData.renderTile(context,demand.id(),demand.revision(),raster,
                    demand.layer(),request.cancelled()::get).copyArgb();
            }
            catch(IOException | RuntimeException failure)
            {
              if(!request.cancelled().get())
                android.util.Log.w("TerrainRaster","Terrain tile unavailable: "+failure.getClass().getSimpleName());
            }
            finally
            {
              final int[] result=pixels;
              MAIN.post(()->complete(request,result));
            }
          });
        }
        catch(RuntimeException failure)
        {
          Framework.nativeTerrainComplete(request.ticket(),null);
          active=null;
          android.util.Log.w("TerrainRaster","Cannot queue terrain tile",failure);
        }
      }
    }
    MAIN.postDelayed(POLL,POLL_MS);
  }
  private static void complete(Request request,int[] result)
  {
    requireMain();
    if(active!=request) return;
    // Reconcile current viewport and content before publishing a late
    // worker result, even if the regular poll has not fired yet.
    update();
    Framework.nativeTerrainComplete(request.ticket(),request.cancelled().get()?null:result);
    active=null;
    if(owner!=null) tick();
  }
}
