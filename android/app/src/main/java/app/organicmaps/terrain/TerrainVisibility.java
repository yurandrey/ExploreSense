package app.organicmaps.terrain;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Sampled geometric line of sight on a spherical Earth. A constant effective
 * radius factor is optional; it is not an atmospheric propagation model.
 * Heights are relative to the selected DEM's vertical reference. */
public final class TerrainVisibility
{
  public static final double MAX_DISTANCE_METERS=500000;
  public static final double MAX_OFFSET_METERS=100000;
  public static final int MAX_SAMPLES=20000;
  private TerrainVisibility() {}

  public enum Status { VISIBLE, BLOCKED, UNKNOWN }

  public record Settings(double maxStepMeters,int sampleLimit,double radiusFactor)
  {
    public Settings
    {
      if(!(maxStepMeters>0) || Double.isInfinite(maxStepMeters) ||
          sampleLimit<3 || sampleLimit>MAX_SAMPLES || !(radiusFactor>=1 && radiusFactor<=2))
        throw new IllegalArgumentException("Invalid visibility settings");
    }
  }

  public record Sample(TerrainGeometry.Point point,double distanceMeters,
      TerrainSurface.Reading ground,double rayHeightMeters,double clearanceMeters) {}

  public record Result(TerrainSurface.Info source,Settings settings,double observerOffsetMeters,
      double targetOffsetMeters,double distanceMeters,Status status,List<Sample> samples,
      int missingTileSamples,int voidSamples,int lowestClearanceIndex)
  {
    public Result { samples=List.copyOf(samples); }
    public double minimumInteriorClearanceMeters()
    {
      return lowestClearanceIndex<0?Double.NaN:samples.get(lowestClearanceIndex).clearanceMeters();
    }
    /** A known obstruction may be reported even when missing samples make
     * the overall result UNKNOWN. Endpoints themselves are not obstructions. */
    public boolean knownObstruction()
    { return lowestClearanceIndex>=0 && minimumInteriorClearanceMeters()<=0; }
  }

  static void check(BooleanSupplier stop) throws InterruptedIOException
  {
    if(Thread.currentThread().isInterrupted() || stop.getAsBoolean())
      throw new InterruptedIOException("Terrain visibility cancelled");
  }

  static void requireOffset(double offset)
  {
    if(!(offset>=0 && offset<=MAX_OFFSET_METERS))
      throw new IllegalArgumentException("Invalid above-ground height");
  }

  static TerrainSurface.Reading read(TerrainSurface surface,TerrainGeometry.Point point,
      BooleanSupplier stop) throws IOException
  {
    check(stop);
    var reading=surface.elevation(point);
    check(stop);
    if(reading==null || reading.available() && Math.abs(reading.heightMeters())>100000)
      throw new IOException("Invalid terrain height for visibility");
    return reading;
  }

  /**
   * Radial height of the straight chord at angular fraction f of the surface
   * arc. Use the effective sphere R; angular separation is distance/R.
   * The stable expression avoids subtracting two Earth-sized radii.
   */
  static double rayHeight(double distance,double f,double h0,double h1,double radius)
  {
    if(f==0) return h0;
    if(f==1) return h1;
    double theta=distance/radius;
    double u=Math.sin(theta*(1-f))/Math.sin(theta);
    double v=Math.sin(theta*f)/Math.sin(theta);
    double r0=radius+h0,r1=radius+h1;
    double deficit=-2*Math.sin(theta*(1-f)/2)*Math.sin(theta*f/2)/Math.cos(theta/2);
    return (u*r1*h0+v*r0*h1+r0*r1*deficit)/(u*r1+v*r0);
  }

  /** Tangent of elevation angle at observer, on the same effective sphere
   * as rayHeight. Positive distances only. Stable near the observer. */
  static double apparentSlope(double distance,double observerHeight,double height,double radius)
  {
    double theta=distance/radius;
    double half=Math.sin(theta/2);
    return ((height-observerHeight)-2*(radius+height)*half*half)/
        ((radius+height)*Math.sin(theta));
  }

  /** Requires distinct points within 500 km, includes endpoints and at least
   * one interior sample. All intervals <= requested maximum step. No
   * automatic coarsening. UNKNOWN if any sample is unavailable, including
   * an endpoint. Tangency at a known interior sample counts as blocked.
   * VISIBLE means only that the sampled ray is above all sampled terrain.
   * Call off the UI thread, with a stable selected dataset. */
  public static Result calculate(TerrainSurface surface,TerrainGeometry.Point observer,
      TerrainGeometry.Point target,double observerOffset,double targetOffset,
      Settings settings,BooleanSupplier stop) throws IOException
  {
    if(surface==null || observer==null || target==null || settings==null || stop==null)
      throw new IllegalArgumentException("Missing visibility input");
    requireOffset(observerOffset);requireOffset(targetOffset);
    var arc=new TerrainGeometry.Arc(observer,target);
    double distance=arc.distanceMeters();
    if(!(distance>=0.001 && distance<=MAX_DISTANCE_METERS))
      throw new IllegalArgumentException("Unsupported visibility distance");
    double required=Math.max(2,Math.ceil(distance/settings.maxStepMeters()));
    if(required>settings.sampleLimit()-1)
      throw new IllegalArgumentException("Visibility sample limit exceeded");
    int intervals=(int)required;
    check(stop);
    var info=surface.info();
    if(info==null) throw new IOException("Missing terrain provenance");
    var start=read(surface,observer,stop);
    var end=read(surface,target,stop);
    boolean rayKnown=start.available() && end.available();
    double h0=rayKnown?start.heightMeters()+observerOffset:Double.NaN;
    double h1=rayKnown?end.heightMeters()+targetOffset:Double.NaN;
    double radius=TerrainGeometry.EARTH_RADIUS_METERS*settings.radiusFactor();
    List<Sample> samples=new ArrayList<>(intervals+1);
    int missing=0,voids=0,lowest=-1;
    double min=Double.POSITIVE_INFINITY;
    for(int i=0;i<=intervals;i++)
    {
      check(stop);
      double f=(double)i/intervals;
      var point=arc.at(f);
      var ground=i==0?start:i==intervals?end:read(surface,point,stop);
      if(ground.status()==TerrainSurface.Status.NO_TILE) missing++;
      if(ground.status()==TerrainSurface.Status.NO_DATA) voids++;
      double ray=rayKnown?rayHeight(distance,f,h0,h1,radius):Double.NaN;
      double clearance=rayKnown && ground.available()?
          (i==0?observerOffset:i==intervals?targetOffset:ray-ground.heightMeters()):Double.NaN;
      if(i>0 && i<intervals && clearance<min)
      {
        min=clearance;lowest=i;
      }
      samples.add(new Sample(point,distance*f,ground,ray,clearance));
    }
    check(stop);
    if(!info.equals(surface.info())) throw new IOException("Terrain source changed during visibility");
    Status status=missing+voids>0?Status.UNKNOWN:min<=0?Status.BLOCKED:Status.VISIBLE;
    return new Result(info,settings,observerOffset,targetOffset,distance,status,samples,missing,voids,lowest);
  }
}
