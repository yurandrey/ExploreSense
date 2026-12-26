package app.organicmaps.workspace;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Advisory per-device snapshot; never a source of desired scope or removal authority. */
public final class AvailabilityReport
{
  private static final int MAGIC = 0x45534156;
  public static final int MAX_ENTRIES = 10000;
  public static final int MAX_BYTES = 48 + MAX_ENTRIES * 17 + 64;
  public static final long HEARTBEAT_MS = 30 * 60 * 1000L;
  public static final long STALE_MS = 2 * 60 * 60 * 1000L;
  private static final long FUTURE_TOLERANCE_MS = 5 * 60 * 1000L;
  public enum State { AVAILABLE, PENDING, UNAVAILABLE }
  public final UUID workspace, device;
  public final long observedAt;
  public final Map<UUID, State> entries;

  public AvailabilityReport(UUID workspace, UUID device, long observedAt, Map<UUID, State> entries)
  {
    if (workspace == null || device == null || observedAt <= 0 || entries == null || entries.size() > MAX_ENTRIES)
      throw new IllegalArgumentException("Invalid availability report");
    TreeMap<UUID, State> sorted = new TreeMap<>(entries);
    if (sorted.containsValue(null)) throw new IllegalArgumentException("Missing availability state");
    this.workspace = workspace;
    this.device = device;
    this.observedAt = observedAt;
    this.entries = Collections.unmodifiableMap(sorted);
  }

  public static String filename(UUID device) { return "availability-" + device + ".esstatus"; }
  public boolean stale(long now)
  {
    return observedAt > now && observedAt - now > FUTURE_TOLERANCE_MS ||
        now >= observedAt && now - observedAt >= STALE_MS;
  }
  public boolean shouldPublish(AvailabilityReport previous)
  {
    return previous == null || !workspace.equals(previous.workspace) || !device.equals(previous.device) ||
        !entries.equals(previous.entries) || previous.observedAt > observedAt ||
        observedAt - previous.observedAt >= HEARTBEAT_MS;
  }

  public byte[] encode() throws IOException
  {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (DataOutputStream out = new DataOutputStream(bytes))
    {
      out.writeInt(MAGIC);
      out.writeLong(workspace.getMostSignificantBits());
      out.writeLong(workspace.getLeastSignificantBits());
      out.writeLong(device.getMostSignificantBits());
      out.writeLong(device.getLeastSignificantBits());
      out.writeLong(observedAt);
      out.writeInt(entries.size());
      for (Map.Entry<UUID, State> entry : entries.entrySet())
      {
        out.writeLong(entry.getKey().getMostSignificantBits());
        out.writeLong(entry.getKey().getLeastSignificantBits());
        out.writeByte(entry.getValue().ordinal() + 1);
      }
    }
    byte[] body = bytes.toByteArray();
    bytes.write(WorkspaceRevision.sha256(body).getBytes(StandardCharsets.US_ASCII));
    return bytes.toByteArray();
  }

  public static AvailabilityReport decode(byte[] bytes, UUID expectedWorkspace, UUID expectedDevice) throws IOException
  {
    if (bytes == null || bytes.length < 112 || bytes.length > MAX_BYTES)
      throw new IOException("Availability size limit");
    byte[] body = Arrays.copyOf(bytes, bytes.length - 64);
    String hash = new String(bytes, body.length, 64, StandardCharsets.US_ASCII);
    if (!WorkspaceRevision.sha256(body).equals(hash)) throw new IOException("Availability checksum");
    try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(body)))
    {
      if (in.readInt() != MAGIC) throw new IOException("Unknown availability format");
      UUID workspace = new UUID(in.readLong(), in.readLong()), device = new UUID(in.readLong(), in.readLong());
      if (!workspace.equals(expectedWorkspace) || !device.equals(expectedDevice))
        throw new IOException("Availability identity mismatch");
      long timestamp = in.readLong();
      int count = in.readInt();
      if (count < 0 || count > MAX_ENTRIES || body.length != 48 + count * 17)
        throw new IOException("Invalid availability count");
      Map<UUID, State> entries = new TreeMap<>();
      UUID previous = null;
      for (int i = 0; i < count; i++)
      {
        UUID id = new UUID(in.readLong(), in.readLong());
        int state = in.readUnsignedByte();
        if (state < 1 || state > 3 || previous != null && previous.compareTo(id) >= 0)
          throw new IOException("Invalid availability entry");
        entries.put(id, State.values()[state - 1]);
        previous = id;
      }
      return new AvailabilityReport(workspace, device, timestamp, entries);
    }
    catch (IllegalArgumentException ex) { throw new IOException("Invalid availability report", ex); }
  }
}
