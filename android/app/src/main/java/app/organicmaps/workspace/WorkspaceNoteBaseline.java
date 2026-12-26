package app.organicmaps.workspace;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Small device-local checkpoint. Content lives in the immutable revision
 * store, not a second copy of the note body. */
public final class WorkspaceNoteBaseline
{
  private static final int MAGIC = 0x45534e42;
  private WorkspaceNoteBaseline() {}

  public static void write(DataOutputStream out, Map<UUID, String> heads) throws IOException
  {
    if (heads.size() > 10000) throw new IOException("Note baseline limit");
    out.writeInt(MAGIC);
    out.writeInt(heads.size());
    for (Map.Entry<UUID, String> entry : new TreeMap<>(heads).entrySet())
    {
      if (!WorkspaceRevision.validHash(entry.getValue())) throw new IOException("Invalid baseline hash");
      out.writeLong(entry.getKey().getMostSignificantBits());
      out.writeLong(entry.getKey().getLeastSignificantBits());
      out.writeUTF(entry.getValue());
    }
  }

  public static Map<UUID, String> read(DataInputStream in) throws IOException
  {
    if (in.readInt() != MAGIC) throw new IOException("Unknown note baseline format");
    int count = in.readInt();
    if (count < 0 || count > 10000) throw new IOException("Note baseline limit");
    Map<UUID, String> heads = new TreeMap<>();
    for (int i = 0; i < count; i++)
    {
      UUID id = new UUID(in.readLong(), in.readLong());
      String hash = in.readUTF();
      if (!WorkspaceRevision.validHash(hash) || heads.put(id, hash) != null)
        throw new IOException("Invalid note baseline");
    }
    if (in.read() != -1) throw new IOException("Trailing note baseline data");
    return Collections.unmodifiableMap(heads);
  }
}
