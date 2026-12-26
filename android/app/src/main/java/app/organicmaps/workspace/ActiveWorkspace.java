package app.organicmaps.workspace;

import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.AtomicFile;
import app.organicmaps.backup.LocalBackupDocuments;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Objects;
import java.util.UUID;

/** Device-local active binding, never included in the portable workspace or backup. */
public final class ActiveWorkspace
{
  private static final int MAGIC = 0x45534131;
  private static final Object LOCK = new Object();
  private static UUID ownershipEpoch = UUID.randomUUID();
  public final UUID id;
  public final Uri tree;

  private ActiveWorkspace(UUID id, Uri tree)
  {
    this.id = Objects.requireNonNull(id);
    if (!LocalBackupDocuments.isLocal(tree) || !DocumentsContract.isTreeUri(tree) ||
        tree.toString().length() > 4096)
      throw new IllegalArgumentException("Invalid workspace folder");
    this.tree = tree;
  }

  private static AtomicFile file(Context context)
  {
    return new AtomicFile(new File(context.getNoBackupFilesDir(), "exploresense-active-workspace"));
  }

  /** null means explicitly disconnected or never configured, not corrupt storage. */
  public static ActiveWorkspace read(Context context) throws IOException
  {
    synchronized (LOCK)
    {
      AtomicFile file = file(context);
      try (DataInputStream in = new DataInputStream(file.openRead()))
      {
        if (in.readInt() != MAGIC) throw new IOException("Unknown active workspace format");
        ActiveWorkspace result = null;
        if (in.readBoolean())
          result = new ActiveWorkspace(new UUID(in.readLong(), in.readLong()), Uri.parse(in.readUTF()));
        if (in.read() != -1) throw new IOException("Trailing active workspace data");
        return result;
      }
      catch (FileNotFoundException ex)
      {
        File base = file.getBaseFile();
        if (base.exists() || new File(base.getPath() + ".bak").exists() ||
            new File(base.getPath() + ".new").exists()) throw ex;
        return null;
      }
      catch (IllegalArgumentException ex) { throw new IOException("Invalid active workspace", ex); }
    }
  }

  private static void write(Context context, ActiveWorkspace selection) throws IOException
  {
    // Invalidate all process-local removal grants even after a failed switch.
    ownershipEpoch = UUID.randomUUID();
    AtomicFile file = file(context);
    FileOutputStream stream = file.startWrite();
    try
    {
      DataOutputStream out = new DataOutputStream(stream);
      out.writeInt(MAGIC);
      out.writeBoolean(selection != null);
      if (selection != null)
      {
        out.writeLong(selection.id.getMostSignificantBits());
        out.writeLong(selection.id.getLeastSignificantBits());
        out.writeUTF(selection.tree.toString());
      }
      out.flush();
      file.finishWrite(stream);
    }
    catch (IOException | RuntimeException ex)
    {
      file.failWrite(stream);
      throw ex;
    }
    if (!Objects.equals(selection, read(context))) throw new IOException("Binding write not verified");
  }

  public static ActiveWorkspace connect(Context context, Uri tree, int flags, boolean create,
                                         ActiveWorkspace previous) throws IOException
  {
    synchronized (LOCK)
    {
      requireCurrent(context, previous);
      if (create && previous != null) throw new IOException("Disconnect current workspace first");
      SafWorkspace.takeGrant(context, tree, flags);
      // Re-selecting a folder must not silently switch to a different workspace.
      SafWorkspace workspace = create ? SafWorkspace.create(context, tree) :
          SafWorkspace.open(context, tree, previous == null ? null : previous.id);
      ActiveWorkspace selection = new ActiveWorkspace(workspace.id(), workspace.tree());
      write(context, selection);
      return selection;
    }
  }

  public static void disconnect(Context context, ActiveWorkspace previous) throws IOException
  {
    synchronized (LOCK)
    {
      requireCurrent(context, previous);
      write(context, null);
      // Leave grants, private histories and shared files intact. Backup or another
      // feature may use the same grant; never revoke it here implicitly.
    }
  }

  public static void requireCurrent(Context context, ActiveWorkspace expected) throws IOException
  {
    if (!Objects.equals(read(context), expected)) throw new IOException("Active workspace changed");
  }

  /** Distinguish reconnecting the same UUID/URI from a continuously active binding. */
  public static UUID ownershipEpoch(Context context, ActiveWorkspace expected) throws IOException
  {
    synchronized (LOCK)
    {
      requireCurrent(context, expected);
      return ownershipEpoch;
    }
  }

  /** Serialize the final native action with changes to the local workspace binding. */
  static boolean withOwnershipEpoch(Context context, ActiveWorkspace expected, UUID epoch,
                                    java.util.function.BooleanSupplier action) throws IOException
  {
    synchronized (LOCK)
    {
      requireCurrent(context, expected);
      return ownershipEpoch.equals(epoch) && action.getAsBoolean();
    }
  }

  public SafWorkspace open(Context context) throws IOException
  {
    requireCurrent(context, this);
    return SafWorkspace.open(context, tree, id);
  }

  @Override public boolean equals(Object other)
  {
    return other instanceof ActiveWorkspace binding && id.equals(binding.id) && tree.equals(binding.tree);
  }

  @Override public int hashCode() { return Objects.hash(id, tree); }
}
