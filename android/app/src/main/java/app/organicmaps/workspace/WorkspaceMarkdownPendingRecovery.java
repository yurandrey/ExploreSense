package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/** Non-mutating reconciliation of competing pending live-file operations. The
 * actual file must already equal a confirmed version. All known pending
 * artifacts are inspected and retained; unknown bytes block recovery. */
public final class WorkspaceMarkdownPendingRecovery
{
  private WorkspaceMarkdownPendingRecovery() {}

  public static final class Artifact
  {
    public final WorkspaceRevision intent;
    public final String folder, stageFolder, stage, backup, oldName, newName;
    public final boolean oldPathAbsent, newPathAbsent;
    private final String oldHash, newHash;
    private final boolean backupAllowed;

    private Artifact(WorkspaceRevision intent, WorkspaceNote old, WorkspaceNote next,
        boolean beforePromotion, boolean restoring, boolean moving) throws IOException
    {
      this.intent = intent;
      folder = old.folder;
      stageFolder = next.folder;
      stage = WorkspaceMarkdownUpdateJournal.stageName(intent);
      backup = WorkspaceMarkdownUpdateJournal.backupName(intent);
      oldName = WorkspaceMarkdownFile.filename(old);
      newName = WorkspaceMarkdownFile.filename(next);
      oldHash = hash(old.text);
      newHash = hash(next.text);
      backupAllowed = !beforePromotion && !restoring;
      oldPathAbsent = moving && !beforePromotion;
      newPathAbsent = moving && beforePromotion;
    }
  }

  public static final class Observation
  {
    public final String stageHash, backupHash;

    /** Null denotes absence; a zero-length file has its own hash. */
    public Observation(byte[] stage, byte[] backup)
    {
      stageHash = stage == null ? null : WorkspaceRevision.sha256(stage);
      backupHash = backup == null ? null : WorkspaceRevision.sha256(backup);
    }

    @Override public boolean equals(Object other)
    {
      return other instanceof Observation value && java.util.Objects.equals(stageHash, value.stageHash) &&
          java.util.Objects.equals(backupHash, value.backupHash);
    }

    @Override public int hashCode() { return java.util.Objects.hash(stageHash, backupHash); }
  }

  public static final class Plan
  {
    public final UUID note;
    public final String anchor, current;
    public final Set<String> heads;
    public final WorkspaceNote materialized;
    public final List<Artifact> artifacts;

    private Plan(UUID note, String anchor, String current, Set<String> heads,
        WorkspaceNote materialized, List<Artifact> artifacts)
    {
      this.note = note;
      this.anchor = anchor;
      this.current = current;
      this.heads = Set.copyOf(heads);
      this.materialized = materialized;
      this.artifacts = List.copyOf(artifacts);
    }
  }

  private static String hash(String value)
  {
    return WorkspaceRevision.sha256(value.getBytes(StandardCharsets.UTF_8));
  }

  private static boolean includes(List<WorkspaceRevision> revisions, String head, String base)
  {
    return head.equals(base) || WorkspaceMapOwnership.descendsFrom(revisions, head, base);
  }

  public static Plan prepare(WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory files,
      Map<UUID, String> projected, UUID note, String anchor, Set<String> reviewedHeads) throws IOException
  {
    if (note == null || !WorkspaceRevision.validHash(anchor) || reviewedHeads == null ||
        !WorkspaceMarkdownUpdateJournal.inspect(snapshot, note).conflict)
      throw new IOException("No competing Markdown updates");
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, note, anchor);
    var journal = snapshot.history(WorkspaceMarkdownUpdateJournal.objectId(note), WorkspaceMarkdownUpdateJournal.KIND);
    if (!journal.headIds().equals(reviewedHeads) || reviewedHeads.size() > WorkspaceRevision.MAX_PARENTS)
      throw new IOException("Pending update review changed");
    var history = snapshot.history(note, WorkspaceNote.KIND);
    var revisions = snapshot.revisionsFor(note, WorkspaceNote.KIND);
    Map<String, WorkspaceRevision> versions = new TreeMap<>();
    for (var revision : revisions) versions.put(revision.id(), revision);
    if (history.state() != WorkspaceHistory.State.LIVE)
      throw new IOException("Pending recovery needs a sole live note");
    String current = history.heads().get(0).id();
    if (!includes(revisions, current, anchor)) throw new IOException("Confirmed file is not an ancestor");
    var source = WorkspaceNote.decode(versions.get(anchor));
    var name = WorkspaceMarkdownFile.filename(source);
    if (projected.containsKey(note))
    {
      String baselineId = projected.get(note);
      if (!WorkspaceRevision.validHash(baselineId)) throw new IOException("Invalid recovery checkpoint");
      var baseline = versions.get(baselineId);
      if (baseline == null || baseline.deleted() || !includes(revisions, anchor, baseline.id()))
        throw new IOException("Pending recovery checkpoint diverged");
    }
    WorkspaceMarkdownInventory.FileEntry actual = null;
    for (var file : files.files)
      if (file.note != null && note.equals(file.note.id))
      {
        if (actual != null) throw new IOException("Duplicate recovery file");
        actual = file;
      }
    if (actual == null || !name.equals(actual.name) || !Arrays.equals(actual.note.encode(), source.encode()))
      throw new IOException("Recovery requires exact confirmed canonical file");
    for (var file : files.files)
      if (file != actual && file.path().equalsIgnoreCase(actual.path()))
        throw new IOException("Ambiguous recovery file path");

