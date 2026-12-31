// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.sdk.terrain;

import java.io.File;
import java.io.IOException;
import app.organicmaps.sdk.measurements.Measurement;

/** Explicit offline native resources. Open, query and close on a worker.
 * Close deterministically (try-with-resources); handles are bounded.
 * DEM root must be private and exclusively owned by the native adapter
 * for the whole session; legacy writers do not yet honor its lease. */
public final class NativeTerrain
{
  static { System.loadLibrary("organicmaps"); }
  private NativeTerrain() {}

  public enum Status { AVAILABLE, NO_DATA, NO_TILE }
  public record Reading(Status status,double heightMeters) {}
  public record Spacing(double latitudeDegrees,double longitudeDegrees) {}
  public record Info(String dataset,String release,String attribution,Spacing nominalSpacing) {}

  /** Local steepest slope. Bearings are true-north azimuths, not device
   * heading. Flat/unknown terrain has no defined ascent/descent bearing. */
  public record DirectionalSlope(double degrees,double percent) {}

  public record HeadingSlope(double trueAzimuth,DirectionalSlope slope) {}

  public record PointSlope(RasterStatus status,double slopeDegrees,double slopePercent,
      double downhillAzimuth,double uphillAzimuth)
  {
    public boolean available() { return status==RasterStatus.AVAILABLE; }
    /** Pure native arithmetic; no session, storage or network access. */
    public DirectionalSlope along(double azimuth)
    {
      double[] result=nativeDirectionalSlope(available()?slopePercent:Double.NaN,uphillAzimuth,azimuth);
      return new DirectionalSlope(result[0],result[1]);
    }

    /** Live heading must be true-north and at most one second old.
     * A device-quality check belongs to the measurement owner. No
     * magnetic fallback and no substitution of the last known direction. */
    public HeadingSlope alongHeading(Measurement sample,long nowNs)
    {
      if(!available() || sample==null ||
          sample.quantity!=Measurement.Quantity.TRUE_HEADING_DEG ||
          !sample.isFresh(nowNs) || sample.ageNs(nowNs)>1_000_000_000L)
        return null;
      return new HeadingSlope(sample.value,along(sample.value));
    }
  }

  /** Resolution is nominal product class, not local physical spacing.
   * If unavailable, it identifies the last attempted source only. */
  public record SourcedPointSlope(PointSlope slope,String datasetId,int resolutionMeters,
      RasterStatus fineMissing)
  {
    public boolean usedFallback() { return fineMissing!=null; }
  }

  public static SourcedPointSlope preferredPointSlope(File fine,File coarse,
      double latitude,double longitude) throws IOException
  {
    if(fine==null || coarse==null) throw new IllegalArgumentException("Missing DEM pair");
    var packet=nativePreferredPointSlope(fine.getCanonicalPath(),coarse.getCanonicalPath(),latitude,longitude);
    if(packet==null || packet.length!=7) throw new IOException("Invalid preferred slope packet");
    var statuses=RasterStatus.values();
    int status=(int)packet[0],resolution=(int)packet[5],reason=(int)packet[6];
    if(status<0 || status>=statuses.length || (resolution!=30 && resolution!=90) ||
       (resolution==30 && reason!=0) || (resolution==90 && reason!=1 && reason!=2))
      throw new IOException("Invalid preferred slope source");
    var result=new PointSlope(statuses[status],packet[1],packet[2],packet[3],packet[4]);
    return new SourcedPointSlope(result,(resolution==30?fine:coarse).getName(),resolution,
        reason==0?null:statuses[reason]);
  }
  private static native double[] nativePreferredPointSlope(String fine,String coarse,
      double latitude,double longitude) throws IOException;

  public enum RasterLayer
  {
    SLOPE(0), ASPECT(1), HILLSHADE(2), SHADED_SLOPE(3), SHADED_ASPECT(4);
    private final int code;
    RasterLayer(int code) { this.code=code; }
    public int code() { return code; }
  }
  public record RasterLegendEntry(int value,int litArgb,int shadowArgb) {}
  /** Small pure value query; safe on UI thread, no storage/session lock. */
  public static java.util.List<RasterLegendEntry> rasterLegend(RasterLayer layer)
  {
    if(layer==null) throw new IllegalArgumentException("Missing legend layer");
    int[] packet=nativeRasterLegend(layer.code());
    if(packet==null || packet.length==0 || packet.length>27 || packet.length%3!=0)
      throw new IllegalStateException("Invalid raster legend");
    var result=new java.util.ArrayList<RasterLegendEntry>(packet.length/3);
    for(int i=0;i<packet.length;i+=3)
      result.add(new RasterLegendEntry(packet[i],packet[i+1],packet[i+2]));
    return java.util.List.copyOf(result);
  }
  private static native int[] nativeRasterLegend(int layer);

