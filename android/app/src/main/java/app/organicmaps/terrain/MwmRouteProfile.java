// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.util.ArrayList;
import java.util.List;

/** MWM edge profile. The vertical datum is unknown. A missing edge or
 * discontinuity at a shared vertex starts a new run, never invents a slope. */
public final class MwmRouteProfile
{
  public static final int MAX_EDGES=TerrainProfile.MAX_SAMPLES-1;
  public record Point(double distanceMeters,double heightMeters) {}
  public final List<List<Point>> runs;
  public final double distanceMeters,knownDistanceMeters,minimumMeters,maximumMeters,ascentMeters,descentMeters;
  public final int knownEdges,totalEdges,discontinuities;

  /** Native wire rows: start/end cumulative metres, start/end heights.
   * Both heights NaN means unavailable. */
  public MwmRouteProfile(double[] edges)
  {
    if(edges==null || edges.length<4 || edges.length%4!=0 || edges.length/4>MAX_EDGES)
      throw new IllegalArgumentException("Invalid MWM profile");
    var groups=new ArrayList<List<Point>>();
    var current=new ArrayList<Point>();
    double previous=0,covered=0,min=Double.POSITIVE_INFINITY,max=Double.NEGATIVE_INFINITY,up=0,down=0;
    int known=0,breaks=0;
    for(int i=0;i<edges.length;i+=4)
    {
      double d0=edges[i],d1=edges[i+1],z0=edges[i+2],z1=edges[i+3];
      if(!(d0==previous && d1>=d0 && d1<=100_000_000))
        throw new IllegalArgumentException("Invalid MWM distances");
      previous=d1;
      boolean missing=Double.isNaN(z0) && Double.isNaN(z1);
      if(!missing && !(z0>-32768 && z0<=32767 && z1>-32768 && z1<=32767 && d1>d0))
        throw new IllegalArgumentException("Invalid MWM heights");
      if(missing)
      {
        if(!current.isEmpty()) { groups.add(List.copyOf(current));current.clear(); }
        continue;
      }

      if(!current.isEmpty())
      {
        var last=current.get(current.size()-1);
        if(last.distanceMeters()!=d0 || Math.abs(last.heightMeters()-z0)>1e-6)
        {
          groups.add(List.copyOf(current));current.clear();breaks++;
        }
      }
      if(current.isEmpty()) current.add(new Point(d0,z0));
      current.add(new Point(d1,z1));
      covered+=d1-d0;
      up+=Math.max(0,z1-z0);down+=Math.max(0,z0-z1);
      min=Math.min(min,Math.min(z0,z1));max=Math.max(max,Math.max(z0,z1));
      known++;
    }
    if(!current.isEmpty()) groups.add(List.copyOf(current));
    if(!(previous>0)) throw new IllegalArgumentException("Empty MWM distance");
    runs=List.copyOf(groups);
    distanceMeters=previous;knownDistanceMeters=covered;
    minimumMeters=known==0?Double.NaN:min;maximumMeters=known==0?Double.NaN:max;
    ascentMeters=known==0?Double.NaN:up;descentMeters=known==0?Double.NaN:down;
    knownEdges=known;totalEdges=edges.length/4;discontinuities=breaks;
  }
}