    List<Artifact> artifacts = new ArrayList<>();
    for (var record : journal.heads())
    {
      String[] parts = new String(record.payload(), StandardCharsets.US_ASCII).split(":", -1);
      if ("delete_pending".equals(parts[3]))
        throw new IOException("Tombstone retirement needs separate review");
      boolean restoring = "restore_pending".equals(parts[3]);
      boolean moving = "move_pending".equals(parts[3]);
      boolean pending = "pending".equals(parts[3]) || restoring || moving;
      String base = pending || parts[3].endsWith("cancelled") || parts[3].startsWith("delete_aborted-")
          ? parts[1] : parts[2];
      if (!includes(revisions, anchor, base)) throw new IOException("Recovery would regress journal");
      if (!pending) continue;
      if (!includes(revisions, current, parts[2]))
        throw new IOException("Pending target not incorporated in current note");
      var old = WorkspaceNote.decode(versions.get(parts[1]));
      var next = WorkspaceNote.decode(versions.get(parts[2]));
      boolean before = !includes(revisions, anchor, parts[2]);
      if (restoring || moving)
      {
        // Only reconcile path-changing or restoration intents at their
        // exact reviewed endpoints, never guess about later relocations.
        if (!anchor.equals(parts[1]) && !anchor.equals(parts[2]))
          throw new IOException("Pending path recovery endpoint changed");
      }
      else if ((before && !anchor.equals(parts[1])) || !old.folder.equals(source.folder) ||
          !old.title.equals(source.title))
        throw new IOException("Pending recovery requires unchanged canonical location");
      var artifact = new Artifact(record, old, next, before, restoring, moving);
      for (var file : files.files)
      {
        if (file == actual) continue;
        if ((artifact.oldPathAbsent && file.folder.equalsIgnoreCase(old.folder) &&
             file.name.equalsIgnoreCase(artifact.oldName)) ||
            (artifact.newPathAbsent && file.folder.equalsIgnoreCase(next.folder) &&
             file.name.equalsIgnoreCase(artifact.newName)))
          throw new IOException("Pending relocation path occupied");
      }
      artifacts.add(artifact);
    }
    if (artifacts.isEmpty()) throw new IOException("No pending branch to recover");
    return new Plan(note, anchor, current, reviewedHeads, source, artifacts);
  }

  /** Hash observations of every pending branch into the immutable receipt.
   * Neither partial stage bytes nor an unexpected backup can be dismissed. */
  public static WorkspaceRevision receipt(WorkspaceReplica.Snapshot snapshot, Plan plan,
      Map<String, Observation> observed, UUID author) throws IOException
  {
    if (observed == null || observed.size() != plan.artifacts.size() ||
        !snapshot.history(plan.note, WorkspaceNote.KIND).headIds().equals(Set.of(plan.current)))
      throw new IOException("Pending recovery observation changed");
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, plan.note, plan.anchor);
    StringBuilder evidence = new StringBuilder(plan.current).append('\n');
    for (Artifact artifact : plan.artifacts)
    {
      Observation value = observed.get(artifact.intent.id());
      if (value == null || (value.stageHash != null && !artifact.newHash.equals(value.stageHash)) ||
          (value.backupHash != null && (!artifact.backupAllowed || !artifact.oldHash.equals(value.backupHash))))
        throw new IOException("Unverified pending recovery artifact");
      evidence.append(artifact.intent.id()).append(':')
          .append(value.stageHash == null ? "-" : value.stageHash).append(':')
          .append(value.backupHash == null ? "-" : value.backupHash).append('\n');
    }
    return WorkspaceMarkdownUpdateJournal.recovered(snapshot, plan.note, author, plan.anchor, plan.heads,
        hash(evidence.toString()));
  }
}
