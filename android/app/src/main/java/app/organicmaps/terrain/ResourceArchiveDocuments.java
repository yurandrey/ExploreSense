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
 * application's control. This API never installs resource files. */
public final class ResourceArchiveDocuments
{
  private ResourceArchiveDocuments() {}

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
