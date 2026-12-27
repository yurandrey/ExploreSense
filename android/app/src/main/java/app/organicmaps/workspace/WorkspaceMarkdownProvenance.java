package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Workspace-wide, append-only projection evidence. A first reservation
 * precedes SAF creation; subsequent confirmations track observed file
 * versions by note ancestry, never by clocks or metadata arrival order. */
public final class WorkspaceMarkdownProvenance
{
  public static final String KIND = "markdown_projection";

  private WorkspaceMarkdownProvenance() {}

  public static UUID objectId(UUID note)
  {
    return UUID.nameUUIDFromBytes(("ExploreSense/markdown-projection/v1/" + note)
        .getBytes(StandardCharsets.US_ASCII));
  }

  private static byte[] payload(UUID note, String head, boolean verified)
  {
    return payload(note, head, verified ? "verified" : "reserved");
  }

  private static byte[] payload(UUID note, String head, String status)
  {
    return ("ESMP1:" + note + ":" + head + ":" + status).getBytes(StandardCharsets.US_ASCII);
  }

  public static final class State
  {
    public final WorkspaceRevision reservation, proof;
    public final String head;
    public final boolean verified, conflict;

    private State(WorkspaceRevision reservation, WorkspaceRevision proof, String head,
                  boolean verified, boolean conflict)
    {
      this.reservation = reservation;
      this.proof = proof;
      this.head = head;
      this.verified = verified;
      this.conflict = conflict;
    }

    public boolean seen() { return reservation != null || conflict; }
  }

  /** Validate all records, not just the current heads. Multiple reservation
   * roots are deliberately ambiguous, even if they refer to equal contents. */
  public static State inspect(WorkspaceReplica.Snapshot snapshot, UUID note) throws IOException
  {
    if (note == null || !snapshot.sharedComplete())
      throw new IOException("Incomplete Markdown provenance history");
    try
    {
      List<WorkspaceRevision> records = snapshot.revisionsFor(objectId(note), KIND);
      Map<String, WorkspaceRevision> roots = new java.util.TreeMap<>();
      Map<String, WorkspaceRevision> journal = new java.util.HashMap<>();
      Set<String> settlements = new java.util.HashSet<>();
      Map<String, String> references = new java.util.HashMap<>();
      Map<String, WorkspaceRevision> sources = new java.util.HashMap<>();
      if (!records.isEmpty())
        for (WorkspaceRevision revision : snapshot.revisionsFor(note, WorkspaceNote.KIND))
          sources.put(revision.id(), revision);
      Set<String> validated = new java.util.HashSet<>();
      for (WorkspaceRevision record : records)
      {
        if (record.deleted() || record.payload().length > 128)
          throw new IOException("Invalid Markdown provenance size or tombstone");
        String[] parts = new String(record.payload(), StandardCharsets.US_ASCII).split(":", -1);
        if (parts.length != 4 || !"ESMP1".equals(parts[0]) || !note.toString().equals(parts[1]) ||
            !WorkspaceRevision.validHash(parts[2]) ||
            !("reserved".equals(parts[3]) || "verified".equals(parts[3]) || "settled".equals(parts[3])))
          throw new IOException("Invalid Markdown provenance");
        boolean verified = "verified".equals(parts[3]);
        boolean settled = "settled".equals(parts[3]);
        if (!Arrays.equals(record.payload(), payload(note, parts[2], parts[3])) ||
            (settled ? record.parents().size() < 2 :
                verified ? record.parents().size() != 1 : !record.parents().isEmpty()))
          throw new IOException("Invalid Markdown provenance relationship");
        WorkspaceRevision source = sources.get(parts[2]);
        if (source == null || source.deleted()) throw new IOException("Markdown provenance source missing");
        if (validated.add(source.id())) WorkspaceNote.decode(source);
        references.put(record.id(), parts[2]);
        journal.put(record.id(), record);
        if (settled) settlements.add(record.id());
        else if (!verified) roots.put(record.id(), record);
      }
      // Every confirmation references a reservation or an earlier confirmation.
      // First confirmation must name the reserved version; later observations
      // can advance only along the note's own causal history.
      Map<String, List<WorkspaceRevision>> observations = new java.util.TreeMap<>();
      List<WorkspaceRevision> noteHistory = snapshot.revisionsFor(note, WorkspaceNote.KIND);
      for (WorkspaceRevision record : records)
        if (!record.parents().isEmpty())
        {
          String current = references.get(record.id());
          for (String parent : record.parents())
          {
            String previous = references.get(parent);
            if (previous == null || (!previous.equals(current) &&
                ((!settlements.contains(record.id()) && roots.containsKey(parent)) ||
                 (!sources.get(current).parents().contains(previous) &&
                  !WorkspaceMapOwnership.descendsFrom(noteHistory, current, previous)))))
              throw new IOException("Invalid Markdown confirmation");
          }
          observations.computeIfAbsent(current, unused -> new java.util.ArrayList<>()).add(record);
        }
      if (roots.isEmpty())
      {
        if (!records.isEmpty()) throw new IOException("Missing Markdown reservation");
        return new State(null, null, null, false, false);
      }
      WorkspaceRevision root = roots.values().iterator().next();
      if (observations.isEmpty())
        return roots.size() == 1 ? new State(root, null, references.get(root.id()), false, false) :
            new State(null, null, null, false, true);

      // Find maximal observed note versions, not the newest timestamp or
      // metadata record. Late duplicate or older confirmations cannot
      // regress the observed file version. Incomparable versions conflict.
      Set<String> ancestors = new java.util.HashSet<>();
      java.util.ArrayDeque<String> pending = new java.util.ArrayDeque<>();
      for (String observed : observations.keySet()) pending.addAll(sources.get(observed).parents());
      while (!pending.isEmpty())
      {
        String ancestor = pending.removeFirst();
        if (ancestors.add(ancestor))
        {
          WorkspaceRevision source = sources.get(ancestor);
          if (source == null) throw new IOException("Missing observed note ancestor");
          pending.addAll(source.parents());
        }
      }
      observations.keySet().removeAll(ancestors);
      if (observations.size() != 1) return new State(root, null, null, false, true);
      var latest = observations.entrySet().iterator().next();
      latest.getValue().sort(java.util.Comparator.comparing(WorkspaceRevision::id));
      for (WorkspaceRevision proof : latest.getValue())
        if (roots.size() == 1 || coversRoots(proof, journal, roots.keySet()))
          return new State(root, proof, latest.getKey(), true, false);
      return new State(null, null, null, false, true);
    }
    catch (IllegalArgumentException ex) { throw new IOException("Invalid Markdown provenance identity", ex); }
  }

