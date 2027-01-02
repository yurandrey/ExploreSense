// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import app.organicmaps.sdk.terrain.NativeTerrain;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.function.BooleanSupplier;

/** Worker-only access to an explicitly selected content document. No
 * filesystem path inference or whole-archive staging. Providers that
 * cannot supply seekable known-size descriptors are unsupported.
 * A provider's own storage/network and blocking I/O are outside the
 * application's control. Import is exposed only through TerrainData's
 * mutation epoch and managed catalog, never a document-controlled path. */
public final class ResourceArchiveDocuments
{
  private ResourceArchiveDocuments() {}

  /** Worker opens the selected map document. Caller owns the descriptor,
   * hands it to RegionalMapImports.start on the main thread, and closes
   * it after admission returns (including rejection). No provider open
   * or archive parsing on the main thread. */
  public static android.os.ParcelFileDescriptor openMapImportSource(Context context,Uri uri)
      throws IOException
  {
    if(context==null || uri==null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()))
      throw new IllegalArgumentException("Expected selected content document");
    if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper())
      throw new IllegalStateException("Open map document on worker");
    if(Thread.currentThread().isInterrupted())
      throw new InterruptedIOException("Map document open cancelled");
    try
    {
      var descriptor=context.getContentResolver().openFileDescriptor(uri,"r");
      if(descriptor==null) throw new IOException("Archive document unavailable");
      if(Thread.currentThread().isInterrupted())
      {
        descriptor.close();
        throw new InterruptedIOException("Map document open cancelled");
      }
      return descriptor;
    }
    catch(SecurityException denied)
    {
      throw new IOException("Archive document permission unavailable",denied);
    }
  }

  /** Worker-only export to a document explicitly created for this operation.
   * Open rw, NEVER w/rwt: native code rejects nonempty destinations.
   * The caller owns cleanup of its new document on failure/cancellation.
   * Never automatically delete an arbitrary URI or an existing file.
   * Reopen after provider close and verify the exact manifest and payload
   * before reporting success. No claim of atomic provider publication. */
  public static app.organicmaps.sdk.downloader.RegionalMapExports.Result exportMaps(
      Context context,Uri uri,app.organicmaps.sdk.downloader.RegionalMapExports.Session session,
      BooleanSupplier stop) throws IOException
  {
    if(context==null || uri==null || session==null || stop==null ||
        !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()))
      throw new IllegalArgumentException("Expected new content document");
    if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper())
      throw new IllegalStateException("Export map document on worker");
    if(Thread.currentThread().isInterrupted() || stop.getAsBoolean())
      throw new InterruptedIOException("Map export cancelled");
    app.organicmaps.sdk.downloader.RegionalMapExports.Result result;
    try(var descriptor=context.getContentResolver().openFileDescriptor(uri,"rw"))
    {
      if(descriptor==null) throw new IOException("Archive destination unavailable");
      result=session.write(descriptor,stop);
    }
    catch(SecurityException denied)
    {
      throw new IOException("Archive document permission unavailable",denied);
    }
    var summary=inspect(context,uri,true,stop);
    if(!summary.payloadVerified() || summary.payloadBytes()!=result.payloadBytes() ||
        !summary.manifestSha256().equals(result.manifestSha256()))
      throw new IOException("Archive changed after provider close");
    return result;
  }

  static boolean importTile(Context context,Uri uri,TerrainCatalog catalog,String id,TerrainTileKey key,
      String manifestSha256,BooleanSupplier stop) throws IOException
  {
    if(context==null || uri==null || stop==null ||
        !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()))
      throw new IllegalArgumentException("Expected selected content document");
    if(Thread.currentThread().isInterrupted() || stop.getAsBoolean())
      throw new InterruptedIOException("Archive tile import cancelled");
    try(var descriptor=context.getContentResolver().openFileDescriptor(uri,"r"))
    {
      if(descriptor==null) throw new IOException("Archive document unavailable");
      return catalog.importArchiveTile(id,key,descriptor.getFd(),manifestSha256,stop);
    }
    catch(SecurityException denied)
    {
      throw new IOException("Archive document permission unavailable",denied);
    }
  }

  static NativeTerrain.ArchiveBatchResult importBatch(Context context,Uri uri,TerrainCatalog catalog,
      String id,int[] indices,String manifestSha256,BooleanSupplier stop) throws IOException
  {
    if(context==null || uri==null || stop==null ||
        !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()))
      throw new IllegalArgumentException("Expected selected content document");
    if(Thread.currentThread().isInterrupted() || stop.getAsBoolean())
      throw new InterruptedIOException("Archive batch cancelled");
    try(var descriptor=context.getContentResolver().openFileDescriptor(uri,"r"))
    {
      if(descriptor==null) throw new IOException("Archive document unavailable");
      return catalog.importArchiveBatch(id,indices,descriptor.getFd(),manifestSha256,stop);
    }
    catch(SecurityException denied)
    {
      throw new IOException("Archive document permission unavailable",denied);
    }
  }

  public static java.util.List<NativeTerrain.ArchiveRegion> regions(Context context,Uri uri,
      String pin,BooleanSupplier stop) throws IOException
  {
    if(context==null || uri==null || stop==null ||
        !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()))
      throw new IllegalArgumentException("Expected selected content document");
    if(Thread.currentThread().isInterrupted() || stop.getAsBoolean())
      throw new InterruptedIOException("Archive region review cancelled");
    try(var descriptor=context.getContentResolver().openFileDescriptor(uri,"r"))
    {
      if(descriptor==null) throw new IOException("Archive document unavailable");
      return NativeTerrain.archiveRegions(descriptor.getFd(),pin,stop);
    }
    catch(SecurityException denied)
    {
      throw new IOException("Archive document permission unavailable",denied);
    }
  }

  public static NativeTerrain.RegionalArchiveSelection select(Context context,Uri uri,String pin,
      int[] regions,boolean maps,boolean fine,boolean coarse,BooleanSupplier stop) throws IOException
  {
    if(context==null || uri==null || stop==null ||
        !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()))
      throw new IllegalArgumentException("Expected selected content document");
    if(Thread.currentThread().isInterrupted() || stop.getAsBoolean())
      throw new InterruptedIOException("Archive selection cancelled");
    try(var descriptor=context.getContentResolver().openFileDescriptor(uri,"r"))
    {
      if(descriptor==null) throw new IOException("Archive document unavailable");
      return NativeTerrain.selectArchiveRegions(descriptor.getFd(),pin,regions,maps,fine,coarse,stop);
    }
    catch(SecurityException denied)
    {
      throw new IOException("Archive document permission unavailable",denied);
    }
  }

  public static NativeTerrain.ResourceArchiveSummary inspect(Context context,Uri uri,
      boolean verify,BooleanSupplier stop) throws IOException
  {
    if(context==null || uri==null || stop==null ||
        !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()))
      throw new IllegalArgumentException("Expected selected content document");
    if(Thread.currentThread().isInterrupted() || stop.getAsBoolean())
      throw new InterruptedIOException("Archive inspection cancelled");
    try(var descriptor=context.getContentResolver().openFileDescriptor(uri,"r"))
    {
      if(descriptor==null) throw new IOException("Archive document unavailable");
      return NativeTerrain.inspectResourceArchive(descriptor.getFd(),verify,stop);
    }
    catch(SecurityException denied)
    {
      throw new IOException("Archive document permission unavailable",denied);
    }
  }
}
