package app.organicmaps.terrain;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Application-side DEM access. All callers must run disk operations off the
 * main thread. Use the shared serial executor; no automatic network work. */
public final class TerrainData
{
  private static final ExecutorService WORKER=Executors.newSingleThreadExecutor();
  private static final String PREFS="exploresense_terrain",SELECTED="selected_dataset";
  private static final long MAX_TIFF_BYTES=128L*1024*1024;
  private static boolean calculating;
  private static boolean archiveReading;
  // Process-local revision of cooperative DEM mutations. Odd while any
  // mutation may be in progress, even after success OR partial failure.
  // Read without the storage monitor on the UI thread.
  private static volatile long renderRevision=2;
  public static long renderRevision() { return renderRevision; }
  private static void beginRenderMutation()
  {
    if(archiveReading || (renderRevision&1)!=0 || renderRevision>Long.MAX_VALUE-2)
      throw new IllegalStateException("DEM mutation epoch");
    renderRevision++;
  }
  private static void endRenderMutation() { renderRevision++; }
  private TerrainData() {}

  public static void execute(Runnable task) { WORKER.execute(task); }

  private static SharedPreferences preferences(Context context)
  { return context.getSharedPreferences(PREFS,Context.MODE_PRIVATE); }

  private static final String CACHE_PREFS="exploresense_local_terrain_cache";
  private static final String CACHE_LIMIT="limit_mib";
  public static final int DEFAULT_CACHE_MIB=1024,MAX_CACHE_MIB=16384;
  private static final long MIB=1024L*1024;
  private static SharedPreferences cachePreferences(Context context)
  { return context.getSharedPreferences(CACHE_PREFS,Context.MODE_PRIVATE); }
  public static int rasterCacheLimitMiB(Context context)
  {
    try
    {
      int value=cachePreferences(context).getInt(CACHE_LIMIT,DEFAULT_CACHE_MIB);
      return value>=0 && value<=MAX_CACHE_MIB?value:DEFAULT_CACHE_MIB;
    }
    catch(ClassCastException failure) { return DEFAULT_CACHE_MIB; }
  }
  private static File rasterCacheDirectory(Context context,boolean create) throws IOException
  {
    File root=new File(context.getCacheDir().getCanonicalFile(),"exploresense-derived-terrain");
    if(!root.equals(root.getCanonicalFile())) throw new IOException("Aliased terrain cache");
    if(!root.exists() && !create) return null;
    if(!root.isDirectory() && (!create || !root.mkdir()))
      throw new IOException("Terrain cache directory unavailable");
    return root;
  }
  /** Called on the serial storage worker; no DEM revision or network work.
   * Apply storage change before persisting new quota. On error the old
   * setting is retained (some disposable entries may have been evicted). */
  public static synchronized void setRasterCacheLimitMiB(Context context,int mib) throws IOException
  {
    if(mib<0 || mib>MAX_CACHE_MIB) throw new IllegalArgumentException("Terrain cache limit");
    if(calculating) throw new IllegalStateException("DEM calculation in progress");
    int previous=rasterCacheLimitMiB(context);
    File root=rasterCacheDirectory(context,false);
    if(root!=null && !app.organicmaps.sdk.terrain.NativeTerrain.resizeRasterCache(root,mib*MIB,mib<previous))
      throw new IOException("Cannot resize terrain cache");
    if(!cachePreferences(context).edit().putInt(CACHE_LIMIT,mib).commit())
    {
      // SharedPreferences can update memory even on failed disk commit.
      cachePreferences(context).edit().putInt(CACHE_LIMIT,previous).commit();
      throw new IOException("Cannot persist terrain cache limit");
    }
  }
  public static synchronized void clearRasterCache(Context context) throws IOException
  {
    if(calculating) throw new IllegalStateException("DEM calculation in progress");
    File root=rasterCacheDirectory(context,false);
    if(root!=null && !app.organicmaps.sdk.terrain.NativeTerrain.clearRasterCache(root))
      throw new IOException("Cannot clear terrain cache");
  }

