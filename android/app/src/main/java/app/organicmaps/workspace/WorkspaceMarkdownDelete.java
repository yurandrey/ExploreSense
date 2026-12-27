package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Materialize an explicit shared tombstone by retiring the exact confirmed
 * document to a retained non-Markdown backup. Absence is never deletion. */
public final class WorkspaceMarkdownDelete
{
  private WorkspaceMarkdownDelete() {}

  public static final class Plan
  {
    public final WorkspaceNote previous;
    public final String base, head, name, reviewId;
    public final WorkspaceMarkdownInventory before, after;

    private Plan(WorkspaceNote previous, String base, String head,
        WorkspaceMarkdownInventory before, WorkspaceMarkdownInventory after) throws IOException
    {
      this.previous = previous;
      this.base = base;
      this.head = head;
      this.before = before;
      this.after = after;
      name = WorkspaceMarkdownFile.filename(previous);
      reviewId = WorkspaceRevision.sha256((previous.id + "\n" + base + "\n" + head + "\n" +
          WorkspaceRevision.sha256(previous.encode())).getBytes(StandardCharsets.US_ASCII));
    }
  }

  private static Plan plan(WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory files,
      Map<UUID, String> projected, UUID target, String base, String head, boolean recovery) throws IOException
  {
    if (target == null || !WorkspaceRevision.validHash(base) || !WorkspaceRevision.validHash(head) ||
        !base.equals(projected.get(target)))
      throw new IOException("Markdown deletion checkpoint changed");
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, target, base);
    var history = snapshot.history(target, WorkspaceNote.KIND);
    var revisions = snapshot.revisionsFor(target, WorkspaceNote.KIND);
    if (history.state() != WorkspaceHistory.State.DELETED || !history.headIds().equals(Set.of(head)) ||
        !WorkspaceMapOwnership.descendsFrom(revisions, head, base))
      throw new IOException("Markdown deletion needs a sole descendant tombstone");
    WorkspaceNote previous = null;
    for (var revision : revisions)
      if (revision.id().equals(base) && !revision.deleted()) previous = WorkspaceNote.decode(revision);
    if (previous == null) throw new IOException("Missing Markdown deletion source");
    String name = WorkspaceMarkdownFile.filename(previous);
    var others = new ArrayList<WorkspaceMarkdownInventory.FileEntry>();
    boolean found = false;
    for (var file : files.files)
    {
      if (file.note != null && target.equals(file.note.id))
      {
        if (found || !file.folder.equals(previous.folder) || !file.name.equals(name) ||
            !Arrays.equals(file.note.encode(), previous.encode()))
          throw new IOException("Markdown deletion source diverged");
        found = true;
      }
      else
      {
        if (file.folder.equalsIgnoreCase(previous.folder) && file.name.equalsIgnoreCase(name))
          throw new IOException("Ambiguous Markdown deletion path");
        others.add(file);
      }
    }
    if (!recovery && !found) throw new IOException("Absent file cannot authorize deletion");
    var after = new WorkspaceMarkdownInventory(others);
    others.add(new WorkspaceMarkdownInventory.FileEntry(previous.folder, name,
        previous.text.getBytes(StandardCharsets.UTF_8)));
    return new Plan(previous, base, head, new WorkspaceMarkdownInventory(others), after);
  }

  public static Plan prepare(WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory files,
      Map<UUID, String> projected, UUID target, String head) throws IOException
  {
    WorkspaceMarkdownUpdateJournal.requireIdle(snapshot, target);
    var state = WorkspaceMarkdownUpdateJournal.inspect(snapshot, target);
    if (state.deleting && !state.cancelled)
      throw new IOException("Previously retired Markdown requires separate review");
    return plan(snapshot, files, projected, target, projected.get(target), head, false);
  }

  public static Plan recover(WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory files,
      Map<UUID, String> projected, UUID target, WorkspaceRevision intent, String head) throws IOException
  {
    var state = WorkspaceMarkdownUpdateJournal.inspect(snapshot, target);
    WorkspaceMarkdownUpdateJournal.requireDelete(snapshot, target, intent, state.base, head);
    return plan(snapshot, files, projected, target, state.base, head, true);
  }

  public enum Phase { ORIGINAL, RETIRED, AMBIGUOUS }

  public static Phase phase(byte[] original, byte[] backup, byte[] stage, WorkspaceNote previous)
  {
    byte[] expected = previous.text.getBytes(StandardCharsets.UTF_8);
    if (stage != null) return Phase.AMBIGUOUS;
    if (Arrays.equals(original, expected) && backup == null) return Phase.ORIGINAL;
    if (original == null && Arrays.equals(backup, expected)) return Phase.RETIRED;
    return Phase.AMBIGUOUS;
  }

  public static String recoveryReview(Plan plan, WorkspaceRevision intent, Phase phase) throws IOException
  {
    if (intent == null || phase == null || !WorkspaceMarkdownUpdateJournal.KIND.equals(intent.kind()) ||
        !WorkspaceMarkdownUpdateJournal.objectId(plan.previous.id).equals(intent.objectId()))
      throw new IOException("Invalid Markdown deletion recovery review");
    return WorkspaceRevision.sha256((plan.reviewId + "\n" + intent.id() + "\n" + phase.name())
        .getBytes(StandardCharsets.US_ASCII));
  }
}
