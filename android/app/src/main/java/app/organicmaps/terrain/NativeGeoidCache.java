// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import app.organicmaps.sdk.terrain.NativeTerrain;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;

/** Single immutable, verified native grid for the private geoid resource.
 * The owner serializes installation with queries and explicitly invalidates
 * on resource changes. External in-place writers are unsupported. File
 * size/mtime detect ordinary changes, not malicious same-metadata edits.
 * Never expose the underlying handle or fall back to another datum. */
final class NativeGeoidCache implements AutoCloseable
{
  private NativeTerrain.Geoid grid;
  private File file;
  private long length,modified;

  private static void checkInterrupted() throws InterruptedIOException
  {
    if(Thread.currentThread().isInterrupted())
      throw new InterruptedIOException("Geoid read cancelled");
  }

  private synchronized NativeTerrain.Geoid ensure(File requested) throws IOException
  {
    checkInterrupted();
    if(requested==null) throw new IllegalArgumentException("Missing geoid resource");
    try
    {
      File canonical=requested.getCanonicalFile();
      if(!canonical.equals(requested.getAbsoluteFile()) || !canonical.isFile())
        throw new IOException("Missing or aliased geoid resource");
      long size=canonical.length(),mtime=canonical.lastModified();
      if(grid!=null && canonical.equals(file) && length==size && modified==mtime)
        return grid;
      close();
      var opened=NativeTerrain.openGeoid(canonical);
      try
      {
        checkInterrupted();
        if(!canonical.isFile() || !canonical.getCanonicalFile().equals(canonical) ||
            canonical.length()!=size || canonical.lastModified()!=mtime)
          throw new IOException("Geoid resource changed during read");
        file=canonical;length=size;modified=mtime;grid=opened;
        return grid;
      }
      catch(IOException | RuntimeException | Error failure)
      {
        opened.close();
        throw failure;
      }
    }
    catch(IOException | RuntimeException failure)
    {
      close();
      throw failure;
    }
  }

  synchronized void verify(File requested) throws IOException { ensure(requested); }

  synchronized NativeTerrain.Geoid snapshot(File requested) throws IOException
  { return ensure(requested).share(); }

  synchronized HeightReference.Height normalize(File requested,HeightReference.Height height,
      TerrainGeometry.Point point) throws IOException
  {
    if(height==null) throw new IllegalArgumentException("Missing height");
    if(height.datum()!=TerrainGrid.Datum.WGS84_ELLIPSOID)
      return HeightReference.normalize(height,point,null);
    if(point==null) throw new IllegalArgumentException("Missing GNSS position");
    var opened=ensure(requested);
    double meters=opened.orthometricHeight(point.latitude(),point.longitude(),height.meters());
    checkInterrupted();
    return new HeightReference.Height(meters,TerrainGrid.Datum.EGM2008);
  }

  @Override public synchronized void close()
  {
    if(grid!=null) grid.close();
    grid=null;file=null;length=0;modified=0;
  }
}