  /** A proof may unify multiple initial roots only through an explicit
   * multi-parent settlement in its own metadata ancestry. */
  private static boolean coversRoots(WorkspaceRevision proof, Map<String, WorkspaceRevision> journal,
      Set<String> roots)
  {
    Set<String> seen = new java.util.HashSet<>();
    java.util.ArrayDeque<String> pending = new java.util.ArrayDeque<>(proof.parents());
    while (!pending.isEmpty())
    {
      String id = pending.removeFirst();
      if (seen.add(id)) pending.addAll(journal.get(id).parents());
    }
    return seen.containsAll(roots);
  }

  /** Reconcile only an exact existing file at the sole live note head,
   * descended from every reviewed metadata branch. No file mutation or
   * local checkpoint advancement. Unknown/missing/duplicate files fail. */
  public static WorkspaceRevision settle(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected, UUID author,
      UUID note, String head, Set<String> reviewedHeads) throws IOException
  {
    WorkspaceMarkdownUpdateJournal.requireIdle(snapshot, note);
    return settlementRecord(snapshot, files, projected, author, note, head, reviewedHeads);
  }

  private static WorkspaceRevision settlementRecord(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected, UUID author,
      UUID note, String head, Set<String> reviewedHeads) throws IOException
  {
    if (author == null || note == null || !WorkspaceRevision.validHash(head) ||
        reviewedHeads == null || !inspect(snapshot, note).conflict)
      throw new IOException("No reviewed Markdown provenance conflict");
    var history = snapshot.history(objectId(note), KIND);
    if (!history.headIds().equals(reviewedHeads) || reviewedHeads.size() < 2 ||
        reviewedHeads.size() > WorkspaceRevision.MAX_PARENTS)
      throw new IOException("Markdown provenance review changed");
    var noteHistory = snapshot.history(note, WorkspaceNote.KIND);
    if (noteHistory.state() != WorkspaceHistory.State.LIVE || !noteHistory.headIds().equals(Set.of(head)))
      throw new IOException("Markdown settlement needs a sole live note head");
    var source = WorkspaceNote.decode(noteHistory.heads().get(0));
    var revisions = snapshot.revisionsFor(note, WorkspaceNote.KIND);
    for (var record : history.heads())
    {
      String previous = new String(record.payload(), StandardCharsets.US_ASCII).split(":", -1)[2];
      if (!head.equals(previous) && !WorkspaceMapOwnership.descendsFrom(revisions, head, previous))
        throw new IOException("Markdown settlement does not incorporate every branch");
    }
    String base = projected.get(note);
    if (projected.containsKey(note))
    {
      boolean valid = false;
      for (var revision : revisions)
        if (!revision.deleted() && revision.id().equals(base) &&
            (head.equals(base) || WorkspaceMapOwnership.descendsFrom(revisions, head, base)))
          valid = true;
      if (!valid) throw new IOException("Markdown settlement checkpoint diverged");
    }
    WorkspaceMarkdownInventory.FileEntry found = null;
    for (var file : files.files)
      if (file.note != null && note.equals(file.note.id))
      {
        if (found != null) throw new IOException("Duplicate Markdown settlement file");
        found = file;
      }
    if (found == null || !Arrays.equals(found.note.encode(), source.encode()))
      throw new IOException("Markdown settlement file does not match");
    for (var file : files.files)
      if (file != found && file.path().equalsIgnoreCase(found.path()))
        throw new IOException("Ambiguous Markdown settlement path");
    var result = new WorkspaceRevision(objectId(note), author, KIND, reviewedHeads,
        false, payload(note, head, "settled"));
    snapshot.requireCapacity(List.of(result));
    return result;
  }

