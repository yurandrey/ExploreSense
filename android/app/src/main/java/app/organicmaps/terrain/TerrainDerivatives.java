package app.organicmaps.terrain;

import java.io.IOException;

/** Local derivatives from a regular angular 3x3 stencil. Horizontal units
 * use WGS84 radii of curvature at the center, not degrees or Mercator pixels.
 * Hillshade is local Lambertian illumination, not terrain cast shadows. */
public final class TerrainDerivatives
{
  private static final double A=6378137.0;
  private static final double E2=6.6943799901413165e-3;
  private TerrainDerivatives() {}

  public enum Status { AVAILABLE, NO_DATA, NO_TILE, UNSUPPORTED_GEOMETRY }

  public record Result(TerrainSurface.Info source,Status status,double eastGradient,
      double northGradient,double slopeDegrees,double aspectDegrees,TerrainSurface.Spacing spacing)
  {
    /** Aspect is clockwise from true north, downhill; flat surfaces have no aspect. */
    public boolean available() { return status==Status.AVAILABLE; }
    public double slopePercent()
    { return available()?100*Math.hypot(eastGradient,northGradient):Double.NaN; }

    /** Sun direction clockwise from true north; elevation above horizontal.
     * Returns [0,1] local diffuse intensity, NaN if terrain is unknown. */
    public double hillshade(double azimuthDegrees,double elevationDegrees)
    {
      if(!(azimuthDegrees>=0 && azimuthDegrees<=360) ||
          !(elevationDegrees>=0 && elevationDegrees<=90))
        throw new IllegalArgumentException("Invalid illumination direction");
      if(!available()) return Double.NaN;
      double az=Math.toRadians(azimuthDegrees),el=Math.toRadians(elevationDegrees);
      double normal=Math.hypot(1,Math.hypot(eastGradient,northGradient));
      double light=(Math.sin(el)-eastGradient*Math.cos(el)*Math.sin(az)-
          northGradient*Math.cos(el)*Math.cos(az))/normal;
      return Math.max(0,Math.min(1,light));
    }
  }

  private static Result unknown(TerrainSurface.Info info,TerrainSurface.Spacing spacing,Status status)
  { return new Result(info,status,Double.NaN,Double.NaN,Double.NaN,Double.NaN,spacing); }

  private static double wrap(double lon)
  {
    if(lon>=180) return lon-360;
    if(lon<-180) return lon+360;
    return lon;
  }

  static boolean supported(TerrainSurface.Spacing spacing,TerrainGeometry.Point center)
  {
    double dy=spacing.latitudeDegrees(),dx=spacing.longitudeDegrees();
    double lat=center.latitude(),lon=center.longitude();
    return dy<=1 && dx<=1 && lat+dy<90 && lat-dy>-90 &&
        lat+dy!=lat && lat-dy!=lat && lon+dx!=lon && lon-dx!=lon;
  }

  /** Requires all nine readings, including center. Rejects a stencil touching
   * a pole or with unsupported coarse/degenerate spacing. Do not silently
   * replace missing cells or use one-sided gradients. Call off UI thread. */
  public static Result calculate(TerrainSurface surface,TerrainGeometry.Point center) throws IOException
  {
    if(surface==null || center==null) throw new IllegalArgumentException("Missing terrain input");
    var info=surface.info();
    if(info==null) throw new IOException("Missing terrain provenance");
    var spacing=surface.spacingAt(center);
    if(!supported(spacing,center)) return unknown(info,spacing,Status.UNSUPPORTED_GEOMETRY);
    double dy=spacing.latitudeDegrees(),dx=spacing.longitudeDegrees();
    TerrainSurface.Reading[] readings=new TerrainSurface.Reading[9];
    for(int r=0;r<3;r++)
      for(int c=0;c<3;c++)
      {
        if(Thread.currentThread().isInterrupted())
          throw new java.io.InterruptedIOException("Terrain derivative cancelled");
        readings[r*3+c]=surface.elevation(new TerrainGeometry.Point(
            center.latitude()+(1-r)*dy,wrap(center.longitude()+(c-1)*dx)));
      }
    if(!info.equals(surface.info())) throw new IOException("Terrain source changed during derivative");
    return evaluate(info,spacing,center,readings,new double[9]);
  }

  /** Shared stencil evaluation for point and raster tools; buffers are caller-owned scratch. */
  static Result evaluate(TerrainSurface.Info info,TerrainSurface.Spacing spacing,TerrainGeometry.Point center,
      TerrainSurface.Reading[] readings,double[] z) throws IOException
  {
    if(!supported(spacing,center)) return unknown(info,spacing,Status.UNSUPPORTED_GEOMETRY);
    double phi=Math.toRadians(center.latitude()),sin=Math.sin(phi);
    double w=Math.sqrt(1-E2*sin*sin);
    double dx=A/w*Math.cos(phi)*Math.toRadians(spacing.longitudeDegrees());
    double dy=A*(1-E2)/(w*w*w)*Math.toRadians(spacing.latitudeDegrees());
    if(!(dx>0 && dy>0)) return unknown(info,spacing,Status.UNSUPPORTED_GEOMETRY);
    boolean voids=false,missing=false;
    for(int i=0;i<9;i++)
    {
      var reading=readings[i];
      if(reading==null) throw new IOException("Missing terrain reading");
      switch(reading.status())
      {
        case AVAILABLE -> z[i]=reading.heightMeters();
        case NO_DATA -> voids=true;
        case NO_TILE -> missing=true;
      }
    }
    if(missing || voids) return unknown(info,spacing,missing?Status.NO_TILE:Status.NO_DATA);

    // Differences first avoid overflow from summing large common offsets.
    double east=((z[2]-z[0])+2*(z[5]-z[3])+(z[8]-z[6]))/(8*dx);
    double north=((z[0]-z[6])+2*(z[1]-z[7])+(z[2]-z[8]))/(8*dy);
    if(Double.isNaN(east) || Double.isInfinite(east) || Double.isNaN(north) || Double.isInfinite(north))
      throw new IOException("Terrain gradient overflow");
    double magnitude=Math.hypot(east,north);
    if(Double.isInfinite(magnitude) || magnitude>Double.MAX_VALUE/100)
      throw new IOException("Terrain slope overflow");
    double slope=Math.toDegrees(Math.atan(magnitude));
    double aspect=magnitude==0?Double.NaN:
        (Math.toDegrees(Math.atan2(-east,-north))+360)%360;
    return new Result(info,Status.AVAILABLE,east,north,slope,aspect,spacing);
  }
}
