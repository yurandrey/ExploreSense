// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import app.organicmaps.sdk.measurements.RouteElevation;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Selected DSM route profile. Absence, voids and partial coverage are
 * distinct; corruption/cancellation propagate and never permit fallback. */
public final class RouteTerrainProfile
{
  private RouteTerrainProfile() {}
  public enum State { NO_SELECTION, ABSENT, INCOMPLETE, COMPLETE }
  public record Result(State state,TerrainProfile.Result profile,RouteElevation chart)
  {
    /** NO_TILE can also mean a missing interpolation neighbor in a COG.
     * With an active dataset, require a separate inventory proof before
     * offering MWM; this result alone never authorizes that fallback. */
    public boolean permitsMwmFallback()
    { return state==State.NO_SELECTION; }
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

  public static Result calculate(TerrainSurface source,List<TerrainGeometry.Point> vertices,
      BooleanSupplier stop) throws IOException
  {
    if(source==null || source.info()==null || source.info().datum()!=TerrainGrid.Datum.EGM2008)
      throw new IOException("Route terrain requires EGM2008");
    // Match nominal GLO-30/GLO-90 sampling; retain every route vertex.
    double step=source.info().latitudeSpacingDegrees()<=1.0/3600+1e-12?30:90;
    var result=TerrainProfile.calculate(source,vertices,step,TerrainProfile.MAX_SAMPLES,stop);
    if(!(result.statistics().distanceMeters()>0))
      throw new IllegalArgumentException("Empty route geometry");
    if(result.samples().stream().allMatch(s->s.reading().status()==TerrainSurface.Status.NO_TILE))
      return new Result(State.ABSENT,result,null);
    if(!result.statistics().complete())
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