  public enum RasterStatus { AVAILABLE, NO_DATA, NO_TILE, UNSUPPORTED_GEOMETRY }
  public static final long FIXED_MAP_LIGHTING=Long.MIN_VALUE;
  public static boolean validSolarTime(long utcMs)
  { return utcMs>=-2209161600000L && utcMs<=4134758400000L; }
  public record RasterRequest(int zoom,int x,int y,int side,double azimuth,double elevation,long solarUtcMs)
  {
    public RasterRequest(int zoom,int x,int y,int side,double azimuth,double elevation)
    { this(zoom,x,y,side,azimuth,elevation,FIXED_MAP_LIGHTING); }
    public RasterRequest
    {
      if(zoom<0 || zoom>22 || side<1 || side>256 ||
          !(azimuth>=0 && azimuth<=360) || !(elevation>=0 && elevation<=90) ||
          (solarUtcMs!=FIXED_MAP_LIGHTING && !validSolarTime(solarUtcMs)))
        throw new IllegalArgumentException("Invalid raster request");
      int n=1<<zoom;
      if(x<0 || y<0 || x>=n || y>=n)
        throw new IllegalArgumentException("Invalid XYZ tile");
    }
  }
  /** Immutable straight-ARGB image and independent coverage status.
   * XYZ north-up. Render opacity and texture upload belong to the UI. */
  public static final class MapRaster
  {
    private static final RasterStatus[] STATUSES=RasterStatus.values();
    private final RasterRequest request;
    private final RasterLayer layer;
    private final Info info;
    private final int[] argb;
    private final byte[] status;
    private MapRaster(RasterRequest request,RasterLayer layer,Info info,int[] argb,byte[] status)
    { this.request=request;this.layer=layer;this.info=info;this.argb=argb;this.status=status; }
    public RasterRequest request() { return request; }
    public RasterLayer layer() { return layer; }
    public Info info() { return info; }
    public int[] copyArgb() { return argb.clone(); }
    private int index(int row,int column)
    {
      if(row<0 || column<0 || row>=request.side() || column>=request.side())
        throw new IndexOutOfBoundsException("Map raster pixel");
      return row*request.side()+column;
    }
    public int argbAt(int row,int column) { return argb[index(row,column)]; }
    public RasterStatus statusAt(int row,int column) { return STATUSES[status[index(row,column)]]; }
  }

  private static void checkRasterCancellation(java.util.function.BooleanSupplier stop)
      throws java.io.InterruptedIOException
  {
    if(Thread.currentThread().isInterrupted() || stop.getAsBoolean())
      throw new java.io.InterruptedIOException("Map raster cancelled");
  }

  public static final class Surface implements AutoCloseable
  {
    private long handle;
    private final Info info;
    private Surface(File directory,long cacheBytes) throws IOException
    {
      long opened=nativeOpenSurface(directory.getCanonicalPath(),cacheBytes);
      try
      {
        String[] meta=nativeInfo(opened);
        double[] spacing=nativeSpacing(opened,0,0);
        info=new Info(meta[0],meta[1],meta[2],new Spacing(spacing[0],spacing[1]));
        handle=opened;
      }
      catch(IOException | RuntimeException | Error failure)
      {
        nativeClose(opened);
        throw failure;
      }
    }
    private long requireOpen()
    {
      if(handle==0) throw new IllegalStateException("Closed DEM session");
      return handle;
    }
    public synchronized Info info() { requireOpen(); return info; }
    public synchronized Reading elevation(double latitude,double longitude) throws IOException
    {
      double[] result=nativeElevation(requireOpen(),latitude,longitude);
      Status status=switch((int)result[0])
      {
        case 0 -> Status.AVAILABLE;
        case 1 -> Status.NO_DATA;
        case 2 -> Status.NO_TILE;
        default -> throw new IOException("Unknown native terrain status");
      };
      return new Reading(status,result[1]);
    }
    public synchronized PointSlope pointSlope(double latitude,double longitude) throws IOException
    {
      double[] result=nativePointSlope(requireOpen(),latitude,longitude);
      RasterStatus status=switch((int)result[0])
      {
        case 0 -> RasterStatus.AVAILABLE;
        case 1 -> RasterStatus.NO_DATA;
        case 2 -> RasterStatus.NO_TILE;
        case 3 -> RasterStatus.UNSUPPORTED_GEOMETRY;
        default -> throw new IOException("Unknown slope status");
      };
      return new PointSlope(status,result[1],result[2],result[3],result[4]);
    }
    public synchronized Spacing spacingAt(double latitude,double longitude) throws IOException
    {
      double[] result=nativeSpacing(requireOpen(),latitude,longitude);
      return new Spacing(result[0],result[1]);
    }
    /** Worker-only. One lease for the complete tile, cancellation between
     * bounded eight-row JNI calls; no callback under the native mutex.
     * No partial bitmap escapes on error/cancellation. */
    public synchronized MapRaster mapRaster(RasterRequest request,RasterLayer layer,
        java.util.function.BooleanSupplier stop) throws IOException
    {
      if(request==null || layer==null || stop==null)
        throw new IllegalArgumentException("Missing map raster request");
      requireOpen();
      checkRasterCancellation(stop);
      int[] argb=new int[request.side()*request.side()];
      byte[] status=new byte[argb.length];
      int code=layer.code();
      for(int row=0;row<request.side();row+=8)
      {
        checkRasterCancellation(stop);
        nativeMapRasterRows(requireOpen(),request.zoom(),request.x(),request.y(),request.side(),
            row,Math.min(8,request.side()-row),request.azimuth(),request.elevation(),request.solarUtcMs(),code,argb,status);
      }
      checkRasterCancellation(stop);
      requireOpen();
      return new MapRaster(request,layer,info,argb,status);
    }
    public synchronized void verifyAll() throws IOException { nativeVerify(requireOpen()); }
    @Override public synchronized void close()
    {
      if(handle!=0) { nativeClose(handle);handle=0; }
    }
  }