  public enum MapDownloadMode
  {
    OFF, GLO30, GLO90;

    public TerrainDownload.Provider provider()
    {
      return switch(this)
      {
        case OFF -> null;
        case GLO30 -> TerrainDownload.Provider.GLO30;
        case GLO90 -> TerrainDownload.Provider.GLO90;
      };
    }
  }

  private static final String MAP_MODE="map_download_mode";

  public static MapDownloadMode mapDownloadMode(Context context)
  {
    try { return MapDownloadMode.valueOf(preferences(context).getString(MAP_MODE,"OFF")); }
    catch(IllegalArgumentException | ClassCastException e) { return MapDownloadMode.OFF; }
  }

  /** This policy only changes future explicit download requests.
   * It never changes the active calculation source or starts a transfer. */
  public static void setMapDownloadMode(Context context,MapDownloadMode mode) throws IOException
  {
    if(mode==null) throw new IllegalArgumentException("Missing terrain download policy");
    if(!preferences(context).edit().putString(MAP_MODE,mode.name()).commit())
      throw new IOException("Cannot persist terrain download policy");
  }

  public static String selectedId(Context context)
  { return preferences(context).getString(SELECTED,null); }

  private static TerrainCatalog catalog(Context context) throws IOException
  {
    File root=new File(context.getFilesDir().getCanonicalFile(),"terrain-datasets");
    if(!root.isDirectory() && !root.mkdir()) throw new IOException("DEM directory unavailable");
    if(!root.getCanonicalFile().equals(root)) throw new IOException("Aliased DEM directory");
    return TerrainCatalog.production(root);
  }

