// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import app.organicmaps.sdk.measurements.Astronomy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** A direction is derived from the exact event instant, not the current
 * time or an assumed east/west direction. Never invent missing crossings. */
public final class SolarEventDirections
{
  private SolarEventDirections() {}

  public record Event(long utcMs,boolean rising,double azimuthDegrees)
  {
    public boolean hasDirection()
    { return Double.isFinite(azimuthDegrees) && azimuthDegrees>=0 && azimuthDegrees<360; }
  }

  public record Result(List<Event> events,boolean complete)
  {
    public Result { events=List.copyOf(events); }
    public boolean hasRise() { return events.stream().anyMatch(Event::rising); }
    public boolean hasSet() { return events.stream().anyMatch(e->!e.rising()); }
  }

  /** Current solar direction at an explicit instant, independent of event existence. */
  public record Current(double azimuthDegrees,double altitudeDegrees,TerrainSunEvents.State visibility)
  {
    public boolean hasDirection()
    { return Double.isFinite(azimuthDegrees) && azimuthDegrees>=0 && azimuthDegrees<360; }
  }

  public static Current ordinaryCurrent(TerrainGeometry.Point point,long utcMs)
  {
    var sun=Astronomy.position(Astronomy.Body.SUN,point.latitude(),point.longitude(),utcMs);
    return new Current(sun.azimuthDeg,sun.altitudeDeg,sun.altitudeDeg>=Astronomy.SUN_HORIZON?
        TerrainSunEvents.State.ABOVE:TerrainSunEvents.State.BELOW);
  }

  public static Current terrainCurrent(TerrainHorizon.Result horizon,long utcMs)
  {
    var point=horizon.observer();
    var sun=Astronomy.position(Astronomy.Body.SUN,point.latitude(),point.longitude(),utcMs);
    return new Current(sun.azimuthDeg,sun.altitudeDeg,TerrainSunEvents.at(horizon,utcMs));
  }

  /** Clockwise screen bearing. A missing true heading means explicitly north-up. */
  public static double screenBearing(double bearing,double trueHeading)
  {
    if(!Double.isFinite(bearing)) return Double.NaN;
    double angle=(bearing-(Double.isFinite(trueHeading)?trueHeading:0))%360;
    return angle<0?angle+360:angle;
  }

  public static Result ordinary(TerrainGeometry.Point point,Astronomy.DayEvents solar)
  {
    return from(point,solar.rises,solar.sets,true);
  }

  public static Result terrain(TerrainSunEvents.Result solar)
  {
    return from(solar.horizon().observer(),solar.rises(),solar.sets(),solar.complete());
  }

  static Result from(TerrainGeometry.Point point,List<Long> rises,List<Long> sets,boolean complete)
  {
    if(point==null || rises==null || sets==null)
      throw new IllegalArgumentException("Missing solar directions input");
    var events=new ArrayList<Event>(rises.size()+sets.size());
    append(events,point,rises,true);
    append(events,point,sets,false);
    events.sort(Comparator.comparingLong(Event::utcMs));
    return new Result(events,complete);
  }

  private static void append(List<Event> output,TerrainGeometry.Point p,List<Long> times,boolean rising)
  {
    for(long time:times)
    {
      double azimuth=Astronomy.position(Astronomy.Body.SUN,p.latitude(),p.longitude(),time).azimuthDeg;
      output.add(new Event(time,rising,azimuth));
    }
  }
}
