// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.sdk.downloader;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import androidx.annotation.Keep;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.terrain.NativeTerrain;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;

/** One bounded map export capability. Prepare and close on the Framework
 * owner; write on a worker. Keep the session until worker acknowledgement,
 * including provider close and readback. Never retain an Activity or URI.
 * Caller must close in its owner completion path even after failure. */
@Keep
public final class RegionalMapExports
{
  private RegionalMapExports() {}

  public record Result(String manifestSha256,long payloadBytes,List<String> missingMaps)
  {
    public Result {missingMaps=List.copyOf(missingMaps);}
  }

  private static void requireOwner()
  {
    if(Looper.myLooper()!=Looper.getMainLooper())
      throw new IllegalStateException("Map export requires owner thread");
  }

  /** Explicit current catalog leaf IDs. Null means storage busy. */
  @Nullable public static Session prepare(String[] regions) throws IOException
  {
    requireOwner();
    if(regions==null || regions.length==0 || regions.length>65536)
      throw new IllegalArgumentException("Invalid map export selection");
    String[] selection=regions.clone();
    for(String id:selection)
      if(id==null || id.isEmpty() || id.length()>512)
        throw new IllegalArgumentException("Invalid map export region");
    // Allocate before admission so an allocation failure cannot strand
    // the native storage lease.
    Session session=new Session();
    session.id=nativePrepare(selection);
    return session.id==0?null:session;
  }

  public static final class Session implements AutoCloseable
  {
    private long id;
    private boolean documentActive;
    private Session() {}

    /** Worker-only transaction covering provider open, native write,
     * provider close and verified reopen. Owner close cannot release
     * the storage lease during any of these phases. No monitor is held
     * during provider I/O or callbacks. Caller owns partial output cleanup. */
    public Result exportDocument(Context context,Uri uri,BooleanSupplier stop) throws IOException
    {
      if(Looper.myLooper()==Looper.getMainLooper())
        throw new IllegalStateException("Export map document on worker");
      if(context==null || uri==null || stop==null ||
          !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()))
        throw new IllegalArgumentException("Expected new content document");
      final long token;
      synchronized(this)
      {
        if(id==0 || documentActive)
          throw new IllegalStateException("Map export closed or worker already active");
        token=id;
        documentActive=true;
      }
      try
      {
        BooleanSupplier cancelled=()->Thread.currentThread().isInterrupted() || stop.getAsBoolean();
        if(cancelled.getAsBoolean()) throw new InterruptedIOException("Map export cancelled");
        Result result;
        // Never truncate an existing document.
        try(var descriptor=context.getContentResolver().openFileDescriptor(uri,"rw"))
        {
          if(descriptor==null) throw new IOException("Archive destination unavailable");
          result=write(token,descriptor,cancelled);
        }
        if(cancelled.getAsBoolean()) throw new InterruptedIOException("Map export cancelled");
        try(var descriptor=context.getContentResolver().openFileDescriptor(uri,"r"))
        {
          if(descriptor==null) throw new IOException("Archive readback unavailable");
          var summary=NativeTerrain.inspectResourceArchive(descriptor.getFd(),true,cancelled);
          if(!summary.payloadVerified() || summary.payloadBytes()!=result.payloadBytes() ||
              !summary.manifestSha256().equals(result.manifestSha256()))
            throw new IOException("Archive changed after provider close");
        }
        if(cancelled.getAsBoolean()) throw new InterruptedIOException("Map export cancelled");
        return result;
      }
      catch(SecurityException denied)
      {
        throw new IOException("Archive document permission unavailable",denied);
      }
      finally
      {
        synchronized(this) {documentActive=false;}
      }
    }

    private Result write(long token,ParcelFileDescriptor destination,BooleanSupplier cancelled)
        throws IOException
    {
      if(cancelled.getAsBoolean()) throw new InterruptedIOException("Map export cancelled");
      String[] values=nativeWrite(token,destination.getFd(),cancelled);
      if(cancelled.getAsBoolean()) throw new InterruptedIOException("Map export cancelled");
      if(values==null || values.length<2 || !values[0].matches("[0-9a-f]{64}"))
        throw new IOException("Invalid map export response");
      try
      {
        long bytes=Long.parseLong(values[1]);
        if(bytes<=0) throw new IOException("Empty map export response");
        return new Result(values[0],bytes,Arrays.asList(values).subList(2,values.length));
      }
      catch(NumberFormatException error) {throw new IOException("Invalid map export size",error);}
    }

    /** Premature close during the entire document transaction fails
     * without releasing the storage lease. Retry after acknowledgement. */
    @Override public synchronized void close()
    {
      requireOwner();
      if(id==0) return;
      if(documentActive || !nativeRelease(id))
        throw new IllegalStateException("Map export worker still active");
      id=0;
    }
  }

  private static native long nativePrepare(String[] regions) throws IOException;
  private static native String[] nativeWrite(long id,int fd,BooleanSupplier stop) throws IOException;
  private static native boolean nativeRelease(long id);
}
