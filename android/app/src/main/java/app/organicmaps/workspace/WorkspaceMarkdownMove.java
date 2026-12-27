package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Reviewed relocation of a managed Markdown note. The original bytes
 * are retained as a backup; the new path may also contain an edited body.
 * Relative links and attachments are not rewritten or moved implicitly. */
public final class WorkspaceMarkdownMove
{
  private WorkspaceMarkdownMove() {}

  public static final class Plan
  {
    public final WorkspaceNote previous, desired;
    public final String base, head, oldName, newName, reviewId;
    public final WorkspaceMarkdownInventory before, withoutOriginal, after;

    private Plan(WorkspaceNote previous, WorkspaceNote desired, String base, String head,
        WorkspaceMarkdownInventory before, WorkspaceMarkdownInventory withoutOriginal,
        WorkspaceMarkdownInventory after) throws IOException
    {
      this.previous = previous;
      this.desired = desired;
      this.base = base;
      this.head = head;
      oldName = WorkspaceMarkdownFile.filename(previous);
      newName = WorkspaceMarkdownFile.filename(desired);
      this.before = before;
      this.withoutOriginal = withoutOriginal;
      this.after = after;
      reviewId = WorkspaceRevision.sha256((previous.id + "\n" + base + "\n" + head + "\n" +
          WorkspaceRevision.sha256(previous.encode()) + "\n" + WorkspaceRevision.sha256(desired.encode()))
          .getBytes(StandardCharsets.US_ASCII));
    }
  }

  private static String path(String folder, String name)
  {
    return folder.isEmpty() ? name : folder + "/" + name;
  }

  /** Case-only path changes need a separate provider-specific protocol. */
  static void requireDistinctPaths(WorkspaceNote old, WorkspaceNote next) throws IOException
  {
    if (!old.id.equals(next.id) ||
        path(old.folder, WorkspaceMarkdownFile.filename(old)).equalsIgnoreCase(
            path(next.folder, WorkspaceMarkdownFile.filename(next))))
      throw new IOException("Markdown move requires distinct paths");
    String[] a = old.folder.split("/", -1), b = next.folder.split("/", -1);
    for (int i = 0; i < Math.min(a.length, b.length); i++)
    {
      if (!a[i].equalsIgnoreCase(b[i])) break;
      if (!a[i].equals(b[i])) throw new IOException("Case-only Markdown folder change");
    }
  }

  private static Plan plan(WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory inventory,
      Map<UUID, String> projected, UUID target, String base, String head, boolean recovery) throws IOException
  {
    if (!WorkspaceRevision.validHash(base) || !WorkspaceRevision.validHash(head) ||
        !base.equals(projected.get(target)))
      throw new IOException("Markdown move checkpoint changed");
    var provenance = WorkspaceMarkdownProvenance.inspect(snapshot, target);
    if (!provenance.verified || provenance.conflict ||
        !(base.equals(provenance.head) || recovery && head.equals(provenance.head)))
      throw new IOException("Markdown move provenance changed");
    var history = snapshot.history(target, WorkspaceNote.KIND);
    var revisions = snapshot.revisionsFor(target, WorkspaceNote.KIND);
    if (history.state() != WorkspaceHistory.State.LIVE || !history.headIds().equals(Set.of(head)) ||
        !WorkspaceMapOwnership.descendsFrom(revisions, head, base))
      throw new IOException("Markdown move history changed");
    WorkspaceNote previous = null;
    for (var revision : revisions)
      if (revision.id().equals(base)) previous = WorkspaceNote.decode(revision);
    if (previous == null) throw new IOException("Missing Markdown move source");
    WorkspaceNote desired = WorkspaceNote.decode(history.heads().get(0));
    requireDistinctPaths(previous, desired);
    String oldName = WorkspaceMarkdownFile.filename(previous), newName = WorkspaceMarkdownFile.filename(desired);
    String oldPath = path(previous.folder, oldName), newPath = path(desired.folder, newName);
    List<WorkspaceMarkdownInventory.FileEntry> others = new ArrayList<>();
    boolean found = false;
    for (var file : inventory.files)
    {
      if (file.note != null && target.equals(file.note.id))
      {
        boolean old = oldPath.equals(file.path()) && Arrays.equals(file.note.encode(), previous.encode());
        boolean next = newPath.equals(file.path()) && Arrays.equals(file.note.encode(), desired.encode());
        if (found || !(old || recovery && next)) throw new IOException("Markdown move file diverged");
        found = true;
      }
      else
      {
        if (file.path().equalsIgnoreCase(oldPath) || file.path().equalsIgnoreCase(newPath))
          throw new IOException("Markdown move path occupied");
        others.add(file);
      }
    }
    if (!recovery && !found) throw new IOException("Markdown move source missing");
    var without = new WorkspaceMarkdownInventory(others);
    var oldFiles = new ArrayList<>(others);
    oldFiles.add(new WorkspaceMarkdownInventory.FileEntry(previous.folder, oldName,
        previous.text.getBytes(StandardCharsets.UTF_8)));
    others.add(new WorkspaceMarkdownInventory.FileEntry(desired.folder, newName,
        desired.text.getBytes(StandardCharsets.UTF_8)));
    return new Plan(previous, desired, base, head, new WorkspaceMarkdownInventory(oldFiles),
        without, new WorkspaceMarkdownInventory(others));
  }

