package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Append-only intent/receipt history for body-only file replacements.
 * An outstanding intent is a blocker, not permission to retry a write.
 * This is not a distributed lock: divergent journals require review. */
public final class WorkspaceMarkdownUpdateJournal
{
  public static final String KIND = "markdown_update";
  private WorkspaceMarkdownUpdateJournal() {}

  public static UUID objectId(UUID note)
  {
    return UUID.nameUUIDFromBytes(("ExploreSense/markdown-update/v1/" + note)
        .getBytes(StandardCharsets.US_ASCII));
  }

  private static byte[] payload(String base, String head, boolean completed)
  {
    return payload(base, head, completed ? "done" : "pending");
  }

  private static byte[] payload(String base, String head, String status)
  {
    return ("ESMU1:" + base + ":" + head + ":" + status).getBytes(StandardCharsets.US_ASCII);
  }

  public static final class State
  {
    public final WorkspaceRevision record;
    public final String base, head;
    public final boolean pending, conflict, cancelled, settled, restoring, moving, deleting;

    private State(WorkspaceRevision record, String base, String head, boolean pending, boolean conflict)
    {
      this(record, base, head, pending, conflict, false, false, false, false, false);
    }

    private State(WorkspaceRevision record, String base, String head, boolean pending, boolean conflict,
                  boolean cancelled, boolean settled, boolean restoring, boolean moving, boolean deleting)
    {
      this.record = record;
      this.base = base;
      this.head = head;
      this.pending = pending;
      this.conflict = conflict;
      this.cancelled = cancelled;
      this.settled = settled;
      this.restoring = restoring;
      this.moving = moving;
      this.deleting = deleting;
    }
  }

