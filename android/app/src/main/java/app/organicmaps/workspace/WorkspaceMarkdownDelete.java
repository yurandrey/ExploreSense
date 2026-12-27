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

  /** All reviewed deletion branches must refer to the same live base and
   * tombstone. Reconcile only exact observed original or retired state. */
  public static final class ConflictPlan
  {
    public final Plan plan;
    public final Set<String> heads;
    public final java.util.List<WorkspaceRevision> intents;
    public final boolean retired, completionRecorded;

    private ConflictPlan(Plan plan, Set<String> heads,
        java.util.List<WorkspaceRevision> intents, boolean retired, boolean completionRecorded)
    {
      this.plan = plan;
      this.heads = Set.copyOf(heads);
      this.intents = java.util.List.copyOf(intents);
      this.retired = retired;
      this.completionRecorded = completionRecorded;
    }
  }

  public static ConflictPlan reviewConflict(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected, UUID target,
      String head, Set<String> reviewedHeads) throws IOException
  {
    if (!WorkspaceMarkdownUpdateJournal.inspect(snapshot, target).conflict)
      throw new IOException("No competing Markdown deletion");
    var history = snapshot.history(WorkspaceMarkdownUpdateJournal.objectId(target),
        WorkspaceMarkdownUpdateJournal.KIND);
    if (!history.headIds().equals(reviewedHeads) || reviewedHeads.size() > WorkspaceRevision.MAX_PARENTS)
      throw new IOException("Markdown deletion conflict review changed");
    String base = projected.get(target);
    var plan = plan(snapshot, files, projected, target, base, head, true);
    boolean retired = plan.after.sameFiles(files);
    if (!retired && !plan.before.sameFiles(files))
      throw new IOException("Markdown deletion inventory diverged");

    var records = new java.util.HashMap<String, WorkspaceRevision>();
    for (var record : snapshot.revisionsFor(WorkspaceMarkdownUpdateJournal.objectId(target),
        WorkspaceMarkdownUpdateJournal.KIND)) records.put(record.id(), record);
    var intents = new java.util.TreeMap<String, WorkspaceRevision>();
    var visited = new java.util.HashSet<String>();
    var queue = new java.util.ArrayDeque<WorkspaceRevision>(history.heads());
    boolean completionRecorded = false;
    while (!queue.isEmpty())
    {
      var record = queue.removeFirst();
      if (!visited.add(record.id())) continue;
      String[] parts = new String(record.payload(), StandardCharsets.US_ASCII).split(":", -1);
      if (!base.equals(parts[1]) || !head.equals(parts[2]))
        throw new IOException("Deletion conflict endpoints differ");
      String status = parts[3];
      if ("delete_pending".equals(status)) intents.put(record.id(), record);
      else if ("delete_done".equals(status) || "delete_cancelled".equals(status) ||
          status.startsWith("delete_recovered-") || status.startsWith("delete_aborted-"))
      {
        completionRecorded |= "delete_done".equals(status) || status.startsWith("delete_recovered-");
        for (String id : record.parents())
        {
          var parent = records.get(id);
          if (parent == null) throw new IOException("Missing reviewed deletion ancestor");
          queue.add(parent);
        }
      }
      else throw new IOException("Mixed deletion and other file operations");
    }
    if (intents.isEmpty() || !retired && completionRecorded)
      throw new IOException("Previously retired file needs separate review");
    return new ConflictPlan(plan, reviewedHeads, new ArrayList<>(intents.values()), retired, completionRecorded);
  }

  /** No physical mutation: require one exact retained backup for retirement,
   * and no backup for cancellation. Every known artifact must be observed. */
  public static WorkspaceRevision conflictReceipt(WorkspaceReplica.Snapshot snapshot,
      ConflictPlan review, Map<String, WorkspaceMarkdownPendingRecovery.Observation> observed,
      UUID author) throws IOException
  {
    if (observed == null || observed.size() != review.intents.size())
      throw new IOException("Incomplete deletion artifact observation");
    var plan = review.plan;
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, plan.previous.id, plan.base);
    if (!snapshot.history(plan.previous.id, WorkspaceNote.KIND).headIds().equals(Set.of(plan.head)))
      throw new IOException("Deletion conflict tombstone changed");
    String expected = WorkspaceRevision.sha256(plan.previous.text.getBytes(StandardCharsets.UTF_8));
    boolean backupFound = false;
    StringBuilder evidence = new StringBuilder(plan.reviewId).append('\n');
    for (var intent : review.intents)
    {
      var value = observed.get(intent.id());
      if (value == null || value.stageHash != null ||
          (value.backupHash != null && (!review.retired || !expected.equals(value.backupHash))))
        throw new IOException("Unverified deletion artifact");
      backupFound |= value.backupHash != null;
      evidence.append(intent.id()).append(':')
          .append(value.backupHash == null ? "-" : value.backupHash).append('\n');
    }
    if (review.retired && !backupFound) throw new IOException("No retained deletion backup");
    return WorkspaceMarkdownUpdateJournal.reconcileDelete(snapshot, plan.previous.id, author,
        plan.base, plan.head, review.heads, review.retired,
        WorkspaceRevision.sha256(evidence.toString().getBytes(StandardCharsets.US_ASCII)));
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
