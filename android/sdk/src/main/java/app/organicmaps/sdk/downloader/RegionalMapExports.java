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
  { return prepareInternal(regions,true,false); }

  /** Mixed or DEM-only capability. Groups expand on the owner, but
   * polygon decoding and DEM review run on the worker. */
  @Nullable public static Session prepareMixed(String[] regions,boolean maps) throws IOException
  { return prepareInternal(regions,maps,true); }

  @Nullable private static Session prepareInternal(String[] regions,boolean maps,boolean mixed)
      throws IOException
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
    Session session=new Session(mixed);
    session.id=nativePrepare(selection,maps,mixed);
    return session.id==0?null:session;
  }

  /** Trusted app-managed dataset, never a path taken from a document. */
  public record DemSource(java.io.File directory,String license,String attribution)
  {
    public DemSource
    {
      if(directory==null || license==null || license.isBlank() ||
          attribution==null || attribution.isBlank())
        throw new IllegalArgumentException("Invalid DEM export source");
    }
    private String[] wire() throws IOException
    {
      if(!directory.isDirectory() || !directory.getCanonicalFile().equals(directory.getAbsoluteFile()))
        throw new IOException("Invalid managed DEM source directory");
      return new String[]{directory.getAbsolutePath(),license,attribution};
    }
  }

  public record DemReview(long records,long missingPrimary,long missingHalo,long payloadBytes,
      long interruptedImports) {}
  public record Review(long mapBytes,long missingMaps,@Nullable DemReview fine,@Nullable DemReview coarse)
  {
    public long payloadBytes()
    {return mapBytes+(fine==null?0:fine.payloadBytes())+(coarse==null?0:coarse.payloadBytes());}
    public boolean canExport()
    {return payloadBytes()>0 && (fine==null || fine.interruptedImports()==0) &&
        (coarse==null || coarse.interruptedImports()==0);}
  }

  public static final class Session implements AutoCloseable
  {
    private long id;
    private boolean documentActive;
    private final boolean mixed;
    private boolean reviewed;
    private Session(boolean mixed) {this.mixed=mixed;}

    /** Owner-only review of the admitted map snapshot. No disk or
     * provider I/O. Mixed sessions must instead review DEM on a worker. */
    public synchronized Review reviewMaps() throws IOException
    {
      requireOwner();
      if(id==0 || documentActive || mixed)
        throw new IllegalStateException("Map-only review unavailable");
      long[] v=nativeReviewMaps(id);
      if(v==null || v.length!=2 || v[0]<=0 || v[1]<0)
        throw new IOException("Invalid map review response");
      return new Review(v[0],v[1],null,null);
    }

    /** Worker-only review; native pins the source identities and region
     * membership. A failed or cancelled review invalidates prior approval.
     * No output is opened, no DEM downloads. */
    public Review reviewDem(@Nullable DemSource fine,@Nullable DemSource coarse,BooleanSupplier stop)
        throws IOException
    {
      if(Looper.myLooper()==Looper.getMainLooper())
        throw new IllegalStateException("Review DEM on worker");
      if(stop==null || (fine==null && coarse==null))
        throw new IllegalArgumentException("Missing DEM review sources");
      final long token;
      synchronized(this)
      {
        if(id==0 || documentActive || !mixed)
          throw new IllegalStateException("Mixed export capability unavailable");
        token=id;documentActive=true;reviewed=false;
      }
      try
      {
        BooleanSupplier cancelled=()->Thread.currentThread().isInterrupted() || stop.getAsBoolean();
        if(cancelled.getAsBoolean()) throw new InterruptedIOException("DEM review cancelled");
        long[] v=nativeReviewDem(token,fine==null?null:fine.wire(),coarse==null?null:coarse.wire(),cancelled);
        if(cancelled.getAsBoolean()) throw new InterruptedIOException("DEM review cancelled");
        if(v==null || v.length!=12 || v[0]<0 || v[1]<0)
          throw new IOException("Invalid DEM review response");
        var result=new Review(v[0],v[1],demReview(v,2),demReview(v,7));
        synchronized(this) {reviewed=result.canExport();}
        return result;
      }
      finally {synchronized(this) {documentActive=false;}}
    }

    @Nullable private static DemReview demReview(long[] v,int i) throws IOException
    {
      if(v[i]==-1) return null;
      for(int j=i;j<i+5;j++) if(v[j]<0) throw new IOException("Invalid DEM review count");
      return new DemReview(v[i],v[i+1],v[i+2],v[i+3],v[i+4]);
    }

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
        if(id==0 || documentActive || (mixed && !reviewed))
          throw new IllegalStateException("Export closed, unreviewed or worker already active");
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

  private static native long nativePrepare(String[] regions,boolean maps,boolean mixed) throws IOException;
  private static native long[] nativeReviewMaps(long id) throws IOException;
  private static native long[] nativeReviewDem(long id,@Nullable String[] fine,@Nullable String[] coarse,
      BooleanSupplier stop) throws IOException;
  private static native String[] nativeWrite(long id,int fd,BooleanSupplier stop) throws IOException;
  private static native boolean nativeRelease(long id);
}
