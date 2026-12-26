package app.organicmaps.workspace;

import android.content.Context;
import android.util.AtomicFile;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

/** Private per-workspace installation identity. Not included in portable backup.
 * Reinstall creates a new identity unless a future explicit recovery UI adopts one. */
public final class WorkspaceDeviceIdentity
{
  private static final int MAGIC = 0x45534431;
  private static final Object LOCK = new Object();
  private final UUID id;
  private final String name;

  private WorkspaceDeviceIdentity(UUID id, String name)
  {
    this.id = id;
    this.name = checkedName(name);
  }

  public UUID id() { return id; }
  public String name() { return name; }

  private static String checkedName(String name)
  {
    if (name == null || name.isEmpty() || name.length() > 120 || !name.equals(name.trim()) ||
        !StandardCharsets.UTF_8.newEncoder().canEncode(name))
      throw new IllegalArgumentException("Invalid device name");
    for (int i = 0; i < name.length(); i++)
      if (Character.isISOControl(name.charAt(i))) throw new IllegalArgumentException("Invalid device name");
    return name;
  }

  private static AtomicFile file(Context context, UUID workspace) throws IOException
  {
    if (workspace == null) throw new IllegalArgumentException("Missing workspace ID");
    File dir = new File(context.getNoBackupFilesDir(), "exploresense-workspace-devices");
    if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory())
      throw new IOException("Cannot create device identity directory");
    return new AtomicFile(new File(dir, workspace.toString() + ".identity"));
  }

  private byte[] encode() throws IOException
  {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (DataOutputStream out = new DataOutputStream(bytes))
    {
      out.writeInt(MAGIC);
      out.writeLong(id.getMostSignificantBits());
      out.writeLong(id.getLeastSignificantBits());
      out.writeUTF(name);
    }
    return bytes.toByteArray();
  }

  private static WorkspaceDeviceIdentity read(AtomicFile file) throws IOException
  {
    try (DataInputStream in = new DataInputStream(file.openRead()))
    {
      // The record is small and the UTF field is bounded by the binary format.
      if (in.readInt() != MAGIC) throw new IOException("Unknown device identity");
      UUID id = new UUID(in.readLong(), in.readLong());
      WorkspaceDeviceIdentity value = new WorkspaceDeviceIdentity(id, in.readUTF());
      if (in.read() != -1) throw new IOException("Trailing device identity data");
      return value;
    }
    catch (IllegalArgumentException ex) { throw new IOException("Invalid device identity", ex); }
  }

  private static void write(AtomicFile file, WorkspaceDeviceIdentity value) throws IOException
  {
    byte[] bytes = value.encode();
    FileOutputStream out = file.startWrite();
    try
    {
      out.write(bytes);
      file.finishWrite(out);
    }
    catch (IOException | RuntimeException ex)
    {
      file.failWrite(out);
      throw ex;
    }
    if (!Arrays.equals(bytes, read(file).encode())) throw new IOException("Identity write not verified");
  }

  public static WorkspaceDeviceIdentity open(Context context, UUID workspace, String initialName) throws IOException
  {
    synchronized (LOCK)
    {
      AtomicFile file = file(context, workspace);
      try { return read(file); }
      catch (FileNotFoundException ex)
      {
        File base = file.getBaseFile();
        if (base.exists() || new File(base.getPath() + ".bak").exists() ||
            new File(base.getPath() + ".new").exists()) throw ex;
      }
      WorkspaceDeviceIdentity identity = new WorkspaceDeviceIdentity(UUID.randomUUID(), initialName);
      write(file, identity);
      return identity;
    }
  }

  public static WorkspaceDeviceIdentity rename(Context context, UUID workspace, String name) throws IOException
  {
    synchronized (LOCK)
    {
      AtomicFile file = file(context, workspace);
      WorkspaceDeviceIdentity previous = read(file);
      WorkspaceDeviceIdentity next = new WorkspaceDeviceIdentity(previous.id, name);
      write(file, next);
      return next;
    }
  }
}
