package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Reviewed body-only replacement. A change of directory or title requires
 * a separate move/rename protocol, not a destructive rewrite. */
public final class WorkspaceMarkdownUpdate
{
  private WorkspaceMarkdownUpdate() {}

  public static final class Plan
  {
    public final WorkspaceNote previous, desired;
    public final String base, head, name, reviewId;
    public final WorkspaceMarkdownInventory before, after, withoutOriginal;

    private Plan(WorkspaceNote previous, WorkspaceNote desired, String base, String head,
        String name, WorkspaceMarkdownInventory before, WorkspaceMarkdownInventory after,
        WorkspaceMarkdownInventory withoutOriginal)
    {
      this.previous = previous;
      this.desired = desired;
      this.base = base;
      this.head = head;
      this.name = name;
      this.before = before;
      this.after = after;
      this.withoutOriginal = withoutOriginal;
      reviewId = WorkspaceRevision.sha256((desired.id + "\n" + base + "\n" + head + "\n" +
          WorkspaceRevision.sha256(previous.encode()) + "\n" + WorkspaceRevision.sha256(desired.encode()))
          .getBytes(StandardCharsets.UTF_8));
    }
  }

  public static Plan prepare(WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory inventory,
      Map<UUID, String> projected, UUID target, String reviewedHead) throws IOException
  {
    if (target == null || !WorkspaceRevision.validHash(reviewedHead))
      throw new IOException("Invalid Markdown update request");
    String base = projected.get(target);
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, target, base);
    for (var item : inventory.review(snapshot, projected))
      if (item.id.equals(target) && item.action == WorkspaceMarkdownInventory.Action.SHARED_CHANGE &&
          item.head != null && item.head.id().equals(reviewedHead) && item.files.size() == 1)
      {
        var old = item.files.get(0);
        WorkspaceNote previous = old.note, desired = WorkspaceNote.decode(item.head);
        String name = WorkspaceMarkdownFile.filename(previous);
        if (!name.equals(old.name) || !previous.folder.equals(desired.folder) ||
            !previous.title.equals(desired.title) || previous.text.equals(desired.text))
          throw new IOException("Markdown move, rename or noncanonical path needs separate review");
        List<WorkspaceMarkdownInventory.FileEntry> others = new ArrayList<>(inventory.files);
        others.remove(old);
        for (var other : others)
          if (other.folder.equalsIgnoreCase(previous.folder) && other.name.equalsIgnoreCase(name))
            throw new IOException("Ambiguous Markdown update path");
        var without = new WorkspaceMarkdownInventory(others);
        others.add(new WorkspaceMarkdownInventory.FileEntry(desired.folder, name,
            desired.text.getBytes(StandardCharsets.UTF_8)));
        return new Plan(previous, desired, base, reviewedHead, name, inventory,
            new WorkspaceMarkdownInventory(others), without);
      }
    throw new IOException("Markdown update no longer eligible");
  }

  /** Classify observations of the managed file plus the operation's private
   * staging/backup artifacts. Null means absent, never empty. */
  public enum Phase { INITIAL, STAGED, BACKED_UP, PROMOTED, AMBIGUOUS }

  public static Phase phase(byte[] original, byte[] staged, byte[] backup,
      WorkspaceNote previous, WorkspaceNote desired)
  {
    if (!previous.id.equals(desired.id) || !previous.folder.equals(desired.folder) ||
        !previous.title.equals(desired.title) || previous.text.equals(desired.text)) return Phase.AMBIGUOUS;
    byte[] old = previous.text.getBytes(StandardCharsets.UTF_8);
    byte[] next = desired.text.getBytes(StandardCharsets.UTF_8);
    if (Arrays.equals(original, old) && backup == null)
    {
      if (staged == null) return Phase.INITIAL;
      if (Arrays.equals(staged, next)) return Phase.STAGED;
    }
    if (Arrays.equals(backup, old))
    {
      if (original == null && Arrays.equals(staged, next)) return Phase.BACKED_UP;
      if (Arrays.equals(original, next) && staged == null) return Phase.PROMOTED;
    }
    return Phase.AMBIGUOUS;
  }

  /** Verify exact sole current head and original confirmed source before
   * moving the old file. Does not require a file after backup rename. */
  public static void verifyHistory(WorkspaceReplica.Snapshot snapshot, Plan plan) throws IOException
  {
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, plan.previous.id, plan.base);
    var history = snapshot.history(plan.previous.id, WorkspaceNote.KIND);
    if (history.state() != WorkspaceHistory.State.LIVE || !history.headIds().equals(Set.of(plan.head)) ||
        !Arrays.equals(history.heads().get(0).payload(), plan.desired.encode()))
      throw new IOException("Markdown update history changed");
  }
}
