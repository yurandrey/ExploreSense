package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Explicit repair of an absent, previously confirmed Markdown document.
 * Never adopt unknown bytes, infer deletion or overwrite a managed file. */
public final class WorkspaceMarkdownRestore
{
  private WorkspaceMarkdownRestore() {}

  public static final class Plan
  {
    public final WorkspaceNote note;
    public final String head, name, reviewId;
    public final WorkspaceMarkdownInventory before, after;

    private Plan(WorkspaceNote note, String head, WorkspaceMarkdownInventory before,
        WorkspaceMarkdownInventory after) throws IOException
    {
      this.note = note;
      this.head = head;
      this.name = WorkspaceMarkdownFile.filename(note);
      this.before = before;
      this.after = after;
      reviewId = WorkspaceRevision.sha256((note.id + "\n" + head + "\n" +
          WorkspaceRevision.sha256(note.encode())).getBytes(StandardCharsets.US_ASCII));
    }
  }

  private static Plan plan(WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory inventory,
      Map<UUID, String> projected, UUID target, String head, boolean allowPresent) throws IOException
  {
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, target, head);
    var history = snapshot.history(target, WorkspaceNote.KIND);
    if (history.state() != WorkspaceHistory.State.LIVE || !history.headIds().equals(Set.of(head)))
      throw new IOException("Missing Markdown restore source changed");
    var note = WorkspaceNote.decode(history.heads().get(0));
    String name = WorkspaceMarkdownFile.filename(note);
    if (projected.containsKey(target))
    {
      String base = projected.get(target);
      var revisions = snapshot.revisionsFor(target, WorkspaceNote.KIND);
      boolean valid = false;
      for (var revision : revisions)
        if (!revision.deleted() && revision.id().equals(base) &&
            (head.equals(base) || WorkspaceMapOwnership.descendsFrom(revisions, head, base)))
          valid = true;
      if (!valid) throw new IOException("Missing Markdown restore baseline diverged");
    }
    List<WorkspaceMarkdownInventory.FileEntry> others = new ArrayList<>();
    boolean present = false;
    for (var file : inventory.files)
    {
      if (file.note != null && target.equals(file.note.id))
      {
        if (!allowPresent || present || !file.folder.equals(note.folder) || !file.name.equals(name) ||
            !Arrays.equals(file.note.encode(), note.encode()))
          throw new IOException("Markdown restore file already exists or differs");
        present = true;
      }
      else
      {
        if (file.folder.equalsIgnoreCase(note.folder) && file.name.equalsIgnoreCase(name))
          throw new IOException("Markdown restore path occupied");
        others.add(file);
      }
    }
    var before = new WorkspaceMarkdownInventory(others);
    others.add(new WorkspaceMarkdownInventory.FileEntry(note.folder, name,
        note.text.getBytes(StandardCharsets.UTF_8)));
    return new Plan(note, head, before, new WorkspaceMarkdownInventory(others));
  }

  public static Plan prepare(WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory inventory,
      Map<UUID, String> projected, UUID target, String head) throws IOException
  {
    WorkspaceMarkdownUpdateJournal.requireIdle(snapshot, target);
    return plan(snapshot, inventory, projected, target, head, false);
  }

  public static Plan recover(WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory inventory,
      Map<UUID, String> projected, UUID target, WorkspaceRevision intent, String head) throws IOException
  {
    WorkspaceMarkdownUpdateJournal.requireRestore(snapshot, target, intent, head);
    return plan(snapshot, inventory, projected, target, head, true);
  }

  public enum Phase { ABSENT, STAGED, RESTORED, INCOMPLETE, AMBIGUOUS }

  public static Phase phase(byte[] original, byte[] stage, byte[] backup, WorkspaceNote note)
  {
    byte[] expected = note.text.getBytes(StandardCharsets.UTF_8);
    if (backup != null) return Phase.AMBIGUOUS;
    if (original == null)
    {
      if (stage == null) return Phase.ABSENT;
      if (Arrays.equals(stage, expected)) return Phase.STAGED;
      return Phase.INCOMPLETE;
    }
    else if (stage == null && Arrays.equals(original, expected)) return Phase.RESTORED;
    return Phase.AMBIGUOUS;
  }

  public static boolean canResume(Phase phase)
  {
    return phase == Phase.ABSENT || phase == Phase.STAGED || phase == Phase.RESTORED;
  }

  public static boolean canCancel(Phase phase)
  {
    return phase == Phase.ABSENT || phase == Phase.STAGED || phase == Phase.INCOMPLETE;
  }

  public static String recoveryReview(Plan plan, WorkspaceRevision intent, Phase phase) throws IOException
  {
    if (intent == null || phase == null || !WorkspaceMarkdownUpdateJournal.KIND.equals(intent.kind()) ||
        !WorkspaceMarkdownUpdateJournal.objectId(plan.note.id).equals(intent.objectId()))
      throw new IOException("Invalid missing-file recovery review");
    return WorkspaceRevision.sha256((plan.reviewId + "\n" + intent.id() + "\n" + phase.name())
        .getBytes(StandardCharsets.US_ASCII));
  }
}
