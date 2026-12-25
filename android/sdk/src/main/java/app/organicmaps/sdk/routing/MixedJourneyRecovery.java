package app.organicmaps.sdk.routing;

import android.content.Context;
import android.util.AtomicFile;
import androidx.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.zip.CRC32;

/** Single local unfinished itinerary. Call file methods only on the serial storage executor.
 * No active route IDs, history of fixes, timestamps or calculated geometry are persisted. */
public final class MixedJourneyRecovery
{
  private static final int MAGIC = 0x45534D4A; // ESMJ
  private static final int VERSION = 1;
  // Limit corrupt or excessively large files by bytes, not a 64-leg planning policy.
  static final int MAX_BYTES = 2 * 1024 * 1024;
  private static final int MAX_VALUES = (MAX_BYTES - 16) / 8;
  private MixedJourneyRecovery() {}

  public static final class Snapshot
  {
    private final double[] values;

    private Snapshot(double[] values) { this.values = values.clone(); }
    public int legCount() { return (values.length-2)/3; }
    public MixedRouteDraft draft() { return draftWithStart(values[0],values[1]); }

    /** Explicitly replace only the first point. Do not silently drop a coincident waypoint. */
    public MixedRouteDraft draftWithStart(double lat, double lon)
    {
      int legs = legCount();
      double[] xy = new double[2*(legs+1)];
      long[] ids = new long[legs+1];
      String[] modes = new String[legs];
      xy[0] = lat;
      xy[1] = lon;
      ids[0] = 1;
      validatePoint(lat,lon);
      for (int i = 0; i < legs; i++)
      {
        double mode = values[2+i*3];
        if (mode == 0) modes[i] = MixedRoutePlan.Mode.VEHICLE.name();
        else if (mode == 1) modes[i] = MixedRoutePlan.Mode.PEDESTRIAN.name();
        else if (mode == 2) modes[i] = MixedRoutePlan.Mode.BICYCLE.name();
        else if (mode == 4) modes[i] = MixedRoutePlan.Mode.RULER.name();
        else throw new IllegalArgumentException("Invalid recovery mode");
        xy[2+i*2] = values[3+i*3];
        xy[3+i*2] = values[4+i*3];
        validatePoint(xy[2+i*2],xy[3+i*2]);
        ids[i+1] = i+2;
      }
      MixedRouteDraft draft = new MixedRouteDraft();
      draft.restore(0,ids.length+1,ids,xy,modes);
      return draft;
    }
  }

  private static void validatePoint(double lat, double lon)
  {
    if (!(lat >= -85.0511287798066 && lat <= 85.0511287798066 && lon >= -180 && lon <= 180))
      throw new IllegalArgumentException("Invalid recovery coordinate");
  }

  public static Snapshot fromValues(double[] values)
  {
    if (values == null || values.length < 5 || values.length > MAX_VALUES || (values.length-2)%3 != 0)
      throw new IllegalArgumentException("Invalid recovery length");
    Snapshot result = new Snapshot(values);
    result.draft();
    return result;
  }

  static byte[] encode(Snapshot snapshot) throws IOException
  {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    DataOutputStream out = new DataOutputStream(bytes);
    out.writeInt(MAGIC);
    out.writeInt(VERSION);
    out.writeInt(snapshot.values.length);
    for (double value : snapshot.values) out.writeDouble(value);
    out.flush();
    CRC32 crc = new CRC32();
    crc.update(bytes.toByteArray());
    out.writeInt((int)crc.getValue());
    out.flush();
    return bytes.toByteArray();
  }

  static Snapshot decode(byte[] bytes) throws IOException
  {
    if (bytes == null || bytes.length < 56 || bytes.length > MAX_BYTES)
      throw new IOException("Invalid recovery size");
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
    if (in.readInt() != MAGIC || in.readInt() != VERSION) throw new IOException("Unknown recovery format");
    int count = in.readInt();
    if (count < 5 || count > MAX_VALUES || (count-2)%3 != 0 || bytes.length != 16+count*8)
      throw new IOException("Invalid recovery count");
    double[] values = new double[count];
    for (int i = 0; i < count; i++) values[i] = in.readDouble();
    CRC32 crc = new CRC32();
    crc.update(bytes,0,bytes.length-4);
    if (in.readInt() != (int)crc.getValue()) throw new IOException("Recovery checksum mismatch");
    try { return fromValues(values); }
    catch (IllegalArgumentException ex) { throw new IOException("Invalid recovery itinerary",ex); }
  }

  private static AtomicFile file(Context context)
  {
    return new AtomicFile(new File(context.getFilesDir(),"exploresense-unfinished-journey.bin"));
  }

  @Nullable private static byte[] readRaw(Context context) throws IOException
  {
    try (FileInputStream in = file(context).openRead())
    {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[512];
      int n;
      while ((n = in.read(buffer)) != -1)
      {
        if (out.size()+n > MAX_BYTES) throw new IOException("Recovery file too large");
        out.write(buffer,0,n);
      }
      return out.toByteArray();
    }
    catch (FileNotFoundException ex)
    {
      if (file(context).getBaseFile().exists()) throw ex;
      return null;
    }
  }

  @Nullable public static Snapshot read(Context context) throws IOException
  {
    byte[] bytes = readRaw(context);
    return bytes == null ? null : decode(bytes);
  }

  public static void write(Context context, Snapshot snapshot) throws IOException
  {
    byte[] bytes = encode(snapshot);
    AtomicFile target = file(context);
    FileOutputStream out = target.startWrite();
    try { out.write(bytes); target.finishWrite(out); }
    catch (IOException | RuntimeException ex) { target.failWrite(out); throw ex; }
    if (!Arrays.equals(bytes,readRaw(context))) throw new IOException("Recovery write not verified");
  }

  public static void clear(Context context) throws IOException
  {
    file(context).delete();
    if (readRaw(context) != null) throw new IOException("Recovery deletion failed");
  }

  public static boolean clearIfUnchanged(Context context, Snapshot expected) throws IOException
  {
    if (!Arrays.equals(encode(expected),readRaw(context))) return false;
    clear(context);
    return true;
  }
}
