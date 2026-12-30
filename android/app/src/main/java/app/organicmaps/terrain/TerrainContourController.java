// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import android.content.Context;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.Looper;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Map;
import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** Provisional Android owner of the common vector contour pipeline.
 * Independent of raster settings; one job across activity recreation.
 * All storage operations use TerrainData's serial worker. */
public final class TerrainContourController
{
  private static final Handler MAIN=new Handler(Looper.getMainLooper());
  private static final String PREFS="exploresense_contour_layer";
  private static final Runnable POLL=TerrainContourController::tick;
  private static Object owner;
  private static Context app;
  private static boolean ready,settled;
  private static Demand demand;
  private static Job active;
  private record Demand(String id,long revision,int[] keys,int interval,boolean hachures,boolean dark)
  {
    boolean same(Demand other)
    {
      return other!=null && revision==other.revision && Objects.equals(id,other.id) &&
          interval==other.interval && hachures==other.hachures && dark==other.dark &&
          Arrays.equals(keys,other.keys);
    }
  }
  private record Job(Demand demand,AtomicBoolean cancelled) {}
  private TerrainContourController() {}

  public static boolean enabled(Context context)
  { return context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getBoolean("enabled",false); }
  public static int interval(Context context)
  {
    int value=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getInt("interval",0);
    return validInterval(value)?value:0;
  }
  private static boolean validInterval(int value)
  { return value==0 || value==5 || value==10 || value==20 || value==25 || value==50 || value==100 || value==200; }
  public static boolean hachures(Context context)
  { return context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getBoolean("hachures",true); }
  public static void configure(Context context,boolean enabled,int interval,boolean hachures)
  {
    if(!validInterval(interval)) throw new IllegalArgumentException("Contour interval");
    context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().putBoolean("enabled",enabled)
        .putInt("interval",interval).putBoolean("hachures",hachures).apply();
    if(enabled && Map.isEngineCreated() && Framework.nativeIsIsolinesLayerEnabled())
      Framework.nativeSetIsolinesLayerEnabled(false);
    if(owner!=null) tick();
  }
  public static void resume(Object token,Context context,boolean rendering)
  {
    if(owner!=token) clear();
    owner=token;app=context.getApplicationContext();ready=rendering;tick();
  }
  public static void renderingReady(Object token)
  { if(owner==token) { clear();ready=true;tick(); } }
  public static void pause(Object token)
  {
    if(owner!=token) return;
    owner=null;ready=false;MAIN.removeCallbacks(POLL);clear();app=null;
  }
  private static void clear()
  {
    if(active!=null) active.cancelled().set(true);
    demand=null;settled=false;
    if(Map.isEngineCreated()) Framework.nativeTerrainContours(null,false);
  }
  private static Demand current()
  {
    if(owner==null || !ready || !Map.isEngineCreated() || !enabled(app)) return null;
    // Explicit generated mode wins over the original isolines on restore.
    if(Framework.nativeIsIsolinesLayerEnabled()) Framework.nativeSetIsolinesLayerEnabled(false);
    long rev=TerrainData.renderRevision();
    String id=(rev&1)==0?TerrainData.selectedId(app):null;
    if(id==null || rev!=TerrainData.renderRevision()) return null;
    int[] keys=Framework.nativeTerrainViewport();
    if(keys==null || keys.length==0) return null;
    boolean dark=(app.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
        ==Configuration.UI_MODE_NIGHT_YES;
    return new Demand(id,rev,keys,interval(app),hachures(app),dark);
  }
  private static void reconcile()
  {
    var next=current();
    if(next==null?demand!=null:!next.same(demand))
    {
      clear();demand=next;
    }
  }
  private static void tick()
  {
    MAIN.removeCallbacks(POLL);
    if(owner==null) return;
    reconcile();
    if(!enabled(app)) return;
    if(demand!=null && !settled && active==null)
    {
      var job=new Job(demand,new AtomicBoolean());
      active=job;
      var context=app;
      try
      {
        TerrainData.execute(()->{
          double[] packet=null;
          try
          {
            var d=job.demand();
            if(!job.cancelled().get())
              packet=TerrainData.renderContours(context,d.id(),d.revision(),d.keys(),d.interval(),
                  d.hachures(),job.cancelled()::get);
          }
          catch(IOException | RuntimeException failure)
          {
            if(!job.cancelled().get())
              android.util.Log.w("TerrainContours","Contour viewport unavailable: "+failure.getClass().getSimpleName());
          }
          finally
          {
            final double[] result=packet;
            MAIN.post(()->complete(job,result));
          }
        });
      }
      catch(RuntimeException failure)
      { active=null;settled=true; }
    }
    MAIN.postDelayed(POLL,250);
  }
  private static void complete(Job job,double[] packet)
  {
    if(active!=job) return;
    active=null;
    reconcile();
    if(demand!=null && demand.same(job.demand()) && !job.cancelled().get())
    {
      settled=true;
      if(packet!=null) Framework.nativeTerrainContours(packet,demand.dark());
    }
    if(owner!=null) tick();
  }
}
