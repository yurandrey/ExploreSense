// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.sdk.downloader;

import android.os.Looper;
import android.os.ParcelFileDescriptor;
import androidx.annotation.Keep;
import androidx.annotation.Nullable;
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
    private volatile long id;
    private Session() {}

    /** Caller owns a new empty read/write descriptor. No truncation.
     * Failure may leave partial output, never changes installed maps. */
    public Result write(ParcelFileDescriptor destination,BooleanSupplier stop) throws IOException
    {
      if(Looper.myLooper()==Looper.getMainLooper())
        throw new IllegalStateException("Write map export on worker");
      if(destination==null || stop==null) throw new IllegalArgumentException("Invalid map export document");
      long token=id;
      if(token==0) throw new IllegalStateException("Map export closed");
      BooleanSupplier cancelled=()->Thread.currentThread().isInterrupted() || stop.getAsBoolean();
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

    /** Do not release until worker completion. A premature close during
     * native I/O fails without releasing the storage lease. */
    @Override public void close()
    {
      requireOwner();
      if(id==0) return;
      if(!nativeRelease(id)) throw new IllegalStateException("Map export worker still active");
      id=0;
    }
  }

  private static native long nativePrepare(String[] regions) throws IOException;
  private static native String[] nativeWrite(long id,int fd,BooleanSupplier stop) throws IOException;
  private static native boolean nativeRelease(long id);
}
