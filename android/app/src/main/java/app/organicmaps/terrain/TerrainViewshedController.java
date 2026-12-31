// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import android.os.Handler;
import android.os.Looper;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.terrain.NativeTerrain;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Foreground transient overlay owner. One projection job physically active
 * across replacement, pause/resume and Activity recreation. Analytical
 * computation remains outside this class; never reads or downloads DEM. */
public final class TerrainViewshedController
{
  private static final Handler MAIN=new Handler(Looper.getMainLooper());
  private static final Runnable POLL=TerrainViewshedController::tick;
  private static Object owner;
  private static boolean ready;
  private static long sequence,sourceRevision;
  private static volatile long generation;
  private static String summary;
  private static NativeTerrain.ViewshedGrid grid;
  private static float opacity;
  private static Job active;
  private record Job(long ticket,AtomicBoolean cancelled) {}
  private TerrainViewshedController() {}

  private static void requireMain()
  {
    if(Looper.myLooper()!=Looper.getMainLooper()) throw new IllegalStateException("Viewshed UI owner");
  }
  public static void resume(Object token,boolean rendering)
  {
    requireMain();
    if(token==null) throw new IllegalArgumentException("Viewshed owner");
    if(owner!=token) clear();
    owner=token;ready=rendering;tick();
  }
  public static void renderingReady(Object token)
  {
    requireMain();
    if(owner!=token) return;
    // Force a new frame even if the screen was recreated at the same zoom.
    hideFrame();ready=true;tick();
  }
  public static void pause(Object token)
  {
    requireMain();
    if(owner!=token) return;
    owner=null;ready=false;clear();
  }

  /** Reserve a calculation generation, clearing the old overlay.
   * Return 0 if the owner or reviewed DEM revision is no longer current. */
  public static long begin(Object token,long revision)
  {
    requireMain();
    if(owner==null || owner!=token || revision<=0 || (revision&1)!=0 ||
        revision!=TerrainData.renderRevision()) return 0;
    if(sequence==Long.MAX_VALUE) throw new IllegalStateException("Viewshed generation exhausted");
    clear();generation=++sequence;sourceRevision=revision;
    return generation;
  }

  /** Accept only the still-current calculation result. Caller retains
   * analytical provenance, observer settings and coverage details. */
  /** Worker may read only the volatile generation, not the UI owner. */
  public static boolean isCurrentRequest(long request)
  { return request!=0 && generation==request; }

  public static boolean publish(Object token,long request,NativeTerrain.ViewshedGrid result,int percent,
      String description)
  {
    requireMain();
    if(result==null || description==null || percent<10 || percent>100)
      throw new IllegalArgumentException("Viewshed display");
    if(owner==null || owner!=token || request==0 || request!=generation ||
        sourceRevision!=TerrainData.renderRevision() || grid!=null) return false;
    grid=result;summary=description;opacity=percent/100f;tick();return true;
  }
  public static boolean setOpacity(Object token,int percent)
  {
    requireMain();
    if(percent<10 || percent>100) throw new IllegalArgumentException("Viewshed opacity");
    if(owner==null || owner!=token || grid==null || sourceRevision!=TerrainData.renderRevision())
      return false;
    opacity=percent/100f;tick();return true;
  }
  public static boolean hasOverlay(Object token)
  {
    requireMain();
    return owner!=null && owner==token && grid!=null && sourceRevision==TerrainData.renderRevision();
  }
  public static String summary(Object token)
  { return hasOverlay(token)?summary:null; }
  public static int opacityPercent(Object token)
  { return hasOverlay(token)?Math.round(opacity*100):45; }
  /** Cancel a particular abandoned calculation, not a newer overlay. */
  public static void cancel(Object token,long request)
  {
    requireMain();
    if(owner!=null && owner==token && request!=0 && generation==request && grid==null) clear();
  }
  public static void dismiss(Object token)
  {
    requireMain();
    if(owner!=null && owner==token) clear();
  }
  private static void hideFrame()
  {
    if(active!=null) active.cancelled().set(true);
    Framework.nativeViewshedUpdate(0,0);
  }
  private static void clear()
  {
    MAIN.removeCallbacks(POLL);
    grid=null;summary=null;generation=0;sourceRevision=0;opacity=0;
    hideFrame();
  }
  private static void update()
  {
    if(generation!=0 && sourceRevision!=TerrainData.renderRevision()) clear();
    boolean visible=owner!=null && ready && grid!=null && Map.isEngineCreated();
    Framework.nativeViewshedUpdate(visible?generation:0,visible?opacity:0);
    if(active!=null && !Framework.nativeViewshedWants(active.ticket())) active.cancelled().set(true);
  }
  private static void tick()
  {
    requireMain();
    MAIN.removeCallbacks(POLL);
    if(owner==null) return;
    update();
    if(grid==null) return;
    if(ready && Map.isEngineCreated() && active==null)
    {
      long[] request=Framework.nativeViewshedNext();
      if(request!=null)
      {
        var job=new Job(request[0],new AtomicBoolean());
        active=job;
        var snapshot=grid;
        try
        {
          TerrainData.execute(()->{
            int[] pixels=null;
            try
            {
              if(!job.cancelled().get())
                pixels=snapshot.renderTile((int)request[1],(int)request[2],(int)request[3],
                    (int)request[4],job.cancelled()::get);
            }
            catch(IOException | RuntimeException failure)
            {
              if(!job.cancelled().get())
                android.util.Log.w("TerrainViewshed","Projection unavailable: "+failure.getClass().getSimpleName());
            }
            finally
            {
              final int[] result=pixels;
              MAIN.post(()->complete(job,result));
            }
          });
        }
        catch(RuntimeException failure)
        {
          Framework.nativeViewshedComplete(job.ticket(),null);
          active=null;
          android.util.Log.w("TerrainViewshed","Cannot queue projection",failure);
        }
      }
    }
    MAIN.postDelayed(POLL,250);
  }
  private static void complete(Job job,int[] result)
  {
    requireMain();
    if(active!=job) return;
    try
    {
      update();
      Framework.nativeViewshedComplete(job.ticket(),job.cancelled().get()?null:result);
    }
    finally { active=null; }
    if(owner!=null) tick();
  }
}
