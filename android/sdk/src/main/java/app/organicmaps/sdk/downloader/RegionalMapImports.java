// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.sdk.downloader;

import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import androidx.annotation.Keep;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;
import java.io.IOException;

/** Process-local map import tasks, owned by native Framework.
 * All calls on the main thread. Open selected provider descriptors on
 * a worker; native admission duplicates the descriptor synchronously.
 * No Activity, listener or content URI is retained by this adapter. */
@Keep
@UiThread
public final class RegionalMapImports
{
  private RegionalMapImports() {}

  // Keep wire order in sync with exploresense_api/task_api.hpp.
  public enum State { QUEUED, RUNNING, CANCEL_REQUESTED, COMMITTING, SUCCEEDED, FAILED, CANCELLED }
  public enum Error { NONE, IO, NETWORK, NO_SPACE, INVALID_DATA, INTERNAL, INTERRUPTED }
  public record Status(State state, Error error, long stageBytes)
  {
    public boolean terminal()
    {
      return state==State.SUCCEEDED || state==State.FAILED || state==State.CANCELLED;
    }
  }

  private static final Handler OWNER=new Handler(Looper.getMainLooper());
  private static boolean polling;
  private static final Runnable POLL=new Runnable()
  {
    @Override public void run()
    {
      if(nativePoll())
        OWNER.postDelayed(this,50);
      else
        polling=false;
    }
  };

  private static void requireOwner()
  {
    if(Looper.myLooper()!=Looper.getMainLooper())
      throw new IllegalStateException("Map import requires main thread");
  }

  /** Returns 0 on busy or admission limit; positive process-local ID
   * otherwise. Throws IOException for rejected native admission, including
   * an already registered destination (new-only import). Caller owns the
   * original descriptor and closes it even on rejection. */
  public static long start(ParcelFileDescriptor source,String region,String pin,int index) throws IOException
  {
    requireOwner();
    if(source==null || region==null || region.isEmpty() || pin==null ||
        !pin.matches("[0-9a-f]{64}") || index<0)
      throw new IllegalArgumentException("Invalid regional map selection");
    byte[] digest=new byte[32];
    for(int i=0;i<digest.length;i++) digest[i]=(byte)Integer.parseInt(pin.substring(i*2,i*2+2),16);
    long id=nativeStart(region,source.getFd(),digest,index);
    if(id>0 && !polling)
    {
      polling=true;
      OWNER.post(POLL);
    }
    return id;
  }

  /** FAILED after commit may require inventory reconciliation, not rollback. */
  @Nullable public static Status status(long id)
  {
    requireOwner();
    if(id<=0) throw new IllegalArgumentException("Invalid map task ID");
    long[] values=nativeStatus(id);
    if(values==null) return null;
    if(values.length!=3 || values[0]<0 || values[0]>=State.values().length ||
        values[1]<0 || values[1]>=Error.values().length || values[2]<=0)
      throw new IllegalStateException("Invalid native map task status");
    return new Status(State.values()[(int)values[0]],Error.values()[(int)values[1]],values[2]);
  }

  public static boolean cancel(long id)
  {
    requireOwner();
    return id>0 && nativeCancel(id);
  }

  public static boolean forget(long id)
  {
    requireOwner();
    return id>0 && nativeForget(id);
  }

  private static native long nativeStart(String region,int fd,byte[] pin,int index) throws IOException;
  private static native boolean nativePoll();
  private static native long[] nativeStatus(long id);
  private static native boolean nativeCancel(long id);
  private static native boolean nativeForget(long id);
}
