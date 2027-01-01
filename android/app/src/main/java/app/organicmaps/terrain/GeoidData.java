// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import android.content.Context;
import app.organicmaps.sdk.util.ExploreNetworkPolicy;
import app.organicmaps.sdk.util.NetworkActivityMonitor;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.function.BooleanSupplier;
import javax.net.ssl.HttpsURLConnection;

/** Private, offline geoid resource. Call disk/HTTP methods off the UI thread.
 * Cached verified grid is immutable and scoped to one private resource path. */
public final class GeoidData
{
  public enum State { MISSING, READY, DAMAGED }
  private static final long LIMIT=32L*1024*1024;
  private static final NativeGeoidCache CACHE=new NativeGeoidCache();
  private static final String BUNDLED_ASSET="geoid/egm2008-5.esg";
  private static app.organicmaps.sdk.terrain.NativeTerrain.Geoid bundled;
  private static String bundledApk;

  private static boolean hasBundled(Context context) throws IOException
  {
    var files=context.getAssets().list("geoid");
    if(files!=null) for(String name:files) if(name.equals("egm2008-5.esg")) return true;
    return false;
  }
  // APK is immutable during this process; package upgrade restarts it.
  // The generated resource is in base APK, not a dynamic feature split.
  private static app.organicmaps.sdk.terrain.NativeTerrain.Geoid ensureBundled(Context context)
      throws IOException
  {
    if(Thread.currentThread().isInterrupted())
      throw new java.io.InterruptedIOException("Geoid read cancelled");
    String apk=context.getApplicationInfo().sourceDir;
    if(bundled!=null && apk.equals(bundledApk)) return bundled;
    releaseCache();
    try(var descriptor=context.getAssets().openFd(BUNDLED_ASSET))
    {
      if(descriptor.getDeclaredLength()!=18671480L)
        throw new IOException("Invalid packaged geoid length");
      var opened=app.organicmaps.sdk.terrain.NativeTerrain.openBundledGeoid(
          new File(apk),descriptor.getStartOffset(),descriptor.getDeclaredLength());
      if(Thread.currentThread().isInterrupted())
      {
        opened.close();
        throw new java.io.InterruptedIOException("Geoid read cancelled");
      }
      bundled=opened;
      bundledApk=apk;
      return bundled;
    }
  }
  private GeoidData() {}

  private static File directory(Context context) throws IOException
  {
    File dir=new File(context.getFilesDir().getCanonicalFile(),"geoid");
    if(!dir.isDirectory() && !dir.mkdir()) throw new IOException("Geoid directory unavailable");
    if(!dir.getCanonicalFile().equals(dir)) throw new IOException("Aliased geoid directory");
    return dir;
  }

  public static synchronized State state(Context context)
  {
    try
    {
      if(hasBundled(context)) { ensureBundled(context);return State.READY; }
      File file=Egm2008Resource.destination(directory(context));
      if(!file.exists()) { CACHE.close();return State.MISSING; }
      CACHE.verify(file);
      return State.READY;
    }
    catch(IOException e) { releaseCache();return State.DAMAGED; }
  }

  /** Normalize only a declared ellipsoidal height; already-normalized
   * values never require a resource read or another correction. */
  public static synchronized HeightReference.Height normalize(Context context,HeightReference.Height height,
      TerrainGeometry.Point point) throws IOException
  {
    if(height==null) throw new IllegalArgumentException("Missing height");
    if(height.datum()!=TerrainGrid.Datum.WGS84_ELLIPSOID)
      return HeightReference.normalize(height,point,null);
    try
    {
      if(hasBundled(context))
      {
        if(point==null) throw new IllegalArgumentException("Missing GNSS position");
        double value=ensureBundled(context).orthometricHeight(point.latitude(),point.longitude(),height.meters());
        return new HeightReference.Height(value,TerrainGrid.Datum.EGM2008);
      }
      return CACHE.normalize(Egm2008Resource.destination(directory(context)),height,point);
    }
    catch(IOException failure) { releaseCache();throw failure; }
  }

