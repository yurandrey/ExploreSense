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

  /** Reconstruct the expected inventories from a pending immutable intent.
   * The current inventory may lack the managed file after the backup rename.
   * This plan authorizes observation/finalization only, never a new write. */
  public static Plan recoveryPlan(WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory inventory,
      Map<UUID, String> projected, UUID target, String reviewedIntent) throws IOException
  {
    var state = WorkspaceMarkdownUpdateJournal.inspect(snapshot, target);
    if (!state.pending || state.restoring || state.moving || state.deleting || state.conflict || state.record == null ||
        !state.record.id().equals(reviewedIntent) || !state.base.equals(projected.get(target)))
      throw new IOException("Markdown recovery intent or checkpoint changed");
    var provenance = WorkspaceMarkdownProvenance.inspect(snapshot, target);
    if (!provenance.verified || provenance.conflict ||
        !(state.base.equals(provenance.head) || state.head.equals(provenance.head)))
      throw new IOException("Markdown recovery provenance changed");
    WorkspaceNote previous = null, desired = null;
    for (var revision : snapshot.revisionsFor(target, WorkspaceNote.KIND))
    {
      if (revision.id().equals(state.base)) previous = WorkspaceNote.decode(revision);
      if (revision.id().equals(state.head)) desired = WorkspaceNote.decode(revision);
    }
    if (previous == null || desired == null ||
        !snapshot.history(target, WorkspaceNote.KIND).headIds().equals(Set.of(state.head)))
      throw new IOException("Markdown recovery history changed");
    String name = WorkspaceMarkdownFile.filename(previous);
    List<WorkspaceMarkdownInventory.FileEntry> others = new ArrayList<>();
    boolean found = false;
    for (var file : inventory.files)
    {
      if (file.note != null && target.equals(file.note.id))
      {
        if (found || !file.folder.equals(previous.folder) || !file.name.equals(name) ||
            !(Arrays.equals(file.note.encode(), previous.encode()) ||
              Arrays.equals(file.note.encode(), desired.encode())))
          throw new IOException("Markdown recovery file diverged");
        found = true;
      }
      else
      {
        if (file.folder.equalsIgnoreCase(previous.folder) && file.name.equalsIgnoreCase(name))
          throw new IOException("Markdown recovery path occupied");
        others.add(file);
      }
    }
    var without = new WorkspaceMarkdownInventory(others);
    var oldFiles = new ArrayList<>(others);
    oldFiles.add(new WorkspaceMarkdownInventory.FileEntry(previous.folder, name,
        previous.text.getBytes(StandardCharsets.UTF_8)));
    others.add(new WorkspaceMarkdownInventory.FileEntry(desired.folder, name,
        desired.text.getBytes(StandardCharsets.UTF_8)));
    return new Plan(previous, desired, state.base, state.head, name,
        new WorkspaceMarkdownInventory(oldFiles), new WorkspaceMarkdownInventory(others), without);
  }

  /** Classify observations of the managed file plus the operation's private
   * staging/backup artifacts. Null means absent, never empty. */
  public enum Phase { INITIAL, STAGED, BACKED_UP, PROMOTED, STAGE_INCOMPLETE, BACKUP_ONLY, AMBIGUOUS }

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
      return Phase.STAGE_INCOMPLETE;
    }
    if (Arrays.equals(backup, old))
    {
      if (original == null)
        return Arrays.equals(staged, next) ? Phase.BACKED_UP : Phase.BACKUP_ONLY;
      if (Arrays.equals(original, next) && staged == null) return Phase.PROMOTED;
    }
    return Phase.AMBIGUOUS;
  }

  public enum RecoveryAction { RESUME, CANCEL, FINISH }

  /** No destructive repair of an ambiguous artifact set. A fully promoted
   * replacement may only be finalized; it cannot be rolled back silently. */
  public static Set<RecoveryAction> recoveryActions(Phase phase)
  {
    switch (phase)
    {
      case INITIAL:
      case STAGED:
      case BACKED_UP:
        return Set.of(RecoveryAction.RESUME, RecoveryAction.CANCEL);
      case STAGE_INCOMPLETE:
      case BACKUP_ONLY:
        return Set.of(RecoveryAction.CANCEL);
      case PROMOTED:
        return Set.of(RecoveryAction.FINISH);
      default:
        return Set.of();
    }
  }

  /** Bind the explicit recovery review to the immutable intent and exact
   * observed phase, not a generic permission to retry a file write. */
  public static String recoveryReview(Plan plan, WorkspaceRevision intent, Phase phase)
      throws IOException
  {
    if (intent == null || phase == null || !WorkspaceMarkdownUpdateJournal.KIND.equals(intent.kind()) ||
        !WorkspaceMarkdownUpdateJournal.objectId(plan.previous.id).equals(intent.objectId()))
      throw new IOException("Invalid Markdown recovery review");
    return WorkspaceRevision.sha256((plan.reviewId + "\n" + intent.id() + "\n" + phase.name())
        .getBytes(StandardCharsets.US_ASCII));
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