  /** A joint review breaks the dependency cycle between two conflicting
   * journals only when every file operation has already terminated.
   * Publish provenance first; the still-conflicting update journal blocks
   * ordinary mutation until its own reviewed settlement is published. */
  public static final class JointSettlement
  {
    public final WorkspaceRevision provenance, journal;
    public final String reviewId;

    private JointSettlement(WorkspaceRevision provenance, WorkspaceRevision journal,
        String base, String path, String hash)
    {
      this.provenance = provenance;
      this.journal = journal;
      reviewId = WorkspaceRevision.sha256((provenance.id() + "\n" + journal.id() + "\n" +
          (base == null ? "-" : base) + "\n" + path + "\n" + hash).getBytes(StandardCharsets.UTF_8));
    }
  }

  public static JointSettlement reviewJointSettlement(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected, UUID author,
      UUID note, String head, Set<String> provenanceHeads, Set<String> journalHeads)
      throws IOException
  {
    var journal = WorkspaceMarkdownUpdateJournal.terminalSettlement(snapshot, note, author, head, journalHeads);
    var provenance = settlementRecord(snapshot, files, projected, author, note, head, provenanceHeads);
    // settlementRecord verified the unique exact managed file; require
    // canonical physical name as well before closing both journals.
    for (var file : files.files)
      if (file.note != null && note.equals(file.note.id))
      {
        if (!file.name.equals(WorkspaceMarkdownFile.filename(file.note)))
          throw new IOException("Noncanonical joint settlement file");
        snapshot.requireCapacity(List.of(provenance, journal));
        return new JointSettlement(provenance, journal, projected.get(note), file.path(), file.hash);
      }
    throw new IOException("Missing joint settlement file");
  }

  /** Joint review with competing pending live-file operations. The
   * hypothetical snapshot is private to the review and never persisted. */
  public static final class JointPendingPlan
  {
    public final WorkspaceRevision provenance;
    public final WorkspaceMarkdownPendingRecovery.Plan pending;
    private final WorkspaceReplica.Snapshot preview;
    private final String base, path, hash;

    private JointPendingPlan(WorkspaceRevision provenance, WorkspaceMarkdownPendingRecovery.Plan pending,
        WorkspaceReplica.Snapshot preview, String base, String path, String hash)
    {
      this.provenance = provenance;
      this.pending = pending;
      this.preview = preview;
      this.base = base;
      this.path = path;
      this.hash = hash;
    }

    /** Bind all exact artifact observations into the proposed second
     * receipt before either record may be published. */
    public JointSettlement review(Map<String, WorkspaceMarkdownPendingRecovery.Observation> observed,
        UUID author) throws IOException
    {
      if (!provenance.authorId().equals(author)) throw new IOException("Joint pending review author changed");
      var journal = WorkspaceMarkdownPendingRecovery.receipt(preview, pending, observed, author);
      return new JointSettlement(provenance, journal, base, path, hash);
    }
  }