  public static final class Geoid implements AutoCloseable
  {
    private long handle;
    private Geoid(File file) throws IOException
    { handle=nativeOpenGeoid(file.getCanonicalPath()); }
    public synchronized double orthometricHeight(double latitude,double longitude,
        double ellipsoidMeters) throws IOException
    {
      if(handle==0) throw new IllegalStateException("Closed geoid session");
      return nativeOrthometric(handle,latitude,longitude,ellipsoidMeters);
    }
    @Override public synchronized void close()
    {
      if(handle!=0) { nativeClose(handle);handle=0; }
    }
  }

  public static Surface openSurface(File directory,long cacheBytes) throws IOException
  {
    if(directory==null || cacheBytes<0 || cacheBytes>32L*1024*1024)
      throw new IllegalArgumentException("Invalid DEM session");
    return new Surface(directory,cacheBytes);
  }
  /** Complete contour viewport in one bounded independent native lease.
   * XYZ triples. The opaque value packet is consumed by Framework only.
   * Stop must be a nonblocking, non-reentrant cancellation predicate. */
  public static double[] contourFrame(File directory,int[] keys,int interval,boolean hachures,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    if(directory==null || keys==null || keys.length==0 || keys.length>96 || keys.length%3!=0 || stop==null)
      throw new IllegalArgumentException("Invalid contour viewport");
    checkRasterCancellation(stop);
    double[] packet=nativeContourFrame(directory.getCanonicalPath(),keys.clone(),interval,hachures,
        ()->Thread.currentThread().isInterrupted() || stop.getAsBoolean());
    checkRasterCancellation(stop);
    return packet;
  }
  private static native double[] nativeContourFrame(String directory,int[] keys,int interval,boolean hachures,
      java.util.function.BooleanSupplier stop) throws IOException;

  public static Geoid openGeoid(File file) throws IOException
  {
    if(file==null) throw new IllegalArgumentException("Missing geoid file");
    return new Geoid(file);
  }
  /** Import an already acquired immutable private TIFF, without a second
   * input copy or network request. Existing verified tile is not replaced.
   * Checkpoint executes on this worker; no callback after commit begins. */
  public static boolean importDownloadedTile(File directory,int south,int west,File input,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    if(directory==null || input==null || stop==null)
      throw new IllegalArgumentException("Missing DEM import");
    java.util.function.BooleanSupplier cancelled=()->Thread.currentThread().isInterrupted() || stop.getAsBoolean();
    if(cancelled.getAsBoolean()) throw new java.io.InterruptedIOException("DEM import cancelled");
    int result=nativeImportDownloadedTile(directory.getCanonicalPath(),south,west,
        input.getCanonicalPath(),cancelled);
    return switch(result)
    {
      case 0 -> true;
      case 1 -> false;
      case 2 -> throw new IOException("DEM publication outcome unknown; review local inventory");
      default -> throw new IOException("Unknown DEM import status");
    };
  }
  private static native int nativeImportDownloadedTile(String directory,int south,int west,String input,
      java.util.function.BooleanSupplier stop) throws IOException;
  private static native long nativeOpenSurface(String path,long cacheBytes) throws IOException;
  private static native long nativeOpenGeoid(String path) throws IOException;
  private static native String[] nativeInfo(long handle) throws IOException;
  private static native double[] nativeElevation(long handle,double latitude,double longitude) throws IOException;
  private static native double[] nativeDirectionalSlope(double maximumPercent,double uphillAzimuth,double travelAzimuth);
  private static native double[] nativePointSlope(long handle,double latitude,double longitude) throws IOException;
  private static native double[] nativeSpacing(long handle,double latitude,double longitude) throws IOException;
  private static native double nativeOrthometric(long handle,double latitude,double longitude,double meters) throws IOException;
  private static native void nativeMapRasterRows(long handle,int zoom,int x,int y,int side,
      int firstRow,int rowCount,double azimuth,double elevation,long solarUtcMs,int layer,int[] argb,byte[] status)
      throws IOException;
  private static native void nativeVerify(long handle) throws IOException;
  private static native void nativeClose(long handle);
}
