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
  private static File cachedFile;
  private static long cachedLength,cachedModified;
  private static Egm2008Grid cached;
  private GeoidData() {}

  private static File directory(Context context) throws IOException
  {
    File dir=new File(context.getFilesDir().getCanonicalFile(),"geoid");
    if(!dir.isDirectory() && !dir.mkdir()) throw new IOException("Geoid directory unavailable");
    if(!dir.getCanonicalFile().equals(dir)) throw new IOException("Aliased geoid directory");
    return dir;
  }

  private static void clear()
  { cached=null;cachedFile=null;cachedLength=0;cachedModified=0; }

  public static synchronized Egm2008Grid load(Context context) throws IOException
  {
    File dir=directory(context),file=Egm2008Resource.destination(dir);
    if(cached!=null && file.equals(cachedFile) && file.isFile() &&
        file.length()==cachedLength && file.lastModified()==cachedModified)
      return cached;
    clear();
    long length=file.length(),modified=file.lastModified();
    Egm2008Grid grid=Egm2008Resource.open(dir);
    if(length!=file.length() || modified!=file.lastModified())
      throw new IOException("Geoid resource changed during read");
    cachedFile=file;cachedLength=length;cachedModified=modified;cached=grid;
    return grid;
  }

  public static synchronized State state(Context context)
  {
    try
    {
      File file=Egm2008Resource.destination(directory(context));
      if(!file.exists()) { clear();return State.MISSING; }
      load(context);return State.READY;
    }
    catch(IOException e) { clear();return State.DAMAGED; }
  }

  /** Normalize only a declared ellipsoidal height; already-normalized
   * values never require a resource read or another correction. */
  public static HeightReference.Height normalize(Context context,HeightReference.Height height,
      TerrainGeometry.Point point) throws IOException
  {
    if(height==null) throw new IllegalArgumentException("Missing height");
    return HeightReference.normalize(height,point,
        height.datum()==TerrainGrid.Datum.WGS84_ELLIPSOID?load(context):null);
  }

  /** No background acquisition: only an explicit download action calls this. */
  public static synchronized boolean install(Context context,BooleanSupplier stop) throws IOException
  {
    boolean created=Egm2008Resource.install(directory(context),url->open(url,stop),stop);
    clear();load(context);
    return created;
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
