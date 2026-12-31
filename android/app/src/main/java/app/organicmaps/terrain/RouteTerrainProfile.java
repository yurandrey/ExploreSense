// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import app.organicmaps.sdk.measurements.RouteElevation;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.io.InterruptedIOException;
import java.util.function.BooleanSupplier;

/** Selected DSM route profile. Absence, voids and partial coverage are
 * distinct; corruption/cancellation propagate and never permit fallback. */
public final class RouteTerrainProfile
{
  private RouteTerrainProfile() {}
  public enum State { NO_SELECTION, ALL_MISSING, ABSENT, INCOMPLETE, COMPLETE }
  public static final int MAX_DRAWABLE_RUNS=512;
  public record Result(State state,TerrainProfile.Result profile,RouteElevation chart)
  {
    /** A selected dataset requires inventory proof of absence before fallback. */
    public boolean permitsMwmFallback()
    { return state==State.NO_SELECTION || state==State.ABSENT; }
  }

  public static List<TerrainGeometry.Point> geometry(double[] pairs)
  {
    if(pairs==null || pairs.length<4 || pairs.length%2!=0 ||
        pairs.length/2>TerrainProfile.MAX_SAMPLES)
      throw new IllegalArgumentException("Invalid route geometry");
    var points=new ArrayList<TerrainGeometry.Point>(pairs.length/2);
    for(int i=0;i<pairs.length;i+=2)
      points.add(new TerrainGeometry.Point(pairs[i],pairs[i+1]));
    return List.copyOf(points);
  }

  public static Result noSelection() { return new Result(State.NO_SELECTION,null,null); }

  /** Conservative sampled coverage proof. The one-degree neighborhood
   * contains all possible closed-grid and cropped-grid interpolation owners.
   * At polar latitude bands all longitudes in the neighboring bands are
   * considered. Nearby installed tiles block fallback, even if not needed
   * for a particular interpolation. This is not a continuous coverage proof. */
  static Result confirmAbsence(Result result,Set<TerrainTileKey> installed,BooleanSupplier stop)
      throws IOException
  {
    if(result.state()!=State.ALL_MISSING) return result;
    boolean[] latitudeBands=new boolean[180];
    for(var key:installed) latitudeBands[key.south()+90]=true;
    for(var sample:result.profile().samples())
    {
      if(Thread.currentThread().isInterrupted() || stop.getAsBoolean())
        throw new InterruptedIOException("Route profile cancelled");
      var p=sample.point();
      var key=TerrainTileKey.at(p.latitude(),p.longitude());
      for(int south=Math.max(-90,key.south()-1);south<=Math.min(89,key.south()+1);south++)
      {
        if(Math.abs(p.latitude())>=89)
        {
          if(latitudeBands[south+90])
            return new Result(State.INCOMPLETE,result.profile(),null);
        }
        else
          for(int dx=-1;dx<=1;dx++)
          {
            int west=(key.west()+dx+540)%360-180;
            if(installed.contains(new TerrainTileKey(south,west)))
              return new Result(State.INCOMPLETE,result.profile(),null);
          }
      }
    }
    return new Result(State.ABSENT,result.profile(),null);
  }

  /** Contiguous known runs, never interpolate across unknown samples.
   * Single known points are retained as singleton runs. */
  public static List<List<TerrainProfile.Sample>> knownRuns(TerrainProfile.Result profile)
  {
    var runs=new ArrayList<List<TerrainProfile.Sample>>();
    var current=new ArrayList<TerrainProfile.Sample>();
    for(var sample:profile.samples())
    {
      if(!current.isEmpty() && (!sample.reading().available() ||
          current.get(current.size()-1).source()!=sample.source()))
      {
        runs.add(List.copyOf(current));
        current.clear();
      }
      if(sample.reading().available()) current.add(sample);
    }
    if(!current.isEmpty()) runs.add(List.copyOf(current));
    return List.copyOf(runs);
  }

  static double sampleStepMeters(TerrainSurface.Info info)
  { return info.latitudeSpacingDegrees()<=1.0/3600+1e-12?30:90; }

  public static Result calculate(TerrainSurface source,List<TerrainGeometry.Point> vertices,
      BooleanSupplier stop) throws IOException
  {
    if(source==null || source.info()==null || source.info().datum()!=TerrainGrid.Datum.EGM2008)
      throw new IOException("Route terrain requires EGM2008");
    // Match nominal GLO-30/GLO-90 sampling; retain every route vertex.
    double step=sampleStepMeters(source.info());
    return finish(TerrainProfile.calculate(source,vertices,step,TerrainProfile.MAX_SAMPLES,stop),false);
  }

  /** Decode native calculations; do not recalculate statistics in Java.
   * Packet comes only from the in-process native bridge. */
  static Result preferredPacket(TerrainSurface.Info fine,TerrainSurface.Info coarse,double step,double[] packet)
      throws IOException
  {
    if(packet==null || packet.length<13 || packet[0]!=1 ||
        !(packet[1]>=1 && packet[1]<=TerrainProfile.MAX_SAMPLES) || packet[1]!=(int)packet[1] ||
        packet.length!=13+6*(int)packet[1] || (packet[12]!=0 && packet[12]!=1))
      throw new IOException("Invalid profile packet");
    int count=(int)packet[1];
    var samples=new ArrayList<TerrainProfile.Sample>(count);
    for(int i=0;i<count;i++)
    {
      int p=13+i*6;
      int status=(int)packet[p+3],source=(int)packet[p+5];
      if(status<0 || status>2 || status!=packet[p+3] || source<0 || source>2 || source!=packet[p+5])
        throw new IOException("Invalid profile provenance");
      samples.add(new TerrainProfile.Sample(new TerrainGeometry.Point(packet[p],packet[p+1]),
          packet[p+2],new TerrainSurface.Reading(TerrainSurface.Status.values()[status],packet[p+4]),
          TerrainProfile.Source.values()[source]));
    }
    int available=(int)packet[4],fallback=(int)packet[9],transitions=(int)packet[10];
    if(available<0 || available>count || available!=packet[4] || fallback<0 || fallback>available ||
        fallback!=packet[9] || transitions<0 || transitions>=count || transitions!=packet[10] ||
        !Double.isFinite(packet[2]) || !(packet[3]>=0 && packet[3]<=packet[2]+1e-8) ||
        !(packet[11]>=0 && packet[11]<=packet[2]+1e-8))
      throw new IOException("Invalid profile statistics");
    var statistics=new TerrainProfile.Statistics(packet[2],packet[3],available,count,
        packet[5],packet[6],packet[7],packet[8],fallback,transitions,packet[11]);
    return finish(new TerrainProfile.Result(fine,step,samples,statistics,coarse),packet[12]==1);
  }

  private static Result finish(TerrainProfile.Result result,boolean provenAbsent)
  {
    if(!(result.statistics().distanceMeters()>0))
      throw new IllegalArgumentException("Empty route geometry");
    if(result.samples().stream().allMatch(s->s.reading().status()==TerrainSurface.Status.NO_TILE))
      return new Result(provenAbsent?State.ABSENT:
          result.fallbackSource()!=null?State.INCOMPLETE:State.ALL_MISSING,result,null);
    if(!result.statistics().continuous())
      return new Result(State.INCOMPLETE,result,null);
    double[] pairs=new double[result.samples().size()*2];
    for(int i=0;i<result.samples().size();i++)
    {
      var sample=result.samples().get(i);
      pairs[2*i]=sample.distanceMeters();
      pairs[2*i+1]=sample.reading().heightMeters();
    }
    return new Result(State.COMPLETE,result,new RouteElevation(pairs));
  }
}