  /** Worker-only: pin a verified immutable grid for a recording session.
   * The returned owner must close it. No disk access on per-fix conversion. */
  public static synchronized app.organicmaps.sdk.terrain.NativeTerrain.Geoid openTrackSnapshot(Context context)
      throws IOException
  {
    if(hasBundled(context)) return ensureBundled(context).share();
    return CACHE.snapshot(Egm2008Resource.destination(directory(context)));
  }

  /** No background acquisition: only an explicit download action calls this. */
  public static synchronized boolean install(Context context,BooleanSupplier stop) throws IOException
  {
    TerrainVisibility.check(stop);
    if(hasBundled(context)) { ensureBundled(context);TerrainVisibility.check(stop);return false; }
    CACHE.close();
    boolean created=Egm2008Resource.install(directory(context),url->open(url,stop),stop);
    CACHE.verify(Egm2008Resource.destination(directory(context)));
    return created;
  }

  /** Explicit invalidation for owner maintenance and isolated app tests. */
  static synchronized void releaseCache()
  {
    CACHE.close();
    if(bundled!=null) bundled.close();
    bundled=null;bundledApk=null;
  }

  private static InputStream open(URL url,BooleanSupplier stop) throws IOException
  {
    for(int followed=0;;followed++)
    {
      TerrainVisibility.check(stop);
      GeoidDownloadPolicy.requireAllowed(url);
      ExploreNetworkPolicy.requireAllowed(ExploreNetworkPolicy.Purpose.DOWNLOAD);
      var connection=(HttpsURLConnection)url.openConnection();
      connection.setInstanceFollowRedirects(false);
      connection.setConnectTimeout(15000);connection.setReadTimeout(30000);
      connection.setUseCaches(false);
      connection.setRequestMethod("GET");
      connection.setRequestProperty("Accept-Encoding","identity");
      connection.setRequestProperty("User-Agent","ExploreSense");
      var monitor=NetworkActivityMonitor.attempt(url,NetworkActivityMonitor.Kind.MAP_FILE,true);
      boolean handedOff=false;
      try
      {
        ExploreNetworkPolicy.register(connection,ExploreNetworkPolicy.Purpose.DOWNLOAD);
        int status=connection.getResponseCode();monitor.response(status);
        if(status==301 || status==302 || status==303 || status==307 || status==308)
        {
          url=GeoidDownloadPolicy.redirect(url,connection.getHeaderField("Location"),followed);
          continue;
        }
        if(status!=200) throw new IOException("Geoid download HTTP "+status);
        String encoding=connection.getContentEncoding();
        if(encoding!=null && !"identity".equalsIgnoreCase(encoding))
          throw new IOException("Unexpected geoid response encoding");
        String length=connection.getHeaderField("Content-Length");
        long expected=length==null?-1:Long.parseLong(length);
        if(expected==0 || expected<-1 || expected>LIMIT)
          throw new IOException("Invalid geoid response length");
        InputStream stream=connection.getInputStream();
        var result=new FilterInputStream(stream)
        {
          long received;
          private void count(int n) throws IOException
          {
            if(n>0) { received+=n;monitor.received(n); }
            if(received>LIMIT || expected>=0 && (received>expected || n<0 && received!=expected))
              throw new IOException("Invalid geoid response size");
          }
          @Override public int read(byte[] b,int off,int len) throws IOException
          { TerrainVisibility.check(stop);int n=in.read(b,off,len);count(n);return n; }
          @Override public int read() throws IOException
          { TerrainVisibility.check(stop);int n=in.read();count(n<0?-1:1);return n; }
          @Override public void close() throws IOException
          {
            try { super.close(); }
            finally { ExploreNetworkPolicy.unregister(connection);connection.disconnect(); }
          }
        };
        handedOff=true;
        return result;
      }
      catch(NumberFormatException e) { throw new IOException("Invalid geoid response length",e); }
      finally
      {
        if(!handedOff) { ExploreNetworkPolicy.unregister(connection);connection.disconnect(); }
      }
    }
  }
}
