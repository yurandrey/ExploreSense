package app.organicmaps.terrain;

import java.io.IOException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** Sampled polar visibility grid. One angular horizon sweep per bearing,
 * not a separate full line-of-sight calculation for every target. */
public final class TerrainViewshed
{
  public static final int MAX_BEARINGS=720,MAX_RINGS=512;
  public static final int MAX_READS=1+2*MAX_BEARINGS*MAX_RINGS;
  private static final int OBSTRUCTION=4;
  private static final TerrainVisibility.Status[] STATUSES=TerrainVisibility.Status.values();
  private TerrainViewshed() {}

  public record Settings(double radiusMeters,int bearings,int rings,double radiusFactor)
  {
    public Settings
    {
      if(!(radiusMeters>=0.002 && radiusMeters<=TerrainVisibility.MAX_DISTANCE_METERS) ||
          bearings<4 || bearings>MAX_BEARINGS || rings<1 || rings>MAX_RINGS ||
          !(radiusMeters/rings>=0.002) || !(radiusFactor>=1 && radiusFactor<=2))
        throw new IllegalArgumentException("Invalid viewshed settings");
    }
    public double radialSpacingMeters() { return radiusMeters/rings; }
    public double angularSpacingDegrees() { return 360.0/bearings; }
    public int maximumReads() { return 1+2*bearings*rings; }
  }

  /** Immutable polar grid of target centers (no interpolation). The observer
   * itself is not a target cell. Unknown is not equivalent to blocked. */
  public static final class Result
  {
    private final TerrainSurface.Info source;
    private final TerrainGeometry.Point observer;
    private final TerrainSurface.Reading observerGround;
    private final Settings settings;
    private final double observerOffset,targetOffset;
    private final byte[] cells;
    private final int reads;

    private Result(TerrainSurface.Info source,TerrainGeometry.Point observer,
        TerrainSurface.Reading observerGround,Settings settings,double observerOffset,
        double targetOffset,byte[] cells,int reads)
    {
      this.source=source;this.observer=observer;this.observerGround=observerGround;
      this.settings=settings;this.observerOffset=observerOffset;this.targetOffset=targetOffset;
      this.cells=cells;this.reads=reads;
    }
    public TerrainSurface.Info source() { return source; }
    public TerrainGeometry.Point observer() { return observer; }
    public TerrainSurface.Reading observerGround() { return observerGround; }
    public Settings settings() { return settings; }
    public double observerOffsetMeters() { return observerOffset; }
    public double targetOffsetMeters() { return targetOffset; }
    public int elevationReads() { return reads; }
    /** Snapshot for transient map rendering; no surface ownership escapes. */
    public app.organicmaps.sdk.terrain.NativeTerrain.ViewshedGrid mapGrid()
    {
      return new app.organicmaps.sdk.terrain.NativeTerrain.ViewshedGrid(observer.latitude(),
          observer.longitude(),settings.radiusMeters(),settings.bearings(),settings.rings(),
          observerGround.available(),cells);
    }

    private int index(int bearing,int ring)
    {
      if(bearing<0 || bearing>=settings.bearings() || ring<0 || ring>=settings.rings())
        throw new IndexOutOfBoundsException("Viewshed cell");
      return bearing*settings.rings()+ring;
    }
    public double bearingDegrees(int bearing)
    {
      index(bearing,0);
      return bearing*settings.angularSpacingDegrees();
    }
    public double distanceMeters(int ring)
    {
      index(0,ring);
      return (ring+1)*settings.radialSpacingMeters();
    }
    public TerrainGeometry.Point pointAt(int bearing,int ring)
    { return TerrainGeometry.destination(observer,bearingDegrees(bearing),distanceMeters(ring)); }
    public TerrainVisibility.Status statusAt(int bearing,int ring)
    { return STATUSES[cells[index(bearing,ring)]&3]; }
    public boolean knownObstructionAt(int bearing,int ring)
    { return (cells[index(bearing,ring)]&OBSTRUCTION)!=0; }
    public int count(TerrainVisibility.Status status)
    {
      if(status==null) throw new IllegalArgumentException("Missing visibility status");
      int n=0;
      for(byte cell:cells) if((cell&3)==status.ordinal()) n++;
      return n;
    }
  }