  public static State inspect(WorkspaceReplica.Snapshot snapshot, UUID note) throws IOException
  {
    if (note == null || !snapshot.sharedComplete()) throw new IOException("Incomplete Markdown update history");
    try
    {
      var records = snapshot.revisionsFor(objectId(note), KIND);
      var revisions = snapshot.revisionsFor(note, WorkspaceNote.KIND);
      Map<String, WorkspaceRevision> versions = new HashMap<>();
      for (var revision : revisions) versions.put(revision.id(), revision);
      Map<String, State> events = new HashMap<>();
      for (var record : records)
      {
        if (record.deleted() || record.payload().length > 224)
          throw new IOException("Invalid Markdown update record");
        String[] parts = new String(record.payload(), StandardCharsets.US_ASCII).split(":", -1);
        boolean recovered = parts.length == 4 && parts[3].matches("recovered-[0-9a-f]{64}");
        boolean restore = parts.length == 4 &&
            ("restore_pending".equals(parts[3]) || "restore_done".equals(parts[3]) ||
             "restore_cancelled".equals(parts[3]));
        boolean moving = parts.length == 4 &&
            ("move_pending".equals(parts[3]) || "move_done".equals(parts[3]) ||
             "move_cancelled".equals(parts[3]));
        boolean deleteRecovered = parts.length == 4 &&
            parts[3].matches("delete_(recovered|aborted)-[0-9a-f]{64}");
        boolean deleting = parts.length == 4 &&
            ("delete_pending".equals(parts[3]) || "delete_done".equals(parts[3]) ||
             "delete_cancelled".equals(parts[3]) || deleteRecovered);
        if (parts.length != 4 || !"ESMU1".equals(parts[0]) ||
            !WorkspaceRevision.validHash(parts[1]) || !WorkspaceRevision.validHash(parts[2]) ||
            !("pending".equals(parts[3]) || "done".equals(parts[3]) || "cancelled".equals(parts[3]) || "settled".equals(parts[3]) || recovered || restore || moving || deleting))
          throw new IOException("Invalid Markdown update payload");
        boolean pending = "pending".equals(parts[3]) || "restore_pending".equals(parts[3]) || "move_pending".equals(parts[3]) || "delete_pending".equals(parts[3]);
        boolean cancelled = "cancelled".equals(parts[3]) || "restore_cancelled".equals(parts[3]) || "move_cancelled".equals(parts[3]) || "delete_cancelled".equals(parts[3]) ||
            (deleteRecovered && parts[3].startsWith("delete_aborted-"));
        boolean settled = "settled".equals(parts[3]) || recovered;
        if (!Arrays.equals(record.payload(), payload(parts[1], parts[2], parts[3])))
          throw new IOException("Noncanonical Markdown update record");
        var old = versions.get(parts[1]);
        var next = versions.get(parts[2]);
        if (old == null || next == null || old.deleted() || next.deleted() != deleting ||
            (settled || restore ? !old.id().equals(next.id()) :
             old.id().equals(next.id()) || !WorkspaceMapOwnership.descendsFrom(revisions, next.id(), old.id())))
          throw new IOException("Invalid Markdown update source history");
        var a = WorkspaceNote.decode(old);
        var b = deleting ? null : WorkspaceNote.decode(next);
        if (!settled && !restore && !moving && !deleting && (!a.folder.equals(b.folder) || !a.title.equals(b.title) || a.text.equals(b.text)))
          throw new IOException("Invalid body-only update");
        WorkspaceMarkdownFile.filename(a);
        if (moving) WorkspaceMarkdownMove.requireDistinctPaths(a, b);
        events.put(record.id(), new State(record, parts[1], parts[2], pending, false, cancelled, settled, restore, moving, deleting));
      }
      for (var event : events.values())
      {
        if (event.record.parents().isEmpty())
        {
          if (!event.pending) throw new IOException("Missing Markdown update intent");
          continue;
        }
        String status = new String(event.record.payload(), StandardCharsets.US_ASCII).split(":", -1)[3];
        if (status.startsWith("delete_recovered-") || status.startsWith("delete_aborted-"))
        {
          if (event.record.parents().size() < 2)
            throw new IOException("Deletion reconciliation requires competing heads");
          for (String id : event.record.parents())
          {
            State parent = events.get(id);
            if (parent == null || !parent.deleting ||
                !event.base.equals(parent.base) || !event.head.equals(parent.head) ||
                (event.cancelled && !parent.pending && !parent.cancelled))
              throw new IOException("Invalid deletion reconciliation parent");
          }
          continue;
        }
        if (event.settled)
        {
          if (event.record.parents().size() < 2)
            throw new IOException("Markdown settlement requires competing terminal records");
          boolean recovered = new String(event.record.payload(), StandardCharsets.US_ASCII)
              .split(":", -1)[3].startsWith("recovered-");
          boolean pendingParent = false;
          for (String id : event.record.parents())
          {
            State parent = events.get(id);
            if (parent == null || (parent.pending && (!recovered || parent.deleting)) ||
                !sameOrDescendant(revisions, event.head,
                    parent.pending || parent.cancelled ? parent.base : parent.head))
              throw new IOException("Invalid Markdown settlement parent");
            if (parent.pending && (parent.restoring || parent.moving) &&
                !event.head.equals(parent.base) && !event.head.equals(parent.head))
              throw new IOException("Pending path recovery endpoint changed");
            pendingParent |= parent.pending;
          }
          if (recovered && !pendingParent) throw new IOException("Recovery without pending intent");
          continue;
        }
        State parent = events.get(event.record.parents().iterator().next());
        if (parent == null || parent.pending == event.pending)
          throw new IOException("Invalid Markdown update transition");
        // A new intent may consume several equivalent receipts of the same
        // earlier intent. A receipt itself always has exactly one parent.
        if (event.record.parents().size() > 1)
        {
          if (!event.pending) throw new IOException("Invalid multiple receipt parents");
          for (String id : event.record.parents())
            if (!equivalentReceipts(parent, events.get(id)))
              throw new IOException("Divergent Markdown update parents");
        }
        if (!event.pending)
        {
          if (event.restoring != parent.restoring || event.moving != parent.moving || event.deleting != parent.deleting ||
              !event.base.equals(parent.base) || !event.head.equals(parent.head))
            throw new IOException("Mismatching Markdown update receipt");
        }
        else if (!event.base.equals(parent.cancelled ? parent.base : parent.head) &&
            !WorkspaceMapOwnership.descendsFrom(revisions, event.base, parent.cancelled ? parent.base : parent.head))
          throw new IOException("Markdown update journal regressed");
      }
      var history = snapshot.history(objectId(note), KIND);
      if (history.state() == WorkspaceHistory.State.EMPTY) return new State(null, null, null, false, false);
      if (history.state() == WorkspaceHistory.State.INCOMPLETE)
        throw new IOException("Incomplete Markdown update journal");
      State first = events.get(history.heads().get(0).id());
      for (var head : history.heads())
        if (!head.id().equals(first.record.id()) && !equivalentReceipts(first, events.get(head.id())))
          return new State(null, null, null, false, true);
      return first;
    }
    catch (IllegalArgumentException ex) { throw new IOException("Invalid Markdown update identity", ex); }
  }

