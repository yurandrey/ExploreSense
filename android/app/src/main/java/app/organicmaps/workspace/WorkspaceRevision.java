package app.organicmaps.workspace;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Immutable content-addressed revision envelope. Large attachments use separate
 * validated payload references; no timestamps are used to choose a winner. */
public final class WorkspaceRevision
{
  private static final int MAGIC = 0x45535231; // ESR1
  public static final int MAX_PAYLOAD = 16 * 1024 * 1024;
  public static final int MAX_PARENTS = 128;
  public static final int MAX_ENCODED = MAX_PAYLOAD + 16384;
  private final UUID objectId;
  private final UUID authorId;
  private final String kind;
  private final Set<String> parents;
  private final boolean deleted;
  private final byte[] payload;
  private final String id;

  public WorkspaceRevision(UUID objectId, UUID authorId, String kind, Collection<String> parents,
                           boolean deleted, byte[] payload)
  {
    if (objectId == null || authorId == null || kind == null || !kind.matches("[a-z][a-z0-9_-]{0,31}") ||
        parents == null || parents.size() > MAX_PARENTS || payload == null ||
        payload.length > MAX_PAYLOAD || (deleted && payload.length != 0))
      throw new IllegalArgumentException("Invalid revision");
    TreeSet<String> sorted = new TreeSet<>();
    for (String parent : parents)
      if (!validHash(parent) || !sorted.add(parent)) throw new IllegalArgumentException("Invalid parent");
    this.objectId = objectId;
    this.authorId = authorId;
    this.kind = kind;
    this.parents = Collections.unmodifiableSet(sorted);
    this.deleted = deleted;
    this.payload = payload.clone();
    this.id = sha256(encode());
  }

  public UUID objectId() { return objectId; }
  public UUID authorId() { return authorId; }
  public String kind() { return kind; }
  public Set<String> parents() { return parents; }
  public boolean deleted() { return deleted; }
  public byte[] payload() { return payload.clone(); }
  public int encodedSize() { return 45 + kind.length() + 66 * parents.size() + payload.length; }
  public String id() { return id; }

  public static boolean validHash(String text)
  {
    return text != null && text.matches("[0-9a-f]{64}");
  }

  public static String sha256(byte[] bytes)
  {
    try
    {
      byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
      char[] hex = "0123456789abcdef".toCharArray(), result = new char[64];
      for (int i = 0; i < hash.length; i++)
      {
        result[i * 2] = hex[(hash[i] & 255) >>> 4];
        result[i * 2 + 1] = hex[hash[i] & 15];
      }
      return new String(result);
    }
    catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
  }

  private static void writeUuid(DataOutputStream out, UUID id) throws IOException
  {
    out.writeLong(id.getMostSignificantBits());
    out.writeLong(id.getLeastSignificantBits());
  }

  private static UUID readUuid(DataInputStream in) throws IOException
  {
    return new UUID(in.readLong(), in.readLong());
  }

  public byte[] encode()
  {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (DataOutputStream out = new DataOutputStream(bytes))
    {
      out.writeInt(MAGIC);
      writeUuid(out, objectId);
      writeUuid(out, authorId);
      out.writeUTF(kind);
      out.writeShort(parents.size());
      for (String parent : parents) out.writeUTF(parent);
      out.writeBoolean(deleted);
      out.writeInt(payload.length);
      out.write(payload);
    }
    catch (IOException ex) { throw new IllegalStateException(ex); }
    return bytes.toByteArray();
  }

  /** Reject partial, corrupt, noncanonical and incorrectly named records. */
  public static WorkspaceRevision decode(String expectedId, byte[] bytes) throws IOException
  {
    if (!validHash(expectedId) || bytes == null || bytes.length > MAX_ENCODED ||
        !expectedId.equals(sha256(bytes))) throw new IOException("Revision checksum mismatch");
    try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes)))
    {
      if (in.readInt() != MAGIC) throw new IOException("Unknown revision format");
      UUID object = readUuid(in), author = readUuid(in);
      String kind = in.readUTF();
      int count = in.readUnsignedShort();
      if (count > MAX_PARENTS) throw new IOException("Parent limit");
      TreeSet<String> parents = new TreeSet<>();
      for (int i = 0; i < count; i++)
        if (!parents.add(in.readUTF())) throw new IOException("Duplicate parent");
      boolean deleted = in.readBoolean();
      int length = in.readInt();
      if (length < 0 || length > MAX_PAYLOAD || length != in.available())
        throw new IOException("Invalid payload size");
      byte[] payload = new byte[length];
      in.readFully(payload);
      WorkspaceRevision revision = new WorkspaceRevision(object, author, kind, parents, deleted, payload);
      if (!Arrays.equals(bytes, revision.encode())) throw new IOException("Noncanonical revision");
      return revision;
    }
    catch (IllegalArgumentException ex) { throw new IOException("Invalid revision", ex); }
  }
}