  /**
   * Targets are at distances step, 2*step, ... radius, along fixed bearings.
   * Each interval also samples its midpoint. For each target, compare its
   * apparent elevation (including target offset) to the maximum apparent
   * elevation of all earlier ground samples on that bearing. The current
   * target ground is added to the horizon only AFTER classifying the target.
   * Thus previous target offsets never become imaginary terrain obstructions.
   *
   * Missing ground at any earlier sample propagates UNKNOWN outward on that
   * bearing. A known obstruction can still be recorded independently when
   * the target ground is available. If observer ground is absent, all cells
   * are UNKNOWN without additional reads. No angular interpolation or proof
   * of continuous area visibility. Call off UI thread with stable DEM.
   */
  public static Result calculate(TerrainSurface surface,TerrainGeometry.Point observer,
      double observerOffset,double targetOffset,Settings settings,BooleanSupplier stop)
      throws IOException
  {
    if(surface==null || observer==null || Math.abs(observer.latitude())==90 ||
        settings==null || stop==null)
      throw new IllegalArgumentException("Invalid viewshed input");
    TerrainVisibility.requireOffset(observerOffset);
    TerrainVisibility.requireOffset(targetOffset);
    TerrainVisibility.check(stop);
    var info=surface.info();
    if(info==null) throw new IOException("Missing terrain provenance");
    var observerGround=TerrainVisibility.read(surface,observer,stop);
    byte[] cells=new byte[settings.bearings()*settings.rings()];
    int reads=1;
    if(!observerGround.available())
      Arrays.fill(cells,(byte)TerrainVisibility.Status.UNKNOWN.ordinal());
    else
    {
      double h0=observerGround.heightMeters()+observerOffset;
      double radius=TerrainGeometry.EARTH_RADIUS_METERS*settings.radiusFactor();
      double step=settings.radialSpacingMeters();
      for(int bearing=0;bearing<settings.bearings();bearing++)
      {
        double az=bearing*settings.angularSpacingDegrees();
        double horizon=Double.NEGATIVE_INFINITY;
        boolean gap=false;
        for(int ring=0;ring<settings.rings();ring++)
        {
          double middle=(ring+.5)*step,end=(ring+1)*step;
          var mid=TerrainVisibility.read(surface,TerrainGeometry.destination(observer,az,middle),stop);
          reads++;
          if(mid.available())
            horizon=Math.max(horizon,TerrainVisibility.apparentSlope(middle,h0,mid.heightMeters(),radius));
          else gap=true;

          var ground=TerrainVisibility.read(surface,TerrainGeometry.destination(observer,az,end),stop);
          reads++;
          boolean blocked=ground.available() &&
              TerrainVisibility.apparentSlope(end,h0,ground.heightMeters()+targetOffset,radius)<=horizon;
          var status=gap || !ground.available()?TerrainVisibility.Status.UNKNOWN:
              blocked?TerrainVisibility.Status.BLOCKED:TerrainVisibility.Status.VISIBLE;
          cells[bearing*settings.rings()+ring]=(byte)(status.ordinal()|(blocked?OBSTRUCTION:0));

          if(ground.available())
            horizon=Math.max(horizon,TerrainVisibility.apparentSlope(end,h0,ground.heightMeters(),radius));
          else gap=true;
        }
      }
    }
    TerrainVisibility.check(stop);
    if(!info.equals(surface.info())) throw new IOException("Terrain source changed during viewshed");
    return new Result(info,observer,observerGround,settings,observerOffset,targetOffset,cells,reads);
  }
}