  public static JointPendingPlan prepareJointPending(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected, UUID author,
      UUID note, String head, Set<String> provenanceHeads, Set<String> journalHeads)
      throws IOException
  {
    var provenance = settlementRecord(snapshot, files, projected, author, note, head, provenanceHeads);
    var preview = snapshot.previewAddition(provenance);
    // Reuse the normal pending planner with a hypothetical, fully
    // validated provenance receipt. No new mutation permissions.
    var pending = WorkspaceMarkdownPendingRecovery.prepare(preview, files, projected, note, head, journalHeads);
    for (var file : files.files)
      if (file.note != null && note.equals(file.note.id))
        return new JointPendingPlan(provenance, pending, preview, projected.get(note), file.path(), file.hash);
    throw new IOException("Missing joint pending settlement file");
  }

  public static WorkspaceRevision reserve(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected,
      UUID author, UUID note, String head) throws IOException
  {
    if (author == null || inspect(snapshot, note).seen())
      throw new IOException("Markdown projection already reserved");
    files.creationCandidate(snapshot, projected, note, head);
    WorkspaceRevision record = new WorkspaceRevision(objectId(note), author, KIND,
        Set.of(), false, payload(note, head, false));
    // Preflight both immutable records before leaving an outstanding reservation.
    WorkspaceRevision confirmation = new WorkspaceRevision(objectId(note), author, KIND,
        Set.of(record.id()), false, payload(note, head, true));
    snapshot.requireCapacity(List.of(record, confirmation));
    return record;
  }

  /** Only the exact unique unconfirmed reservation may authorize a first
   * write in the same live operation. Never use this to retry absent files. */
  public static void requireReservation(WorkspaceReplica.Snapshot snapshot, UUID note,
      WorkspaceRevision reservation, String head) throws IOException
  {
    State state = inspect(snapshot, note);
    if (reservation == null || !WorkspaceRevision.validHash(head) ||
        state.conflict || state.verified || state.reservation == null ||
        !state.reservation.id().equals(reservation.id()) || !head.equals(state.head))
      throw new IOException("Markdown reservation changed");
  }

  /** Confirm the first reserved version or recover the latest already
   * confirmed version. Requires the exact unique file and sole live head;
   * never authorizes a write or adoption of unrelated bytes. */
  public static WorkspaceRevision confirm(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected,
      UUID author, UUID note, String head) throws IOException
  {
    State state = inspect(snapshot, note);
    if (author == null || !WorkspaceRevision.validHash(head) ||
        state.conflict || state.reservation == null || !head.equals(state.head))
      throw new IOException("Markdown reservation not recoverable");
    files.acknowledgeExact(snapshot, projected, Map.of(note, head));
    if (state.verified) return null;
    WorkspaceRevision record = new WorkspaceRevision(objectId(note), author, KIND,
        Set.of(state.reservation.id()), false, payload(note, head, true));
    snapshot.requireCapacity(List.of(record));
    return record;
  }

  /** Record an exact later file observation. Unknown devices may recover
   * an already confirmed version but cannot advance an untracked file. */
  public static WorkspaceRevision advance(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected,
      UUID author, UUID note, String head) throws IOException
  {
    State state = inspect(snapshot, note);
    if (author == null || !WorkspaceRevision.validHash(head) || state.conflict ||
        !state.verified || state.proof == null)
      throw new IOException("Markdown projection not confirmed");
    files.acknowledgeExact(snapshot, projected, Map.of(note, head));
    if (head.equals(state.head)) return null;
    if (!projected.containsKey(note) || !WorkspaceMapOwnership.descendsFrom(
        snapshot.revisionsFor(note, WorkspaceNote.KIND), head, state.head))
      throw new IOException("Markdown observation not descended from confirmed version");
    WorkspaceRevision record = new WorkspaceRevision(objectId(note), author, KIND,
        Set.of(state.proof.id()), false, payload(note, head, true));
    snapshot.requireCapacity(List.of(record));
    return record;
  }

  public static void requireConfirmed(WorkspaceReplica.Snapshot snapshot, UUID note, String head)
      throws IOException
  {
    State state = inspect(snapshot, note);
    if (!WorkspaceRevision.validHash(head) || state.conflict || !state.verified || !head.equals(state.head))
      throw new IOException("Markdown confirmation not verified");
  }
}
