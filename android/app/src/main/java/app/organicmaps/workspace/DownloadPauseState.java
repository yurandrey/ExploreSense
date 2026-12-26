package app.organicmaps.workspace;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Device-local download pauses. Never part of portable desired resource scope. */
public final class DownloadPauseState
{
  private static final int MAGIC = 0x45535031; // ESP1
  private static final int MAX_IDS = 10000;
  private final boolean all;
  private final Set<UUID> ids;

  private DownloadPauseState(boolean all, Collection<UUID> ids)
  {
    this.all = all;
    this.ids = Collections.unmodifiableSet(new TreeSet<>(ids));
  }

  public static DownloadPauseState empty() { return new DownloadPauseState(false, Collections.emptySet()); }
  public boolean paused(UUID id) { return all || ids.contains(id); }
  public boolean hasPauses() { return all || !ids.isEmpty(); }
  public boolean allPaused() { return all; }

  public boolean sameState(DownloadPauseState other)
  {
    return other != null && all == other.all && ids.equals(other.ids);
  }

  public DownloadPauseState pause(Collection<UUID> selection)
  {
    if (selection.isEmpty()) return pauseAll();
    Set<UUID> next = new TreeSet<>(ids);
    next.addAll(selection);
    if (next.size() > MAX_IDS) return pauseAll();
    return new DownloadPauseState(all, next);
  }

  public DownloadPauseState pauseAll() { return new DownloadPauseState(true, ids); }

  /** A broad safety pause needs explicit resume-all. Do not clear it by
   * resuming one region after an unexpandable group cancellation. */
  public DownloadPauseState resume(Collection<UUID> selection)
  {
    Set<UUID> next = new TreeSet<>(ids);
    next.removeAll(selection);
    return new DownloadPauseState(all, next);
  }

  public void write(DataOutputStream out) throws IOException
  {
    out.writeInt(MAGIC);
    out.writeBoolean(all);
    out.writeInt(ids.size());
    for (UUID id : ids)
    {
      out.writeLong(id.getMostSignificantBits());
      out.writeLong(id.getLeastSignificantBits());
    }
  }

  public static DownloadPauseState read(DataInputStream in) throws IOException
  {
    if (in.readInt() != MAGIC) throw new IOException("Unknown pause format");
    boolean all = in.readBoolean();
    int count = in.readInt();
    if (count < 0 || count > MAX_IDS) throw new IOException("Pause count limit");
    Set<UUID> ids = new TreeSet<>();
    for (int i = 0; i < count; i++)
      if (!ids.add(new UUID(in.readLong(), in.readLong()))) throw new IOException("Duplicate pause ID");
    if (in.read() != -1) throw new IOException("Trailing pause data");
    return new DownloadPauseState(all, ids);
  }
}