  private static boolean sameOrDescendant(List<WorkspaceRevision> revisions, String head, String base)
  {
    return head.equals(base) || WorkspaceMapOwnership.descendsFrom(revisions, head, base);
  }

  private static boolean equivalentReceipts(State a, State b)
  {
    return a != null && b != null && !a.pending && !b.pending &&
        a.record.parents().equals(b.record.parents()) &&
        Arrays.equals(a.record.payload(), b.record.payload());
  }

  public static void requireIdle(WorkspaceReplica.Snapshot snapshot, UUID note) throws IOException
  {
    var state = inspect(snapshot, note);
    if (state.pending || state.conflict) throw new IOException("Markdown update requires recovery");
  }

  public static WorkspaceRevision begin(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownUpdate.Plan plan, UUID author) throws IOException
  {
    if (author == null) throw new IOException("Missing Markdown update author");
    WorkspaceMarkdownUpdate.verifyHistory(snapshot, plan);
    var state = inspect(snapshot, plan.previous.id);
    if (state.pending || state.conflict) throw new IOException("Markdown update already pending");
    String prior = state.cancelled ? state.base : state.head;
    if (state.record != null && !plan.base.equals(prior) &&
        !WorkspaceMapOwnership.descendsFrom(snapshot.revisionsFor(plan.previous.id, WorkspaceNote.KIND),
            plan.base, prior))
      throw new IOException("Markdown update source regressed");
    Set<String> parents = snapshot.history(objectId(plan.previous.id), KIND).headIds();
    if (parents.size() > WorkspaceRevision.MAX_PARENTS)
      throw new IOException("Markdown receipt parent limit");
    var record = new WorkspaceRevision(objectId(plan.previous.id), author, KIND,
        parents, false, payload(plan.base, plan.head, false));
    var receipt = new WorkspaceRevision(record.objectId(), author, KIND,
        Set.of(record.id()), false, payload(plan.base, plan.head, true));
    snapshot.requireCapacity(List.of(record, receipt));
    return record;
  }

  public static void requirePending(WorkspaceReplica.Snapshot snapshot, UUID note,
      WorkspaceRevision intent, String base, String head) throws IOException
  {
    var state = inspect(snapshot, note);
    if (intent == null || state.conflict || !state.pending || state.restoring || state.moving || state.deleting ||
        !state.record.id().equals(intent.id()) ||
        !state.base.equals(base) || !state.head.equals(head))
      throw new IOException("Markdown update intent changed");
  }

