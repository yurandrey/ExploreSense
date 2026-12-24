package app.organicmaps.backup;

import android.content.Context;
import android.net.Uri;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/** Explicit SAF destinations. Do not equate any content:// URI with local storage. */
public final class LocalBackupDocuments
{
  private LocalBackupDocuments() {}

  public static boolean isLocalAuthority(String authority)
  {
    return "com.android.externalstorage.documents".equals(authority) ||
           "com.android.providers.downloads.documents".equals(authority);
  }

  public static boolean isLocal(Uri uri)
  {
    return uri != null && "content".equals(uri.getScheme()) && isLocalAuthority(uri.getAuthority());
  }

  private static MessageDigest digest() throws IOException
  {
    try { return MessageDigest.getInstance("SHA-256"); }
    catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 unavailable", e); }
  }

  /** Copy only a completed nonempty private file. Close the output before reading
   * it back; a successful open/write alone is not proof of a usable backup.
   * Do not delete the destination on failure: it might be a user-selected file. */
  public static void writeVerified(Context context, Uri destination, File source) throws IOException
  {
    if (!isLocal(destination)) throw new IOException("Unsupported local destination");
    long expected = source.length();
    if (!source.isFile() || expected <= 0) throw new IOException("Empty prepared backup");
    MessageDigest sent = digest();
    byte[] buffer = new byte[32768];
    long total = 0;
    try (InputStream in = new FileInputStream(source);
         OutputStream out = context.getContentResolver().openOutputStream(destination, "wt"))
    {
      if (out == null) throw new IOException("No output stream");
      int count;
      while ((count = in.read(buffer)) != -1)
      {
        if (count > expected - total) throw new IOException("Source size changed");
        out.write(buffer, 0, count);
        sent.update(buffer, 0, count);
        total += count;
      }
      out.flush();
      if (total != expected) throw new IOException("Incomplete source");
    }
    try (InputStream in = context.getContentResolver().openInputStream(destination))
    {
      verifyContents(in, expected, sent.digest());
    }
  }

  static void verifyContents(InputStream in, long expected, byte[] hash) throws IOException
  {
    if (in == null || expected <= 0) throw new IOException("Cannot verify destination");
    MessageDigest received = digest();
    byte[] buffer = new byte[32768];
    long total = 0;
    int count;
    while ((count = in.read(buffer)) != -1)
    {
      if (count > expected - total) throw new IOException("Unexpected destination size");
      received.update(buffer, 0, count);
      total += count;
    }
    if (total != expected || !Arrays.equals(hash, received.digest()))
      throw new IOException("Backup verification failed");
  }
}