  /** Worker-only archive read reservation. Never hold the TerrainData
   * monitor across provider I/O or callbacks. No mutation epoch for a
   * read; competing mutations fail before advancing the render revision.
   * Do not create a missing dataset/root on an export request. */
  static <T> T withArchiveSources(Context context,boolean fine,boolean coarse,
      TerrainCatalog.ArchiveRead<T> read) throws IOException
  {
    if(context==null || read==null || (!fine && !coarse))
      throw new IllegalArgumentException("Missing DEM archive request");
    if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper())
      throw new IllegalStateException("Review/export DEM on worker");
    synchronized(TerrainData.class)
    {
      if(archiveReading || calculating || (renderRevision&1)!=0)
        throw new IllegalStateException("DEM catalog operation in progress");
      archiveReading=true;
    }
    try
    {
      File root=new File(context.getFilesDir().getCanonicalFile(),"terrain-datasets");
      if(!root.getCanonicalFile().equals(root) || !root.isDirectory())
        throw new IOException("DEM catalog directory unavailable");
      return TerrainCatalog.production(root).withArchiveSources(fine,coarse,read);
    }
    finally {synchronized(TerrainData.class) {archiveReading=false;}}
  }

  public record Inventory(String selected,List<TerrainCatalog.Entry> entries,long usableBytes,GeoidData.State geoid)
  { public Inventory { entries=List.copyOf(entries); } }

  public static synchronized Inventory inventory(Context context) throws IOException
  {
    return new Inventory(selectedId(context),catalog(context).list(),context.getFilesDir().getUsableSpace(),GeoidData.state(context));
  }

  public static synchronized void select(Context context,String id) throws IOException
  {
    beginRenderMutation();
    try
    {
      if(calculating) throw new IllegalStateException("DEM calculation in progress");
      if(id!=null) catalog(context).select(id);
      var editor=preferences(context).edit();
      if(id==null) editor.remove(SELECTED); else editor.putString(SELECTED,id);
      if(!editor.commit()) throw new IOException("Cannot persist DEM selection");
    }
    finally { endRenderMutation(); }
  }

  public static synchronized TerrainCatalog.Dataset createCopernicus(Context context,String id,
      CopernicusStore.Description description) throws IOException
  {
    beginRenderMutation();
    try
    {
      if(TerrainDownload.reservedId(id)) throw new IOException("Reserved terrain download dataset ID");
      return catalog(context).createCopernicus(id,description);
    }
    finally { endRenderMutation(); }
  }

  public static synchronized void verify(Context context,String id) throws IOException
  { catalog(context).verify(id); }

  public static synchronized int discardInterrupted(Context context,String id) throws IOException
  {
    beginRenderMutation();
    try
    { return catalog(context).discardInterruptedImports(id);
    }
    finally { endRenderMutation(); }
  }

  public static synchronized TerrainCoverage.Plan plan(Context context,String id,
      TerrainRegion region,TerrainCoverage.Purpose purpose) throws IOException
  { return catalog(context).plan(id,region,purpose); }

  /** Explicit Copernicus TIFF SAF import into a bounded seekable scratch file.
   * No retained URI permission and no provider filename trust. */
  public static synchronized boolean importTile(Context context,String id,
      TerrainCatalog.Format format,TerrainTileKey key,Uri uri) throws IOException
  {
    beginRenderMutation();
    try
    {
      if(format==null || key==null || uri==null) throw new IllegalArgumentException("Missing DEM import");
      if(format==TerrainCatalog.Format.HGT) throw new IOException("Legacy HGT import is disabled");
      if(TerrainDownload.reservedId(id)) throw new IOException("Use the built-in provider downloader for this dataset");
      var catalog=catalog(context);
      var dataset=catalog.select(id);
      if(dataset.format()!=format) throw new IOException("DEM dataset format changed");
      try(InputStream in=context.getContentResolver().openInputStream(uri))
      {
        if(in==null) throw new IOException("Cannot open DEM document");
        File stage=File.createTempFile("dem-input-",".tif",context.getCacheDir());
        try
        {
          long size=0;
          byte[] buffer=new byte[32768];
          try(var out=new FileOutputStream(stage))
          {
            for(int n;(n=in.read(buffer))!=-1;)
            {
              if(Thread.currentThread().isInterrupted())
                throw new java.io.InterruptedIOException("DEM import cancelled");
              if(n==0) throw new IOException("DEM document stream stalled");
              size+=n;
              if(size>MAX_TIFF_BYTES) throw new IOException("DEM input too large");
              out.write(buffer,0,n);
            }
          }
          return catalog.importCopernicus(id,key,stage);
        }
        finally { if(stage.exists() && !stage.delete()) android.util.Log.w("TerrainData","DEM scratch cleanup failed"); }
      }
    }
    finally { endRenderMutation(); }
  }

  /** Worker-only selected archive tile import. Invalidate render and
   * derived results on every attempted mutation, including uncertain commit. */
  public static synchronized boolean importArchiveTile(Context context,String id,TerrainTileKey key,
      Uri uri,String manifestSha256,java.util.function.BooleanSupplier stop) throws IOException
  {
    if(key==null || stop==null) throw new IllegalArgumentException("Missing archive tile selection");
    beginRenderMutation();
    try
    {
      return ResourceArchiveDocuments.importTile(context,uri,catalog(context),id,key,manifestSha256,stop);
    }
    finally { endRenderMutation(); }
  }

  /** Worker-only batch; one mutation epoch for the entire selection. */
  public static synchronized app.organicmaps.sdk.terrain.NativeTerrain.ArchiveBatchResult importArchiveBatch(
      Context context,String id,int[] indices,Uri uri,String manifestSha256,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    if(indices==null || stop==null) throw new IllegalArgumentException("Missing archive batch selection");
    int[] selection=indices.clone();
    beginRenderMutation();
    try
    {
      return ResourceArchiveDocuments.importBatch(context,uri,catalog(context),id,selection,manifestSha256,stop);
    }
    finally { endRenderMutation(); }
  }

  public static synchronized TerrainDownload.Review prepareDownload(Context context,
      TerrainDownload.Provider provider,TerrainRegion region,long budget) throws IOException
  { return TerrainDownload.prepare(catalog(context),provider,region,budget); }

  public static synchronized TerrainDownload.Review prepareDownload(Context context,
      TerrainDownload.Provider provider,List<TerrainRegion> regions,long budget) throws IOException
  { return TerrainDownload.prepare(catalog(context),provider,regions,budget); }

  public static synchronized TerrainDownload.Result download(Context context,TerrainDownload.Review review,
      TerrainDownload.Progress progress,java.util.function.BooleanSupplier stop) throws IOException
  {
    beginRenderMutation();
    try
    {
      if(calculating) throw new IllegalStateException("DEM calculation in progress");
      app.organicmaps.sdk.util.ExploreNetworkPolicy.requireAllowed(
          app.organicmaps.sdk.util.ExploreNetworkPolicy.Purpose.DOWNLOAD);
      return TerrainDownload.download(catalog(context),review,context.getCacheDir(),
          TerrainData::openDownload,progress,stop);
    }
    finally { endRenderMutation(); }
  }

  public static synchronized TerrainDownload.Review prepareRouteDownload(Context context,String expectedId,
      TerrainDownload.Provider provider,List<TerrainGeometry.Point> vertices,double radiusMeters,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    requireRouteSelection(context,expectedId);
    return RouteTerrainDownload.prepare(catalog(context),expectedId,provider,vertices,radiusMeters,stop);
  }

  private static void requireRouteSelection(Context context,String expectedId) throws IOException
  {
    if(!java.util.Objects.equals(expectedId,selectedId(context)))
      throw new IOException("Terrain selection changed");
  }

  /** Recheck selection and exact reviewed route plan before opening network.
   * Keep the selected dataset unchanged, even for an initially empty selection. */
  public static synchronized TerrainDownload.Result downloadRoute(Context context,String expectedId,
      List<TerrainGeometry.Point> vertices,double radiusMeters,TerrainDownload.Review review,
      TerrainDownload.Progress progress,java.util.function.BooleanSupplier stop) throws IOException
  {
    if(!review.equals(prepareRouteDownload(context,expectedId,review.provider(),vertices,radiusMeters,stop)))
      throw new IOException("Route DEM coverage changed; review again");
    return download(context,review,progress,stop);
  }

  /** Separate explicit user action, never a side effect of download. */
  public static synchronized void selectRouteSource(Context context,String expectedId,
      TerrainDownload.Provider provider) throws IOException
  {
    requireRouteSelection(context,expectedId);
    if(expectedId!=null && !expectedId.equals(provider.id()))
      throw new IOException("Route source selection changed");
    select(context,provider.id());
  }

  /** Dedicated HTTPS resource transport; no redirects, arbitrary hosts,
   * identifiers, credentials, query strings or network metadata uploads. */
  private static InputStream openDownload(java.net.URL url) throws IOException
  {
    String host=url.getHost();
    if(!"https".equals(url.getProtocol()) ||
        !("copernicus-dem-30m.s3.amazonaws.com".equals(host) ||
          "copernicus-dem-90m.s3.amazonaws.com".equals(host)) ||
        url.getPort()!=-1 || url.getQuery()!=null || url.getRef()!=null || url.getUserInfo()!=null)
      throw new IOException("Unapproved terrain download URL");
    String code=host.startsWith("copernicus-dem-30m")?"10":"30";
    String path=url.getPath();
    if(!"/tileList.txt".equals(path) && !path.matches("/(Copernicus_DSM_COG_"+code+
        "_[NS][0-9]{2}_00_[EW][0-9]{3}_00_DEM)/\\1\\.tif"))
      throw new IOException("Unapproved terrain resource path");
    var connection=(javax.net.ssl.HttpsURLConnection)url.openConnection();
    connection.setInstanceFollowRedirects(false);
    connection.setConnectTimeout(15000);connection.setReadTimeout(30000);
    connection.setUseCaches(false);
    connection.setRequestMethod("GET");
    connection.setRequestProperty("Accept-Encoding","identity");
    connection.setRequestProperty("User-Agent","ExploreSense");
    var monitor=app.organicmaps.sdk.util.NetworkActivityMonitor.attempt(url,
        app.organicmaps.sdk.util.NetworkActivityMonitor.Kind.MAP_FILE,true);
    try
    {
      app.organicmaps.sdk.util.ExploreNetworkPolicy.register(connection,
          app.organicmaps.sdk.util.ExploreNetworkPolicy.Purpose.DOWNLOAD);
      int status=connection.getResponseCode();
      monitor.response(status);
      if(status!=200) throw new IOException("Terrain download HTTP "+status);
      String encoding=connection.getContentEncoding();
      if(encoding!=null && !"identity".equalsIgnoreCase(encoding))
        throw new IOException("Unexpected terrain response encoding");
      String length=connection.getHeaderField("Content-Length");
      long expected=length==null?-1:Long.parseLong(length);
      if(expected==0 || expected<-1 || expected>TerrainDownload.MAX_FILE)
        throw new IOException("Invalid terrain response length");
      return new java.io.FilterInputStream(connection.getInputStream())
      {
        long received;
        private void count(int n) throws IOException
        {
          if(n>0) { received+=n;monitor.received(n); }
          if(expected>=0 && (received>expected || n<0 && received!=expected))
            throw new IOException("Incomplete terrain response");
        }
        @Override public int read(byte[] b,int off,int len) throws IOException
        { int n=in.read(b,off,len);count(n);return n; }
        @Override public int read() throws IOException
        { int value=in.read();count(value<0?-1:1);return value; }
        @Override public void close() throws IOException
        {
          try { super.close(); }
          finally
          {
            app.organicmaps.sdk.util.ExploreNetworkPolicy.unregister(connection);
            connection.disconnect();
          }
        }
      };
    }
    catch(IOException | RuntimeException e)
    {
      app.organicmaps.sdk.util.ExploreNetworkPolicy.unregister(connection);
      connection.disconnect();throw e;
    }
  }

  /** Bind the requested profile to the explicitly selected dataset before reading. */
  public static synchronized RouteTerrainProfile.Result routeProfile(Context context,String expectedId,
      List<TerrainGeometry.Point> vertices,java.util.function.BooleanSupplier stop) throws IOException
  {
    if(!java.util.Objects.equals(expectedId,selectedId(context)))
      throw new IOException("Terrain selection changed");
    if(stop.getAsBoolean()) throw new java.io.InterruptedIOException("Route profile cancelled");
    if(expectedId==null) return RouteTerrainProfile.noSelection();
    // Legacy Float32 Copernicus tiles can exceed 16 MiB. Keep a single
    // full tile cacheable; new block storage remains bounded by the same budget.
    var catalog=catalog(context);
    catalog.select(expectedId);
    calculating=true;
    try { return catalog.routeProfile(64L*1024*1024,vertices,stop); }
    finally { calculating=false; }
  }

  /** Worker entry point for future map layer renderer, bound to an
   * explicitly selected dataset. No default selection or network. */
  public static synchronized app.organicmaps.sdk.terrain.NativeTerrain.MapRaster mapRaster(
      Context context,String expectedId,
      app.organicmaps.sdk.terrain.NativeTerrain.RasterRequest request,
      app.organicmaps.sdk.terrain.NativeTerrain.RasterLayer layer,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    if(expectedId==null || !expectedId.equals(selectedId(context)))
      throw new IOException("Terrain selection changed");
    var catalog=catalog(context);
    catalog.select(expectedId);
    calculating=true;
    try { return catalog.mapRaster(request,layer,stop); }
    finally { calculating=false; }
  }

  static synchronized app.organicmaps.sdk.terrain.NativeTerrain.RenderedRaster renderTile(
      Context context,String id,long revision,
      app.organicmaps.sdk.terrain.NativeTerrain.RasterRequest request,
      app.organicmaps.sdk.terrain.NativeTerrain.RasterLayer layer,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    if((revision&1)!=0 || revision!=renderRevision || stop.getAsBoolean())
      throw new java.io.InterruptedIOException("Obsolete terrain tile");
    if(id==null || !id.equals(selectedId(context)))
      throw new IOException("Terrain selection changed");
    var catalog=catalog(context);
    catalog.select(id);
    // App-private disposable cache, outside the synchronized workspace.
    long limit=rasterCacheLimitMiB(context)*MIB;
    File cache=null;
    try
    {
      cache=rasterCacheDirectory(context,limit>0);
    }
    catch(IOException | SecurityException failure) { /* Optional storage. */ }
    calculating=true;
    try
    {
      return catalog.renderRaster(request,layer,cache,
          limit,
          ()->revision!=renderRevision || stop.getAsBoolean());
    }
    finally { calculating=false; }
  }

  static synchronized double[] renderContours(Context context,String id,long revision,int[] keys,
      int interval,boolean hachures,java.util.function.BooleanSupplier stop) throws IOException
  {
    if(id==null || !id.equals(selectedId(context)) || revision!=renderRevision ||
        (revision&1)!=0 || stop.getAsBoolean())
      throw new java.io.InterruptedIOException("Obsolete contour viewport");
    var catalog=catalog(context);
    catalog.select(id);
    calculating=true;
    try { return catalog.contourFrame(keys,interval,hachures,()->revision!=renderRevision || stop.getAsBoolean()); }
    finally { calculating=false; }
  }

  /** Point tool is independent of the currently displayed map layer.
   * Bind both selected ID and cooperative content revision under lock. */
  public static synchronized app.organicmaps.sdk.terrain.NativeTerrain.PointSlope pointSlope(
      Context context,String id,long revision,TerrainGeometry.Point point,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    if(stop==null) throw new IllegalArgumentException("Missing slope cancellation");
    if(id==null || !id.equals(selectedId(context)) || revision!=renderRevision ||
        (revision&1)!=0 || stop.getAsBoolean())
      throw new java.io.InterruptedIOException("Obsolete point slope");
    var catalog=catalog(context);
    catalog.select(id);
    calculating=true;
    try { return catalog.pointSlope(point,stop); }
    finally { calculating=false; }
  }

  public static synchronized app.organicmaps.sdk.terrain.NativeTerrain.SourcedPointSlope preferredPointSlope(
      Context context,String id,long revision,TerrainGeometry.Point point,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    if(stop==null) throw new IllegalArgumentException("Missing slope cancellation");
    if(id==null || !id.equals(selectedId(context)) || revision!=renderRevision ||
        (revision&1)!=0 || stop.getAsBoolean())
      throw new java.io.InterruptedIOException("Obsolete point slope");
    var catalog=catalog(context);
    catalog.select(id);
    calculating=true;
    try { return catalog.preferredPointSlope(point,stop); }
    finally { calculating=false; }
  }

  /** A foreground observer calculation bound to the reviewed content epoch.
   * No resource download or fallback to MWM. */
  public static synchronized TerrainObserverTools.Result<TerrainViewshed.Result> viewshed(
      Context context,String id,long revision,TerrainGeometry.Point observer,
      HeightReference.Height actual,double targetOffset,TerrainViewshed.Settings settings,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    if(stop==null) throw new IllegalArgumentException("Missing viewshed cancellation");
    if(id==null || !id.equals(selectedId(context)) || revision!=renderRevision ||
        (revision&1)!=0 || stop.getAsBoolean())
      throw new java.io.InterruptedIOException("Obsolete viewshed");
    var catalog=catalog(context);
    catalog.select(id);
    calculating=true;
    try
    {
      return catalog.calculateObserver(surface->TerrainObserverTools.viewshed(surface,observer,actual,
          targetOffset,settings,()->revision!=renderRevision || stop.getAsBoolean()));
    }
    finally { calculating=false; }
  }

  /** Revalidate persisted ID on every operation; missing/corrupt selection
   * fails rather than falling back to another datum or dataset. */
  public static synchronized <T> T calculate(Context context,long cacheBytes,
      TerrainCatalog.Calculation<T> operation) throws IOException
  {
    var catalog=catalog(context);
    String id=selectedId(context);
    if(id==null) throw new IOException("No DEM dataset selected");
    catalog.select(id);
    calculating=true;
    try { return catalog.calculate(cacheBytes,operation); }
    finally { calculating=false; }
  }
}
