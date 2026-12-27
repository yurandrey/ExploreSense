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
  private static final int LEGACY_MAGIC = 0x45534131;
  private static final int MAGIC = 0x45534132;
  private static final Object LOCK = new Object();
  public final UUID id;
  public final Uri tree;
  public final UUID epoch;

  private ActiveWorkspace(UUID id, Uri tree, UUID epoch)
  {
    this.id = Objects.requireNonNull(id);
    this.epoch = Objects.requireNonNull(epoch);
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
      ActiveWorkspace result = null;
      int magic;
      try (DataInputStream in = new DataInputStream(file.openRead()))
      {
        magic = in.readInt();
        if (magic != MAGIC && magic != LEGACY_MAGIC) throw new IOException("Unknown active workspace format");
        if (in.readBoolean())
        {
          UUID id = new UUID(in.readLong(), in.readLong());
          Uri tree = Uri.parse(in.readUTF());
          UUID epoch = magic == MAGIC ? new UUID(in.readLong(), in.readLong()) : UUID.randomUUID();
          result = new ActiveWorkspace(id, tree, epoch);
        }
        if (in.read() != -1) throw new IOException("Trailing active workspace data");
      }
      catch (FileNotFoundException ex)
      {
        File base = file.getBaseFile();
        if (base.exists() || new File(base.getPath() + ".bak").exists() ||
            new File(base.getPath() + ".new").exists()) throw ex;
        return null;
      }
      catch (IllegalArgumentException ex) { throw new IOException("Invalid active workspace", ex); }
      // A legacy selection is migrated once, only after full validation.
      // Failure blocks reconciliation instead of inventing an ephemeral epoch.
      if (magic == LEGACY_MAGIC && result != null) write(context, result);
      return result;
    }
  }

  private static void write(Context context, ActiveWorkspace selection) throws IOException
  {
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
        out.writeLong(selection.epoch.getMostSignificantBits());
        out.writeLong(selection.epoch.getLeastSignificantBits());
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
      ActiveWorkspace selection = new ActiveWorkspace(workspace.id(), workspace.tree(), UUID.randomUUID());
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
      if (expected == null) throw new IOException("No active workspace");
      return expected.epoch;
    }
  }

  /** Serialize the final native action with changes to the local workspace binding. */
  static boolean withOwnershipEpoch(Context context, ActiveWorkspace expected, UUID epoch,
                                    java.util.function.BooleanSupplier action) throws IOException
  {
    synchronized (LOCK)
    {
      requireCurrent(context, expected);
      return expected != null && expected.epoch.equals(epoch) && action.getAsBoolean();
    }
  }

  interface CheckedAction { void run() throws IOException; }

  /** Keep binding changes out of a short local catalog/checkpoint commit. */
  static void withCurrent(Context context, ActiveWorkspace expected, CheckedAction action) throws IOException
  {
    synchronized (LOCK)
    {
      requireCurrent(context, expected);
      action.run();
    }
  }

  /** Explicit device-local consent for this exact connection epoch.
   * Reconnecting or switching workspace cannot inherit consent. */
  public boolean automaticMarkdownEnabled(Context context)
  {
    synchronized (LOCK)
    {
      try
      {
        requireCurrent(context, this);
        AtomicFile state = new AtomicFile(new File(context.getNoBackupFilesDir(), "exploresense-markdown-auto"));
        try (DataInputStream in = new DataInputStream(state.openRead()))
        {
          boolean enabled = in.readInt() == 0x45534D41 &&
              epoch.equals(new UUID(in.readLong(), in.readLong()));
          return enabled && in.read() == -1;
        }
      }
      catch (IOException | RuntimeException ex) { return false; }
    }
  }

  public void setAutomaticMarkdownEnabled(Context context, boolean enabled) throws IOException
  {
    synchronized (LOCK)
    {
      requireCurrent(context, this);
      AtomicFile state = new AtomicFile(new File(context.getNoBackupFilesDir(), "exploresense-markdown-auto"));
      FileOutputStream stream = state.startWrite();
      try
      {
        DataOutputStream out = new DataOutputStream(stream);
        out.writeInt(0x45534D41);
        UUID consent = enabled ? epoch : new UUID(0, 0);
        out.writeLong(consent.getMostSignificantBits());
        out.writeLong(consent.getLeastSignificantBits());
        out.flush();
        state.finishWrite(stream);
      }
      catch (IOException | RuntimeException ex)
      {
        state.failWrite(stream);
        throw ex;
      }
      if (automaticMarkdownEnabled(context) != enabled)
        throw new IOException("Markdown automatic mode not verified");
    }
  }

  public SafWorkspace open(Context context) throws IOException
  {
    requireCurrent(context, this);
    return SafWorkspace.open(context, tree, id);
  }

  @Override public boolean equals(Object other)
  {
    return other instanceof ActiveWorkspace binding && id.equals(binding.id) && tree.equals(binding.tree) &&
        epoch.equals(binding.epoch);
  }

  @Override public int hashCode() { return Objects.hash(id, tree, epoch); }
}
