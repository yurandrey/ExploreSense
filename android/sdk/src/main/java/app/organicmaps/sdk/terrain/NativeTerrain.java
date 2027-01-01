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
  public enum RasterSource { UNAVAILABLE, PRIMARY, FALLBACK }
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
  /** Immutable projection snapshot, independent of DEM resources and handles.
   * Keep source provenance and generation with the analytical result owner.
   * Wire cells are bearing-major: visible=0, blocked=5, unknown=2 or 6. */
  public static final class ViewshedGrid
  {
    private final double latitude,longitude,radius;
    private final int bearings,rings;
    private final boolean observerAvailable;
    private final byte[] cells;
    public ViewshedGrid(double latitude,double longitude,double radius,int bearings,int rings,
        boolean observerAvailable,byte[] cells)
    {
      if(!(latitude>-90 && latitude<90) || !(longitude>=-180 && longitude<=180) ||
          !(radius>=0.002 && radius<=500000) || bearings<4 || bearings>720 ||
          rings<1 || rings>512 || !(radius/rings>=0.002) ||
          cells==null || cells.length!=bearings*rings)
        throw new IllegalArgumentException("Invalid viewshed projection grid");
      this.latitude=latitude;this.longitude=longitude;this.radius=radius;
      this.bearings=bearings;this.rings=rings;this.observerAvailable=observerAvailable;
      this.cells=cells.clone();
      for(byte cell:this.cells)
        if((cell!=0 && cell!=5 && cell!=2 && cell!=6) || (!observerAvailable && cell!=2))
          throw new IllegalArgumentException("Invalid viewshed cell");
    }
    /** Worker-only, straight ARGB north-up tile. No DEM reads or disk cache. */
    public int[] renderTile(int zoom,int x,int y,int side,java.util.function.BooleanSupplier stop)
        throws IOException
    {
      if(stop==null) throw new IllegalArgumentException("Missing viewshed cancellation");
      var request=new RasterRequest(zoom,x,y,side,315,45);
      checkRasterCancellation(stop);
      int[] pixels=nativeViewshedTile(latitude,longitude,radius,bearings,rings,observerAvailable,
          cells,request.zoom(),request.x(),request.y(),request.side(),
          ()->Thread.currentThread().isInterrupted() || stop.getAsBoolean());
      checkRasterCancellation(stop);
      if(pixels==null || pixels.length!=side*side) throw new IOException("Invalid viewshed tile packet");
      return pixels;
    }
  }
  private static native int[] nativeViewshedTile(double latitude,double longitude,double radius,
      int bearings,int rings,boolean observerAvailable,byte[] cells,int zoom,int x,int y,int side,
      java.util.function.BooleanSupplier stop) throws IOException;

  public static final long DEFAULT_RASTER_CACHE_BYTES=1024L*1024*1024;
  public static final long MAX_RASTER_CACHE_BYTES=16*DEFAULT_RASTER_CACHE_BYTES;
  public record RenderedRaster(int[] argb,boolean cacheHit) {}
  /** Render-only image; a private dedicated cache directory may be null.
   * Cache entries never replace the analytical MapRaster API. */
  public static RenderedRaster cachedRaster(File primary,File fallback,File cache,long limit,
      RasterRequest request,RasterLayer layer,java.util.function.BooleanSupplier stop) throws IOException
  {
    if(primary==null || request==null || layer==null || stop==null || limit<0 || limit>MAX_RASTER_CACHE_BYTES)
      throw new IllegalArgumentException("Invalid raster cache request");
    checkRasterCancellation(stop);
    String cachePath=null;
    if(cache!=null)
    {
      try { cachePath=cache.getCanonicalPath(); }
      catch(IOException | SecurityException ignored) {} // Optional cache.
    }
    var packet=nativeCachedRaster(primary.getCanonicalPath(),fallback==null?null:fallback.getCanonicalPath(),
        cachePath,limit,request.zoom(),request.x(),request.y(),request.side(),request.azimuth(),
        request.elevation(),request.solarUtcMs(),layer.code(),
        ()->Thread.currentThread().isInterrupted() || stop.getAsBoolean());
    checkRasterCancellation(stop);
    if(packet==null || packet.length!=1+request.side()*request.side() || (packet[0]!=0 && packet[0]!=1))
      throw new IOException("Invalid raster cache packet");
    return new RenderedRaster(java.util.Arrays.copyOfRange(packet,1,packet.length),packet[0]==1);
  }
  private static native int[] nativeCachedRaster(String primary,String fallback,String cache,long limit,
      int zoom,int x,int y,int side,double azimuth,double elevation,long utc,int layer,
      java.util.function.BooleanSupplier stop) throws IOException;
  /** Apply quota immediately. A reduced quota with no open inventory
   * discards old derived records rather than guessing their generation. */
  public static boolean resizeRasterCache(File cache,long limit,boolean reduced) throws IOException
  {
    if(cache==null || limit<0 || limit>MAX_RASTER_CACHE_BYTES)
      throw new IllegalArgumentException("Invalid raster cache limit");
    return nativeResizeRasterCache(cache.getCanonicalPath(),limit,reduced);
  }
  private static native boolean nativeResizeRasterCache(String cache,long limit,boolean reduced);
  public static boolean clearRasterCache(File cache) throws IOException
  {
    if(cache==null) return false;
    return nativeClearRasterCache(cache.getCanonicalPath());
  }
  private static native boolean nativeClearRasterCache(String cache);

  /** Immutable straight-ARGB image and independent coverage status.
   * XYZ north-up. Render opacity and texture upload belong to the UI. */
  public static final class MapRaster
  {
    private static final RasterStatus[] STATUSES=RasterStatus.values();
    private final RasterRequest request;
    private final RasterLayer layer;
    private final Info info,fallbackInfo;
    private final int[] argb;
    private final byte[] status,sources;
    private MapRaster(RasterRequest request,RasterLayer layer,Info info,Info fallbackInfo,
        int[] argb,byte[] status,byte[] sources)
    {
      this.request=request;this.layer=layer;this.info=info;this.fallbackInfo=fallbackInfo;
      this.argb=argb;this.status=status;this.sources=sources;
    }
    public RasterRequest request() { return request; }
    public RasterLayer layer() { return layer; }
    /** Primary candidate metadata, not necessarily every pixel's source. */
    public Info info() { return info; }
    public Info fallbackInfo() { return fallbackInfo; }
    public RasterSource sourceAt(int row,int column)
    {
      return switch(sources[index(row,column)])
      {
        case 0 -> RasterSource.UNAVAILABLE;
        case 1 -> RasterSource.PRIMARY;
        case 2 -> RasterSource.FALLBACK;
        default -> throw new IllegalStateException("Unknown raster provenance");
      };
    }
    public Info infoAt(int row,int column)
    {
      return switch(sourceAt(row,column))
      {
        case UNAVAILABLE -> null;
        case PRIMARY -> info;
        case FALLBACK -> fallbackInfo;
      };
    }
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
      byte[] status=new byte[argb.length],sources=new byte[argb.length];
      int code=layer.code();
      for(int row=0;row<request.side();row+=8)
      {
        checkRasterCancellation(stop);
        nativeMapRasterRows(requireOpen(),0,request.zoom(),request.x(),request.y(),request.side(),
            row,Math.min(8,request.side()-row),request.azimuth(),request.elevation(),request.solarUtcMs(),code,argb,status,sources);
      }
      checkRasterCancellation(stop);
      requireOpen();
      return new MapRaster(request,layer,info,null,argb,status,sources);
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
    private Geoid(long shared) { handle=shared; }
    /** Own another reference to this exact verified immutable grid.
     * No file I/O or copy of the raster; close each handle independently. */
    public synchronized Geoid share() throws IOException
    {
      if(handle==0) throw new IllegalStateException("Closed geoid session");
      return new Geoid(nativeShareGeoid(handle));
    }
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
  /** Two private temporary sessions, 16 MiB each, retained across all
   * row windows. No partial tile escapes. No callback under JNI mutex. */
  public static MapRaster preferredMapRaster(File fine,File coarse,RasterRequest request,
      RasterLayer layer,java.util.function.BooleanSupplier stop) throws IOException
  {
    if(fine==null || coarse==null || request==null || layer==null || stop==null)
      throw new IllegalArgumentException("Missing preferred raster request");
    checkRasterCancellation(stop);
    try(var primary=openSurface(fine,16L*1024*1024);
        var secondary=openSurface(coarse,16L*1024*1024))
    {
      int[] argb=new int[request.side()*request.side()];
      byte[] status=new byte[argb.length],sources=new byte[argb.length];
      for(int row=0;row<request.side();row+=8)
      {
        checkRasterCancellation(stop);
        nativeMapRasterRows(primary.requireOpen(),secondary.requireOpen(),request.zoom(),request.x(),
            request.y(),request.side(),row,Math.min(8,request.side()-row),request.azimuth(),
            request.elevation(),request.solarUtcMs(),layer.code(),argb,status,sources);
      }
      checkRasterCancellation(stop);
      return new MapRaster(request,layer,primary.info(),secondary.info(),argb,status,sources);
    }
  }

  /** Versioned profile value packet. Independent two-source leases
   * retained through native sampled inventory proof. Cancellation
   * predicate must be nonblocking and non-reentrant. */
  public static double[] preferredProfile(File fine,File coarse,double[] vertices,double step,
      long cachePerSource,java.util.function.BooleanSupplier stop) throws IOException
  {
    if(fine==null || coarse==null || vertices==null || vertices.length<4 ||
        vertices.length>40000 || vertices.length%2!=0 || stop==null ||
        !(step>0) || !Double.isFinite(step) || cachePerSource<0 || cachePerSource>16L*1024*1024)
      throw new IllegalArgumentException("Invalid profile request");
    checkRasterCancellation(stop);
    var packet=nativePreferredProfile(fine.getCanonicalPath(),coarse.getCanonicalPath(),
        vertices.clone(),step,cachePerSource,()->Thread.currentThread().isInterrupted() || stop.getAsBoolean());
    checkRasterCancellation(stop);
    return packet;
  }
  private static native double[] nativePreferredProfile(String fine,String coarse,double[] vertices,
      double step,long cachePerSource,java.util.function.BooleanSupplier stop) throws IOException;

  /** Complete contour viewport in one bounded independent native lease.
   * XYZ triples. The opaque value packet is consumed by Framework only.
   * Stop must be a nonblocking, non-reentrant cancellation predicate. */
  public static double[] contourFrame(File directory,int[] keys,int interval,boolean hachures,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    return contourFrame(directory,null,keys,interval,hachures,stop);
  }

  public static double[] contourFrame(File directory,File fallback,int[] keys,int interval,boolean hachures,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    if(directory==null || keys==null || keys.length==0 || keys.length>96 || keys.length%3!=0 || stop==null)
      throw new IllegalArgumentException("Invalid contour viewport");
    checkRasterCancellation(stop);
    double[] packet=nativeContourFrame(directory.getCanonicalPath(),fallback==null?null:fallback.getCanonicalPath(),
        keys.clone(),interval,hachures,
        ()->Thread.currentThread().isInterrupted() || stop.getAsBoolean());
    checkRasterCancellation(stop);
    return packet;
  }
  private static native double[] nativeContourFrame(String directory,String fallback,int[] keys,int interval,boolean hachures,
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
  /** Worker-only metadata preview or complete verification of a borrowed
   * seekable descriptor. The caller retains ownership. No installation. */
  public record ResourceArchiveSummary(long mapVersion,int regionCount,int resourceCount,
      long payloadBytes,boolean payloadVerified,String manifestSha256) {}
  public static ResourceArchiveSummary inspectResourceArchive(int fd,boolean verify,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    if(fd<0 || stop==null) throw new IllegalArgumentException("Invalid archive document");
    java.util.function.BooleanSupplier cancelled=()->Thread.currentThread().isInterrupted() || stop.getAsBoolean();
    if(cancelled.getAsBoolean()) throw new java.io.InterruptedIOException("Archive inspection cancelled");
    long[] values=nativeInspectResourceArchive(fd,verify,cancelled);
    if(cancelled.getAsBoolean()) throw new java.io.InterruptedIOException("Archive inspection cancelled");
    if(values==null || values.length!=36) throw new IOException("Invalid archive summary");
    StringBuilder digest=new StringBuilder(64);
    for(int i=4;i<values.length;i++)
    {
      if(values[i]<0 || values[i]>255) throw new IOException("Invalid archive digest");
      digest.append("0123456789abcdef".charAt((int)values[i]>>>4));
      digest.append("0123456789abcdef".charAt((int)values[i]&15));
    }
    return new ResourceArchiveSummary(values[0],Math.toIntExact(values[1]),Math.toIntExact(values[2]),
        values[3],verify,digest.toString());
  }
  private static native long[] nativeInspectResourceArchive(int fd,boolean verify,
      java.util.function.BooleanSupplier stop) throws IOException;

  public record ArchiveRegion(int index,String id,String name) {}
  public enum ArchiveProduct { MAP, GLO30, GLO90 }
  public record MissingArchiveProduct(int region,ArchiveProduct product) {}
  public record RegionalArchiveSelection(String manifestSha256,long payloadBytes,
      java.util.List<Integer> maps,java.util.List<Integer> dem30,java.util.List<Integer> dem90,
      int dem30Metadata,int dem90Metadata,java.util.List<MissingArchiveProduct> missing)
  {
    public RegionalArchiveSelection
    {
      maps=java.util.List.copyOf(maps);
      dem30=java.util.List.copyOf(dem30);
      dem90=java.util.List.copyOf(dem90);
      missing=java.util.List.copyOf(missing);
    }
  }

  private static byte[] archivePin(String pin)
  {
    if(pin==null || !pin.matches("[0-9a-f]{64}"))
      throw new IllegalArgumentException("Invalid archive manifest pin");
    byte[] digest=new byte[32];
    for(int i=0;i<digest.length;i++) digest[i]=(byte)Integer.parseInt(pin.substring(i*2,i*2+2),16);
    return digest;
  }

  private static String archiveRegionText(java.nio.ByteBuffer data) throws IOException
  {
    if(data.remaining()<4) throw new IOException("Truncated archive region");
    int size=data.getInt();
    if(size<=0 || size>512 || size>data.remaining()) throw new IOException("Invalid archive region text");
    byte[] bytes=new byte[size];
    data.get(bytes);
    return java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
  }

  /** List region IDs/names in reviewed manifest order, not device catalog order.
   * Standard UTF-8; metadata only. Caller owns descriptor. */
  public static java.util.List<ArchiveRegion> archiveRegions(int fd,String pin,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    if(fd<0 || stop==null) throw new IllegalArgumentException("Invalid archive document");
    byte[] digest=archivePin(pin);
    java.util.function.BooleanSupplier cancelled=()->Thread.currentThread().isInterrupted() || stop.getAsBoolean();
    if(cancelled.getAsBoolean()) throw new java.io.InterruptedIOException("Archive region review cancelled");
    byte[] bytes=nativeArchiveRegions(fd,digest,cancelled);
    if(bytes==null || bytes.length<4 || bytes.length>64*1024*1024)
      throw new IOException("Invalid archive region response");
    var data=java.nio.ByteBuffer.wrap(bytes);
    int count=data.getInt();
    if(count<0 || count>65536 || count>data.remaining()/10)
      throw new IOException("Invalid archive region count");
    var regions=new java.util.ArrayList<ArchiveRegion>(count);
    for(int i=0;i<count;i++)
    {
      if(cancelled.getAsBoolean()) throw new java.io.InterruptedIOException("Archive region review cancelled");
      regions.add(new ArchiveRegion(i,archiveRegionText(data),archiveRegionText(data)));
    }
    if(data.hasRemaining()) throw new IOException("Trailing archive region response");
    return java.util.List.copyOf(regions);
  }
  private static native byte[] nativeArchiveRegions(int fd,byte[] pin,
      java.util.function.BooleanSupplier stop) throws IOException;

  /** Select explicit products from reviewed archive regions. Result contains
   * canonical record indices for later pinned import, not verified payloads. */
  public static RegionalArchiveSelection selectArchiveRegions(int fd,String pin,int[] regions,
      boolean maps,boolean fine,boolean coarse,java.util.function.BooleanSupplier stop) throws IOException
  {
    if(fd<0 || stop==null || regions==null || regions.length==0 || regions.length>65536 ||
        (!maps && !fine && !coarse))
      throw new IllegalArgumentException("Invalid archive regional selection");
    byte[] digest=archivePin(pin);
    int[] selection=regions.clone();
    for(int i=0;i<selection.length;i++)
      if(selection[i]<0 || selection[i]>=65536 || (i>0 && selection[i-1]>=selection[i]))
        throw new IllegalArgumentException("Invalid archive region index");
    java.util.function.BooleanSupplier cancelled=()->Thread.currentThread().isInterrupted() || stop.getAsBoolean();
    if(cancelled.getAsBoolean()) throw new java.io.InterruptedIOException("Archive selection cancelled");
    long[] values=nativeSelectArchiveRegions(fd,digest,selection,maps,fine,coarse,cancelled);
    if(cancelled.getAsBoolean()) throw new java.io.InterruptedIOException("Archive selection cancelled");
    if(values==null || values.length<7 || values[0]<0 || values[0]>16L*1024*1024*1024*1024 ||
        values[1]<0 || values[2]<0 || values[3]<0 || values[1]>262144 ||
        values[2]>262144 || values[3]>262144 || values[1]+values[2]+values[3]>262144 ||
        values[4]<-1 || values[4]>=262144 || values[5]<-1 || values[5]>=262144 ||
        values[6]<0 || values[6]>3L*selection.length ||
        values.length!=7+values[1]+values[2]+values[3]+2*values[6] ||
        (values[2]==0)!=(values[4]==-1) || (values[3]==0)!=(values[5]==-1) ||
        (!maps && values[1]!=0) || (!fine && values[2]!=0) || (!coarse && values[3]!=0))
      throw new IOException("Invalid archive selection response");
    int pos=7;
    var lists=new java.util.ArrayList<java.util.List<Integer>>(3);
    int previous=-1;
    for(int group=1;group<=3;group++)
    {
      var list=new java.util.ArrayList<Integer>((int)values[group]);
      for(int i=0;i<values[group];i++)
      {
        long index=values[pos++];
        if(index<=previous || index>=262144) throw new IOException("Invalid archive record index");
        previous=(int)index;
        list.add(previous);
      }
      lists.add(list);
    }
    if((values[4]!=-1 && values[4]<=previous) || (values[5]!=-1 && values[5]<=previous) ||
        (values[4]!=-1 && values[5]!=-1 && values[4]>=values[5]))
      throw new IOException("Invalid archive metadata index");
    var missing=new java.util.ArrayList<MissingArchiveProduct>((int)values[6]);
    int lastRegion=-1,lastProduct=0;
    for(int i=0;i<values[6];i++)
    {
      long region=values[pos++],kind=values[pos++];
      if(region<0 || region>=65536 || kind<1 || kind>3 ||
          java.util.Arrays.binarySearch(selection,(int)region)<0 ||
          region<lastRegion || (region==lastRegion && kind<=lastProduct) ||
          (kind==1 && !maps) || (kind==2 && !fine) || (kind==3 && !coarse))
        throw new IOException("Invalid missing archive product");
      lastRegion=(int)region;lastProduct=(int)kind;
      missing.add(new MissingArchiveProduct(lastRegion,ArchiveProduct.values()[lastProduct-1]));
    }
    return new RegionalArchiveSelection(pin,values[0],lists.get(0),lists.get(1),lists.get(2),
        (int)values[4],(int)values[5],missing);
  }
  private static native long[] nativeSelectArchiveRegions(int fd,byte[] pin,int[] regions,
      boolean maps,boolean fine,boolean coarse,java.util.function.BooleanSupplier stop) throws IOException;

  /** Import one explicitly selected encoded tile from a freshly opened
   * document. Pin the reviewed manifest; verify selected payload and model.
   * Return only after publication or verified repeat. No postcommit cancel. */
  public static boolean importArchiveTile(File directory,int fd,int south,int west,boolean fine,
      String manifestSha256,java.util.function.BooleanSupplier stop) throws IOException
  {
    if(directory==null || fd<0 || stop==null || manifestSha256==null ||
        !manifestSha256.matches("[0-9a-f]{64}"))
      throw new IllegalArgumentException("Invalid archive tile review");
    byte[] digest=new byte[32];
    for(int i=0;i<digest.length;i++)
      digest[i]=(byte)Integer.parseInt(manifestSha256.substring(i*2,i*2+2),16);
    java.util.function.BooleanSupplier cancelled=()->Thread.currentThread().isInterrupted() || stop.getAsBoolean();
    if(cancelled.getAsBoolean()) throw new java.io.InterruptedIOException("Archive tile import cancelled");
    int result=nativeImportArchiveTile(directory.getCanonicalPath(),fd,south,west,fine,digest,cancelled);
    return switch(result)
    {
      case 0 -> true;
      case 1 -> false;
      case 2 -> throw new IOException("DEM publication outcome unknown; review local inventory");
      default -> throw new IOException("Unknown archive import status");
    };
  }
  private static native int nativeImportArchiveTile(String directory,int fd,int south,int west,boolean fine,
      byte[] pin,java.util.function.BooleanSupplier stop) throws IOException;

  public enum ArchiveBatchState { COMPLETE, CANCELLED, FAILED, UNKNOWN_OUTCOME }
  public record ArchiveBatchResult(ArchiveBatchState state,int stoppedAt,
      java.util.List<Integer> published,java.util.List<Integer> verifiedExisting)
  {
    public ArchiveBatchResult
    {
      published=java.util.List.copyOf(published);
      verifiedExisting=java.util.List.copyOf(verifiedExisting);
    }
  }

  /** Worker-only one-product batch. Indices refer to the pinned canonical
   * manifest, strictly increasing. Preflight failure throws before writes;
   * later failure/cancellation returns the completed prefix and stop index.
   * The cancellation supplier must be nonblocking, nonthrowing and must
   * not reenter terrain services. Never cancel after native publication. */
  public static ArchiveBatchResult importArchiveBatch(File directory,int fd,int[] indices,
      String manifestSha256,java.util.function.BooleanSupplier stop) throws IOException
  {
    if(directory==null || fd<0 || stop==null || indices==null ||
        indices.length==0 || indices.length>180*360 || manifestSha256==null ||
        !manifestSha256.matches("[0-9a-f]{64}"))
      throw new IllegalArgumentException("Invalid archive batch review");
    int[] selection=indices.clone();
    for(int i=0;i<selection.length;i++)
      if(selection[i]<0 || (i>0 && selection[i-1]>=selection[i]))
        throw new IllegalArgumentException("Invalid archive batch indices");
    byte[] digest=new byte[32];
    for(int i=0;i<digest.length;i++)
      digest[i]=(byte)Integer.parseInt(manifestSha256.substring(i*2,i*2+2),16);
    java.util.function.BooleanSupplier cancelled=()->Thread.currentThread().isInterrupted() || stop.getAsBoolean();
    if(cancelled.getAsBoolean()) throw new java.io.InterruptedIOException("Archive batch cancelled");
    int[] values=nativeImportArchiveBatch(directory.getCanonicalPath(),fd,selection,digest,cancelled);
    if(values==null || values.length!=selection.length+4 || values[0]<0 || values[0]>3 ||
        values[2]<0 || values[3]<0 || values[2]>selection.length ||
        values[3]>selection.length-values[2])
      throw new IOException("Invalid archive batch result; review local inventory");
    int completed=values[2]+values[3];
    if((values[0]==0 && (completed!=selection.length || values[1]!=-1)) ||
        (values[0]!=0 && (completed>=selection.length || values[1]!=selection[completed])))
      throw new IOException("Invalid archive batch completion; review local inventory");
    var published=new java.util.ArrayList<Integer>(values[2]);
    var existing=new java.util.ArrayList<Integer>(values[3]);
    var seen=new java.util.BitSet(completed);
    for(int i=0;i<completed;i++)
    {
      int index=values[4+i];
      int pos=java.util.Arrays.binarySearch(selection,0,completed,index);
      if(pos<0 || seen.get(pos))
        throw new IOException("Invalid archive batch prefix; review local inventory");
      seen.set(pos);
      (i<values[2]?published:existing).add(index);
    }
    return new ArchiveBatchResult(ArchiveBatchState.values()[values[0]],values[1],published,existing);
  }
  private static native int[] nativeImportArchiveBatch(String directory,int fd,int[] indices,
      byte[] pin,java.util.function.BooleanSupplier stop) throws IOException;

  private static native int nativeImportDownloadedTile(String directory,int south,int west,String input,
      java.util.function.BooleanSupplier stop) throws IOException;
  private static native long nativeOpenSurface(String path,long cacheBytes) throws IOException;
  /** Read the pinned uncompressed resource directly inside an immutable APK. */
  public static Geoid openBundledGeoid(File apk,long offset,long length) throws IOException
  {
    if(apk==null || offset<0 || length!=18671480L)
      throw new IllegalArgumentException("Invalid bundled geoid range");
    return new Geoid(nativeOpenBundledGeoid(apk.getCanonicalPath(),offset,length));
  }
  private static native long nativeOpenBundledGeoid(String apk,long offset,long length) throws IOException;
  private static native long nativeOpenGeoid(String path) throws IOException;
  private static native long nativeShareGeoid(long handle) throws IOException;
  private static native String[] nativeInfo(long handle) throws IOException;
  private static native double[] nativeElevation(long handle,double latitude,double longitude) throws IOException;
  private static native double[] nativeDirectionalSlope(double maximumPercent,double uphillAzimuth,double travelAzimuth);
  private static native double[] nativePointSlope(long handle,double latitude,double longitude) throws IOException;
  private static native double[] nativeSpacing(long handle,double latitude,double longitude) throws IOException;
  private static native double nativeOrthometric(long handle,double latitude,double longitude,double meters) throws IOException;
  private static native void nativeMapRasterRows(long handle,long fallback,int zoom,int x,int y,int side,
      int firstRow,int rowCount,double azimuth,double elevation,long solarUtcMs,int layer,int[] argb,
      byte[] status,byte[] sources)
      throws IOException;
  private static native void nativeVerify(long handle) throws IOException;
  private static native void nativeClose(long handle);
}