  /** Only record completion after verified mutable artifacts and shared file
   * observation. This method checks the immutable/file inventory portion;
   * the SAF caller must separately verify the retained backup. */
  public static WorkspaceRevision complete(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected,
      UUID note, WorkspaceRevision intent, UUID author) throws IOException
  {
    if (author == null) throw new IOException("Missing Markdown update author");
    var state = inspect(snapshot, note);
    if (state.conflict || !state.pending || state.restoring || state.moving || state.deleting || intent == null || !intent.id().equals(state.record.id()))
      throw new IOException("No exact pending Markdown update");
    if (!state.base.equals(projected.get(note))) throw new IOException("Markdown update checkpoint changed");
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, note, state.head);
    files.acknowledgeExact(snapshot, projected, Map.of(note, state.head));
    var receipt = new WorkspaceRevision(intent.objectId(), author, KIND,
        Set.of(intent.id()), false, payload(state.base, state.head, true));
    snapshot.requireCapacity(List.of(receipt));
    return receipt;
  }

  /** Cancel only after observing the exact old file at its original path
   * and the unchanged confirmed base. Caller must verify artifacts and
   * restore the original (if backed up) before publishing this receipt. */
  public static WorkspaceRevision cancel(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected,
      UUID note, WorkspaceRevision intent, UUID author) throws IOException
  {
    if (author == null) throw new IOException("Missing Markdown update author");
    var state = inspect(snapshot, note);
    if (!state.pending || state.restoring || state.moving || state.deleting || state.conflict || intent == null || !intent.id().equals(state.record.id()))
      throw new IOException("No exact pending Markdown update");
    var plan = WorkspaceMarkdownUpdate.recoveryPlan(snapshot, files, projected, note, intent.id());
    WorkspaceMarkdownUpdate.verifyHistory(snapshot, plan);
    if (!plan.before.sameFiles(files)) throw new IOException("Original Markdown file not restored");
    var receipt = new WorkspaceRevision(intent.objectId(), author, KIND,
        Set.of(intent.id()), false, payload(state.base, state.head, "cancelled"));
    snapshot.requireCapacity(List.of(receipt));
    return receipt;
  }

  /** Reconcile only terminal conflicts against an exact, already confirmed
   * current file. Pending intents may have unobserved artifacts and cannot
   * be cleared here. No mutable document or checkpoint is changed. */
  public static WorkspaceRevision settle(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected, UUID note,
      UUID author, String head, Set<String> reviewedHeads) throws IOException
  {
    var record = terminalSettlement(snapshot, note, author, head, reviewedHeads);
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, note, head);
    files.acknowledgeExact(snapshot, projected, Map.of(note, head));
    return record;
  }

  /** Immutable half of a joint review. Publication is allowed only after
   * the corresponding exact file observation is confirmed. */
  static WorkspaceRevision terminalSettlement(WorkspaceReplica.Snapshot snapshot,
      UUID note, UUID author, String head, Set<String> reviewedHeads) throws IOException
  {
    if (author == null || note == null || reviewedHeads == null || !WorkspaceRevision.validHash(head))
      throw new IOException("Invalid Markdown settlement review");
    var noteHistory = snapshot.history(note, WorkspaceNote.KIND);
    if (noteHistory.state() != WorkspaceHistory.State.LIVE || !noteHistory.headIds().equals(Set.of(head)))
      throw new IOException("Markdown settlement needs a sole live note head");
    if (!inspect(snapshot, note).conflict)
      throw new IOException("No divergent Markdown journal");
    var history = snapshot.history(objectId(note), KIND);
    if (!history.headIds().equals(reviewedHeads) || reviewedHeads.size() < 2 ||
        reviewedHeads.size() > WorkspaceRevision.MAX_PARENTS)
      throw new IOException("Markdown settlement review changed");
    var revisions = snapshot.revisionsFor(note, WorkspaceNote.KIND);
    for (var record : history.heads())
    {
      // inspect() already validated the canonical payload and transitions.
      String[] parts = new String(record.payload(), StandardCharsets.US_ASCII).split(":", -1);
      if ("pending".equals(parts[3]) || "restore_pending".equals(parts[3]) || "move_pending".equals(parts[3]) || "delete_pending".equals(parts[3]) ||
          !sameOrDescendant(revisions, head, (parts[3].endsWith("cancelled") || parts[3].startsWith("delete_aborted-"))
              ? parts[1] : parts[2]))
        throw new IOException("Unresolved or divergent Markdown update artifacts");
    }
    var result = new WorkspaceRevision(objectId(note), author, KIND, reviewedHeads,
        false, payload(head, head, "settled"));
    snapshot.requireCapacity(List.of(result));
    return result;
  }

  /** Only the artifact-reviewed recovery planner can create this receipt.
   * Validation on subsequent reads distinguishes it from terminal-only settlement. */
  static WorkspaceRevision recovered(WorkspaceReplica.Snapshot snapshot, UUID note, UUID author,
      String anchor, Set<String> reviewedHeads, String evidence) throws IOException
  {
    if (author == null || !WorkspaceRevision.validHash(anchor) || !WorkspaceRevision.validHash(evidence) ||
        !inspect(snapshot, note).conflict || reviewedHeads.size() > WorkspaceRevision.MAX_PARENTS ||
        !snapshot.history(objectId(note), KIND).headIds().equals(reviewedHeads))
      throw new IOException("Invalid Markdown pending recovery");
    var record = new WorkspaceRevision(objectId(note), author, KIND, reviewedHeads, false,
        payload(anchor, anchor, "recovered-" + evidence));
    snapshot.requireCapacity(List.of(record));
    return record;
  }

  /** Reserve a reviewed missing-file repair before touching SAF. Uses the
   * same journal as replacements so an observed outstanding repair blocks
   * every normal file operation. No automatic replay. */
  static WorkspaceRevision beginRestore(WorkspaceReplica.Snapshot snapshot,
      UUID note, UUID author, String head) throws IOException
  {
    if (author == null) throw new IOException("Missing Markdown restore author");
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, note, head);
    var history = snapshot.history(note, WorkspaceNote.KIND);
    if (history.state() != WorkspaceHistory.State.LIVE || !history.headIds().equals(Set.of(head)))
      throw new IOException("Markdown restore source changed");
    var state = inspect(snapshot, note);
    if (state.pending || state.conflict) throw new IOException("Markdown operation already pending");
    String prior = state.cancelled ? state.base : state.head;
    if (state.record != null && !sameOrDescendant(snapshot.revisionsFor(note, WorkspaceNote.KIND), head, prior))
      throw new IOException("Markdown restore would regress journal");
    var parents = snapshot.history(objectId(note), KIND).headIds();
    if (parents.size() > WorkspaceRevision.MAX_PARENTS) throw new IOException("Markdown restore parent limit");
    var intent = new WorkspaceRevision(objectId(note), author, KIND, parents, false,
        payload(head, head, "restore_pending"));
    var receipt = new WorkspaceRevision(objectId(note), author, KIND, Set.of(intent.id()), false,
        payload(head, head, "restore_done"));
    snapshot.requireCapacity(List.of(intent, receipt));
    return intent;
  }

  static void requireRestore(WorkspaceReplica.Snapshot snapshot, UUID note,
      WorkspaceRevision intent, String head) throws IOException
  {
    var state = inspect(snapshot, note);
    if (intent == null || !state.pending || !state.restoring || state.conflict ||
        !intent.id().equals(state.record.id()) || !head.equals(state.head))
      throw new IOException("Markdown restore intent changed");
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, note, head);
    if (!snapshot.history(note, WorkspaceNote.KIND).headIds().equals(Set.of(head)))
      throw new IOException("Markdown restore source changed");
  }

  static WorkspaceRevision finishRestore(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected, UUID note,
      WorkspaceRevision intent, UUID author, String head) throws IOException
  {
    if (author == null) throw new IOException("Missing Markdown restore author");
    requireRestore(snapshot, note, intent, head);
    files.acknowledgeExact(snapshot, projected, Map.of(note, head));
    var receipt = new WorkspaceRevision(objectId(note), author, KIND, Set.of(intent.id()), false,
        payload(head, head, "restore_done"));
    snapshot.requireCapacity(List.of(receipt));
    return receipt;
  }

  /** Close a reviewed restore intent without touching a still absent file
   * or its retained stage. The caller must separately verify its phase. */
  static WorkspaceRevision cancelRestore(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected, UUID note,
      WorkspaceRevision intent, UUID author, String head) throws IOException
  {
    if (author == null) throw new IOException("Missing Markdown restore author");
    var plan = WorkspaceMarkdownRestore.recover(snapshot, files, projected, note, intent, head);
    if (!plan.before.sameFiles(files)) throw new IOException("Markdown restored document already exists");
    var receipt = new WorkspaceRevision(objectId(note), author, KIND, Set.of(intent.id()), false,
        payload(head, head, "restore_cancelled"));
    snapshot.requireCapacity(List.of(receipt));
    return receipt;
  }

  static WorkspaceRevision beginMove(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownMove.Plan plan, UUID author) throws IOException
  {
    if (author == null) throw new IOException("Missing Markdown move author");
    WorkspaceMarkdownMove.verifyHistory(snapshot, plan);
    UUID note = plan.previous.id;
    var state = inspect(snapshot, note);
    if (state.pending || state.conflict) throw new IOException("Markdown operation already pending");
    String prior = state.cancelled ? state.base : state.head;
    if (state.record != null && !sameOrDescendant(snapshot.revisionsFor(note, WorkspaceNote.KIND), plan.base, prior))
      throw new IOException("Markdown move would regress journal");
    var parents = snapshot.history(objectId(note), KIND).headIds();
    if (parents.size() > WorkspaceRevision.MAX_PARENTS) throw new IOException("Markdown move parent limit");
    var intent = new WorkspaceRevision(objectId(note), author, KIND, parents, false,
        payload(plan.base, plan.head, "move_pending"));
    var receipt = new WorkspaceRevision(objectId(note), author, KIND, Set.of(intent.id()), false,
        payload(plan.base, plan.head, "move_done"));
    snapshot.requireCapacity(List.of(intent, receipt));
    return intent;
  }

  static void requireMove(WorkspaceReplica.Snapshot snapshot, UUID note,
      WorkspaceRevision intent, String base, String head) throws IOException
  {
    var state = inspect(snapshot, note);
    if (intent == null || !state.pending || !state.moving || state.conflict ||
        !intent.id().equals(state.record.id()) || !state.base.equals(base) || !state.head.equals(head))
      throw new IOException("Markdown move intent changed");
  }

  static WorkspaceRevision finishMove(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected, UUID note,
      WorkspaceRevision intent, UUID author, String head) throws IOException
  {
    if (author == null) throw new IOException("Missing Markdown move author");
    var plan = WorkspaceMarkdownMove.recover(snapshot, files, projected, note, intent, head);
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, note, head);
    if (!plan.after.sameFiles(files)) throw new IOException("Markdown move destination not verified");
    files.acknowledgeExact(snapshot, projected, Map.of(note, head));
    var receipt = new WorkspaceRevision(objectId(note), author, KIND, Set.of(intent.id()), false,
        payload(plan.base, head, "move_done"));
    snapshot.requireCapacity(List.of(receipt));
    return receipt;
  }

  static WorkspaceRevision cancelMove(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected, UUID note,
      WorkspaceRevision intent, UUID author, String head) throws IOException
  {
    if (author == null) throw new IOException("Missing Markdown move author");
    var plan = WorkspaceMarkdownMove.recover(snapshot, files, projected, note, intent, head);
    WorkspaceMarkdownMove.verifyHistory(snapshot, plan);
    if (!plan.before.sameFiles(files)) throw new IOException("Markdown move original not restored");
    var receipt = new WorkspaceRevision(objectId(note), author, KIND, Set.of(intent.id()), false,
        payload(plan.base, head, "move_cancelled"));
    snapshot.requireCapacity(List.of(receipt));
    return receipt;
  }

  static WorkspaceRevision beginDelete(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownDelete.Plan plan, UUID author) throws IOException
  {
    if (author == null) throw new IOException("Missing Markdown deletion author");
    UUID note = plan.previous.id;
    WorkspaceMarkdownDelete.prepare(snapshot, plan.before, Map.of(note, plan.base), note, plan.head);
    var state = inspect(snapshot, note);
    String prior = state.cancelled ? state.base : state.head;
    if (state.record != null && !sameOrDescendant(snapshot.revisionsFor(note, WorkspaceNote.KIND), plan.base, prior))
      throw new IOException("Markdown deletion would regress journal");
    var parents = snapshot.history(objectId(note), KIND).headIds();
    if (parents.size() > WorkspaceRevision.MAX_PARENTS) throw new IOException("Markdown deletion parent limit");
    var intent = new WorkspaceRevision(objectId(note), author, KIND, parents, false,
        payload(plan.base, plan.head, "delete_pending"));
    var receipt = new WorkspaceRevision(objectId(note), author, KIND, Set.of(intent.id()), false,
        payload(plan.base, plan.head, "delete_done"));
    snapshot.requireCapacity(List.of(intent, receipt));
    return intent;
  }

  static void requireDelete(WorkspaceReplica.Snapshot snapshot, UUID note,
      WorkspaceRevision intent, String base, String head) throws IOException
  {
    var state = inspect(snapshot, note);
    if (intent == null || !state.pending || !state.deleting || state.conflict ||
        !intent.id().equals(state.record.id()) || !state.base.equals(base) || !state.head.equals(head))
      throw new IOException("Markdown deletion intent changed");
  }

  /** The SAF caller must separately verify the retained exact backup. */
  static WorkspaceRevision finishDelete(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected, UUID note,
      WorkspaceRevision intent, UUID author, String head) throws IOException
  {
    if (author == null) throw new IOException("Missing Markdown deletion author");
    var plan = WorkspaceMarkdownDelete.recover(snapshot, files, projected, note, intent, head);
    if (!plan.after.sameFiles(files)) throw new IOException("Markdown deletion not observed");
    var receipt = new WorkspaceRevision(objectId(note), author, KIND, Set.of(intent.id()), false,
        payload(plan.base, head, "delete_done"));
    snapshot.requireCapacity(List.of(receipt));
    return receipt;
  }

  static WorkspaceRevision cancelDelete(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected, UUID note,
      WorkspaceRevision intent, UUID author, String head) throws IOException
  {
    if (author == null) throw new IOException("Missing Markdown deletion author");
    var plan = WorkspaceMarkdownDelete.recover(snapshot, files, projected, note, intent, head);
    if (!plan.before.sameFiles(files)) throw new IOException("Markdown original no longer present");
    var receipt = new WorkspaceRevision(objectId(note), author, KIND, Set.of(intent.id()), false,
        payload(plan.base, head, "delete_cancelled"));
    snapshot.requireCapacity(List.of(receipt));
    return receipt;
  }

  static WorkspaceRevision reconcileDelete(WorkspaceReplica.Snapshot snapshot, UUID note,
      UUID author, String base, String head, Set<String> reviewedHeads, boolean retired,
      String evidence) throws IOException
  {
    if (author == null || !WorkspaceRevision.validHash(base) || !WorkspaceRevision.validHash(head) ||
        !WorkspaceRevision.validHash(evidence) || !inspect(snapshot, note).conflict ||
        reviewedHeads.size() < 2 || reviewedHeads.size() > WorkspaceRevision.MAX_PARENTS ||
        !snapshot.history(objectId(note), KIND).headIds().equals(reviewedHeads))
      throw new IOException("Invalid deletion reconciliation review");
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, note, base);
    var history = snapshot.history(note, WorkspaceNote.KIND);
    if (history.state() != WorkspaceHistory.State.DELETED || !history.headIds().equals(Set.of(head)))
      throw new IOException("Deletion reconciliation tombstone changed");
    for (var parent : snapshot.history(objectId(note), KIND).heads())
    {
      String[] parts = new String(parent.payload(), StandardCharsets.US_ASCII).split(":", -1);
      String status = parts[3];
      if (!base.equals(parts[1]) || !head.equals(parts[2]) ||
          !(status.equals("delete_pending") || status.equals("delete_cancelled") ||
            status.startsWith("delete_aborted-") ||
            retired && (status.equals("delete_done") || status.startsWith("delete_recovered-"))))
        throw new IOException("Deletion reconciliation endpoints changed");
    }
    var record = new WorkspaceRevision(objectId(note), author, KIND, reviewedHeads, false,
        payload(base, head, (retired ? "delete_recovered-" : "delete_aborted-") + evidence));
    snapshot.requireCapacity(List.of(record));
    return record;
  }

  public static String stageName(WorkspaceRevision intent) { return ".es-update-" + intent.id() + ".stage"; }
  public static String backupName(WorkspaceRevision intent) { return ".es-update-" + intent.id() + ".backup"; }
}
