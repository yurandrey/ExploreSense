// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.downloader.RegionalMapExports;
import java.io.IOException;
import java.util.function.BooleanSupplier;

/** Application-owned mixed/DEM-only export. The UI supplies catalog IDs
 * and product choices only, never source paths or license strings.
 * Prepare/close on Framework owner; review/export on TerrainData worker.
 * Retain this capability until the worker has acknowledged completion.
 * No Activity, Context, URI, native reader or Java monitor retained
 * across the user's review/confirmation interval. */
public final class ManagedRegionalExport implements AutoCloseable
{
  private final boolean fine,coarse;
  private RegionalMapExports.Session session;
  private boolean active,approved;
  private TerrainCatalog.ArchiveSource reviewedFine,reviewedCoarse;

  private ManagedRegionalExport(boolean fine,boolean coarse)
  {this.fine=fine;this.coarse=coarse;}

  @Nullable public static ManagedRegionalExport prepare(String[] regions,boolean maps,
      boolean fine,boolean coarse) throws IOException
  {
    if(!fine && !coarse) throw new IllegalArgumentException("Select at least one DEM product");
    var result=new ManagedRegionalExport(fine,coarse);
    result.session=RegionalMapExports.prepareMixed(regions,maps);
    return result.session==null?null:result;
  }

  private synchronized RegionalMapExports.Session begin(boolean write)
  {
    if(session==null || active || (write && !approved))
      throw new IllegalStateException("Managed export closed, busy or unreviewed");
    active=true;
    approved=false;
    return session;
  }

  private synchronized void finish(boolean accept)
  {
    approved=accept;active=false;
    if(!accept) {reviewedFine=null;reviewedCoarse=null;}
  }

  @Nullable private static RegionalMapExports.DemSource source(TerrainCatalog.ArchiveSource s)
  {
    return s==null?null:new RegionalMapExports.DemSource(s.directory(),s.license(),s.attribution());
  }

  public RegionalMapExports.Review review(Context context,BooleanSupplier stop) throws IOException
  {
    if(stop==null) throw new IllegalArgumentException("Missing cancellation");
    var capability=begin(false);
    boolean accept=false;
    try
    {
      TerrainVisibility.check(stop);
      var result=TerrainData.withArchiveSources(context,fine,coarse,
          (a,b)->{
            var review=capability.reviewDem(source(a),source(b),stop);
            reviewedFine=a;reviewedCoarse=b;
            return review;
          });
      TerrainVisibility.check(stop);
      accept=result.canExport();
      return result;
    }
    finally {finish(accept);}
  }

  /** One attempt per approval. A failed/partial output requires fresh
   * review and a new empty document. Native checks source identity again
   * under both source leases; Java guards the entire provider transaction. */
  public RegionalMapExports.Result export(Context context,Uri uri,BooleanSupplier stop) throws IOException
  {
    if(stop==null) throw new IllegalArgumentException("Missing cancellation");
    var capability=begin(true);
    try
    {
      TerrainVisibility.check(stop);
      return TerrainData.withArchiveSources(context,fine,coarse,
          (a,b)->{
            // Native pins the reviewed source roots. The app reservation
            // must protect those same roots, not another Context's catalog.
            if(!java.util.Objects.equals(a,reviewedFine) ||
                !java.util.Objects.equals(b,reviewedCoarse))
              throw new IOException("Managed DEM source changed; review again");
            return capability.exportDocument(context,uri,stop);
          });
    }
    finally {finish(false);}
  }

  @Override public synchronized void close()
  {
    if(active) throw new IllegalStateException("Managed export worker still active");
    if(session!=null)
    {
      session.close();
      session=null;
      approved=false;
      reviewedFine=null;reviewedCoarse=null;
    }
  }
}
