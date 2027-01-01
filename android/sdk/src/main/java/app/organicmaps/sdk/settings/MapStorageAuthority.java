// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.sdk.settings;

import android.content.Context;
import androidx.annotation.Keep;
import androidx.annotation.Nullable;
import java.io.File;
import java.io.IOException;

/** Private durable authority, not a preference or a synchronized setting.
 * Owner-thread serialized. The caller must validate roots and hold the
 * native map move lease before begin/commit. A failed write is reconciled
 * by reopening, never by assuming that it did not publish. */
@Keep
public final class MapStorageAuthority
{
  public record Selection(long version,String active,String pending) {}
  private final String mDirectory;

  public MapStorageAuthority(File directory) throws IOException
  {
    mDirectory=directory.getCanonicalPath();
  }

  public static MapStorageAuthority forContext(Context context) throws IOException
  {
    return new MapStorageAuthority(new File(context.getFilesDir(),".exploresense-map-authority"));
  }

  @Nullable
  public Selection read() throws IOException
  {
    String[] value=nativeRead(mDirectory);
    if(value.length==0) return null;
    if(value.length!=3) throw new IOException("Invalid map authority response");
    try
    {
      long version=Long.parseLong(value[0]);
      if(version<=0 || value[1].isEmpty()) throw new IOException("Invalid map authority version/root");
      return new Selection(version,value[1],value[2]);
    }
    catch(NumberFormatException error) {throw new IOException("Invalid map authority version",error);}
  }

  public long initialize(String active) throws IOException {return nativeWrite(mDirectory,0,0,active,"");}
  public long begin(long version,String destination) throws IOException
  {return nativeWrite(mDirectory,1,version,"",destination);}
  public void abort(long version) throws IOException {nativeWrite(mDirectory,2,version,"","");}
  public void commitVerified(long version,String source,String destination) throws IOException
  {nativeWrite(mDirectory,3,version,source,destination);}

  private static native String[] nativeRead(String directory) throws IOException;
  private static native long nativeWrite(String directory,int operation,long version,String source,String destination)
      throws IOException;
}
