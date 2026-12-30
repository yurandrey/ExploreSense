// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Conservative continuous spherical corridor tile coverage.
 * Each shortest-arc subsegment is entirely within half its length of its
 * midpoint. A cap of radius R+halfLength therefore contains every point
 * within R of that subsegment (triangle inequality). No gaps between caps,
 * even on long segments, near poles or across the date line.
 * Cap/closed tile intersection is tested analytically, not by tile centers.
 * Excess before tile rounding is at most 1 km (twice the 500 m cap margin).
 */
public final class RouteTerrainCorridor
{
  private RouteTerrainCorridor() {}
  public static final double MAX_SUBARC_METERS=1000;
  private static final int MAX_CAPS=100000,MAX_CANDIDATES=5000000;
  private static final double EPS_DEG=1e-9,EPS_DOT=2e-14;

  public static Set<TerrainTileKey> tiles(List<TerrainGeometry.Point> vertices,double radiusMeters,
      BooleanSupplier stop) throws IOException
  {
    if(vertices==null || vertices.size()<2 || vertices.size()>TerrainProfile.MAX_SAMPLES ||
        !(radiusMeters>0 && radiusMeters<=TerrainVisibility.MAX_DISTANCE_METERS) || stop==null)
      throw new IllegalArgumentException("Invalid terrain corridor request");
    TerrainVisibility.check(stop);
    var points=List.copyOf(vertices);
    Set<TerrainTileKey> result=new HashSet<>();
    int caps=0;
    int[] candidates={0};
    for(int i=1;i<points.size();i++)
    {
      TerrainVisibility.check(stop);
      var arc=new TerrainGeometry.Arc(points.get(i-1),points.get(i));
      double length=arc.distanceMeters();
      if(length==0) continue;
      int count=(int)Math.ceil(length/MAX_SUBARC_METERS);
      if(count>MAX_CAPS-caps) throw new IOException("Terrain corridor work limit");
      caps+=count;
      double capRadius=radiusMeters+length/(2*count);
      for(int j=0;j<count;j++)
      {
        TerrainVisibility.check(stop);
        addCap(arc.at((j+0.5)/count),capRadius,result,candidates,stop);
      }
    }
    if(caps==0) throw new IllegalArgumentException("Empty route geometry");
    return Set.copyOf(result);
  }

  private static void addCap(TerrainGeometry.Point center,double radius,Set<TerrainTileKey> result,
      int[] candidates,BooleanSupplier stop) throws IOException
  {
    double angle=radius/TerrainGeometry.EARTH_RADIUS_METERS;
    double lat=center.latitude(),lon=center.longitude();
    double delta=Math.toDegrees(angle);
    int s0=Math.max(-90,(int)Math.floor(lat-delta-EPS_DEG));
    int s1=Math.min(89,(int)Math.floor(lat+delta+EPS_DEG));
    // If the cap reaches either pole, any longitude may intersect it.
    double spread= Math.abs(lat)+delta>=90-EPS_DEG?180:
        Math.toDegrees(Math.asin(Math.min(1,Math.sin(angle)/Math.cos(Math.toRadians(lat)))));
    int w0=spread>=180?-180:(int)Math.floor(lon-spread-EPS_DEG);
    int w1=spread>=180?179:(int)Math.floor(lon+spread+EPS_DEG);
    for(int s=s0;s<=s1;s++)
    {
      TerrainVisibility.check(stop);
      for(int w=w0;w<=w1;w++)
      {
        if(++candidates[0]>MAX_CANDIDATES) throw new IOException("Terrain corridor work limit");
        var key=new TerrainTileKey(s,Math.floorMod(w+180,360)-180);
        if(!result.contains(key) && intersects(center,angle,key))
        {
          result.add(key);
          if(result.size()>RouteTerrainDownload.MAX_OWNER_TILES)
            throw new IOException("Terrain corridor tile planning limit");
        }
      }
    }
  }

  /** Maximum dot product between cap center and closed spherical lat/lon
   * rectangle. First maximize cos(longitude difference), then maximize
   * A sin(latitude)+B cos(latitude) over the latitude interval. */
  static boolean intersects(TerrainGeometry.Point center,double angularRadius,TerrainTileKey key)
  {
    double longitude=center.longitude();
    double longitudeDistance=180;
    for(int shift=-1;shift<=1;shift++)
    {
      double x=longitude+360*shift;
      double closest=Math.max(key.west(),Math.min(key.west()+1,x));
      longitudeDistance=Math.min(longitudeDistance,Math.abs(x-closest));
    }
    double phi=Math.toRadians(center.latitude());
    double a=Math.sin(phi),b=Math.cos(phi)*Math.cos(Math.toRadians(longitudeDistance));
    double lo=Math.toRadians(key.south()),hi=Math.toRadians(key.south()+1);
    double best=Math.max(a*Math.sin(lo)+b*Math.cos(lo),a*Math.sin(hi)+b*Math.cos(hi));
    double optimum=Math.atan2(a,b);
    if(optimum>=lo && optimum<=hi) best=Math.max(best,Math.hypot(a,b));
    return best+EPS_DOT>=Math.cos(angularRadius);
  }
}
