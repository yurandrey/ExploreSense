package app.organicmaps.terrain;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Sampled terrain skyline within an explicit search radius. Neither
 * unsampled relief nor terrain beyond that radius is represented. */
public final class TerrainHorizon
{
  private TerrainHorizon() {}

  public enum Coverage { COMPLETE, PARTIAL, UNKNOWN }

  public record Direction(double bearingDegrees,Coverage coverage,double highestKnownDegrees,
      double obstructionDistanceMeters,int availableSamples,int missingTileSamples,int voidSamples) {}

  public static final class Result
  {
    private final TerrainSurface.Info source;
    private final TerrainGeometry.Point observer;
    private final TerrainSurface.Reading ground;
    private final double offset;
    private final TerrainViewshed.Settings settings;
    private final List<Direction> directions;
    private final int reads;

    private Result(TerrainSurface.Info source,TerrainGeometry.Point observer,TerrainSurface.Reading ground,
        double offset,TerrainViewshed.Settings settings,List<Direction> directions,int reads)
    {
      this.source=source;this.observer=observer;this.ground=ground;this.offset=offset;
      this.settings=settings;this.directions=List.copyOf(directions);this.reads=reads;
    }
    public TerrainSurface.Info source() { return source; }
    public TerrainGeometry.Point observer() { return observer; }
    public TerrainSurface.Reading observerGround() { return ground; }
    public double observerOffsetMeters() { return offset; }
    public TerrainViewshed.Settings settings() { return settings; }
    public List<Direction> directions() { return directions; }
    public int elevationReads() { return reads; }

    /** Linear angular interpolation between adjacent COMPLETE sampled
     * bearings, including the north seam. No extrapolation across gaps.
     * An exact complete bearing needs no other bearing. */
    public double angleAt(double bearingDegrees)
    {
      if(!(bearingDegrees>=0 && bearingDegrees<=360))
        throw new IllegalArgumentException("Invalid horizon bearing");
      int n=directions.size();
      double index=(bearingDegrees==360?0:bearingDegrees)*n/360;
      double nearest=Math.rint(index);
      if(Math.abs(index-nearest)<=1e-10)
      {
        var d=directions.get((int)nearest%n);
        return d.coverage()==Coverage.COMPLETE?d.highestKnownDegrees():Double.NaN;
      }
      int left=(int)Math.floor(index);
      var a=directions.get(left);
      var b=directions.get((left+1)%n);
      if(a.coverage()!=Coverage.COMPLETE || b.coverage()!=Coverage.COMPLETE) return Double.NaN;
      return a.highestKnownDegrees()+(index-left)*(b.highestKnownDegrees()-a.highestKnownDegrees());
    }
  }

  /** Uses the same angular grid and half-ring ground sample spacing as
   * TerrainViewshed, without target offsets. Negative horizons are valid.
   * COMPLETE means all requested samples on this bearing were read, not
   * that the continuous skyline or distant terrain is known. */
  public static Result calculate(TerrainSurface surface,TerrainGeometry.Point observer,
      double observerOffset,TerrainViewshed.Settings settings,BooleanSupplier stop) throws IOException
  {
    if(surface==null || observer==null || Math.abs(observer.latitude())==90 ||
        settings==null || stop==null)
      throw new IllegalArgumentException("Invalid terrain horizon request");
    TerrainVisibility.requireOffset(observerOffset);
    TerrainVisibility.check(stop);
    var info=surface.info();
    if(info==null) throw new IOException("Missing terrain provenance");
    var ground=TerrainVisibility.read(surface,observer,stop);
    int reads=1, n=settings.rings()*2;
    double step=settings.radialSpacingMeters()/2;
    double radius=TerrainGeometry.EARTH_RADIUS_METERS*settings.radiusFactor();
    List<Direction> directions=new ArrayList<>(settings.bearings());
    for(int i=0;i<settings.bearings();i++)
    {
      TerrainVisibility.check(stop);
      double bearing=i*settings.angularSpacingDegrees();
      double highest=Double.NEGATIVE_INFINITY, distance=Double.NaN;
      int available=0,missing=0,voids=0;
      if(ground.available())
      {
        double h0=ground.heightMeters()+observerOffset;
        for(int j=1;j<=n;j++)
        {
          double d=j*step;
          var sample=TerrainVisibility.read(surface,TerrainGeometry.destination(observer,bearing,d),stop);
          reads++;
          switch(sample.status())
          {
            case NO_TILE -> missing++;
            case NO_DATA -> voids++;
            case AVAILABLE ->
            {
              available++;
              double slope=TerrainVisibility.apparentSlope(d,h0,sample.heightMeters(),radius);
              if(slope>highest) { highest=slope;distance=d; }
            }
          }
        }
      }
      Coverage coverage=available==0?Coverage.UNKNOWN:
          available==n?Coverage.COMPLETE:Coverage.PARTIAL;
      directions.add(new Direction(bearing,coverage,
          available==0?Double.NaN:Math.toDegrees(Math.atan(highest)),distance,available,missing,voids));
    }
    TerrainVisibility.check(stop);
    if(!info.equals(surface.info())) throw new IOException("Terrain source changed during horizon");
    return new Result(info,observer,ground,observerOffset,settings,directions,reads);
  }
}