  public static Plan prepare(WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory files,
      Map<UUID, String> projected, UUID target, String head) throws IOException
  {
    WorkspaceMarkdownUpdateJournal.requireIdle(snapshot, target);
    return plan(snapshot, files, projected, target, projected.get(target), head, false);
  }

  public static Plan recover(WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory files,
      Map<UUID, String> projected, UUID target, WorkspaceRevision intent, String head) throws IOException
  {
    var state = WorkspaceMarkdownUpdateJournal.inspect(snapshot, target);
    WorkspaceMarkdownUpdateJournal.requireMove(snapshot, target, intent, state.base, head);
    return plan(snapshot, files, projected, target, state.base, head, true);
  }

  public static WorkspaceMarkdownUpdate.Phase phase(byte[] original, byte[] destination,
      byte[] stage, byte[] backup, Plan plan)
  {
    // The common replacement classifier has one original path. With two
    // paths, the observed new file must be at the actual destination.
    if (destination != null && (original != null || stage != null))
      return WorkspaceMarkdownUpdate.Phase.AMBIGUOUS;
    byte[] old = plan.previous.text.getBytes(StandardCharsets.UTF_8);
    byte[] next = plan.desired.text.getBytes(StandardCharsets.UTF_8);
    if (destination == null && Arrays.equals(original, old) && backup == null)
    {
      if (stage == null) return WorkspaceMarkdownUpdate.Phase.INITIAL;
      if (Arrays.equals(stage, next)) return WorkspaceMarkdownUpdate.Phase.STAGED;
      return WorkspaceMarkdownUpdate.Phase.STAGE_INCOMPLETE;
    }
    if (original == null && Arrays.equals(backup, old))
    {
      if (destination == null)
        return Arrays.equals(stage, next) ? WorkspaceMarkdownUpdate.Phase.BACKED_UP :
            WorkspaceMarkdownUpdate.Phase.BACKUP_ONLY;
      if (Arrays.equals(destination, next) && stage == null)
        return WorkspaceMarkdownUpdate.Phase.PROMOTED;
    }
    return WorkspaceMarkdownUpdate.Phase.AMBIGUOUS;
  }

  public static String recoveryReview(Plan plan, WorkspaceRevision intent, WorkspaceMarkdownUpdate.Phase phase)
      throws IOException
  {
    if (intent == null || phase == null || !WorkspaceMarkdownUpdateJournal.KIND.equals(intent.kind()) ||
        !WorkspaceMarkdownUpdateJournal.objectId(plan.previous.id).equals(intent.objectId()))
      throw new IOException("Invalid Markdown move recovery review");
    return WorkspaceRevision.sha256((plan.reviewId + "\n" + intent.id() + "\n" + phase.name())
        .getBytes(StandardCharsets.US_ASCII));
  }

  public static void verifyHistory(WorkspaceReplica.Snapshot snapshot, Plan plan) throws IOException
  {
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, plan.previous.id, plan.base);
    var history = snapshot.history(plan.previous.id, WorkspaceNote.KIND);
    if (history.state() != WorkspaceHistory.State.LIVE || !history.headIds().equals(Set.of(plan.head)) ||
        !Arrays.equals(history.heads().get(0).payload(), plan.desired.encode()))
      throw new IOException("Markdown move history changed");
  }
}
