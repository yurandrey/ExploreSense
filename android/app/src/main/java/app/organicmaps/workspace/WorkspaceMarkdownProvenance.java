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
    return ("ESMP1:" + note + ":" + head + ":" + (verified ? "verified" : "reserved"))
        .getBytes(StandardCharsets.US_ASCII);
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
            !("reserved".equals(parts[3]) || "verified".equals(parts[3])))
          throw new IOException("Invalid Markdown provenance");
        boolean verified = "verified".equals(parts[3]);
        if (!Arrays.equals(record.payload(), payload(note, parts[2], verified)) ||
            (verified ? record.parents().size() != 1 : !record.parents().isEmpty()))
          throw new IOException("Invalid Markdown provenance relationship");
        WorkspaceRevision source = sources.get(parts[2]);
        if (source == null || source.deleted()) throw new IOException("Markdown provenance source missing");
        if (validated.add(source.id())) WorkspaceNote.decode(source);
        references.put(record.id(), parts[2]);
        if (!verified) roots.put(record.id(), record);
      }
      // Every confirmation references a reservation or an earlier confirmation.
      // First confirmation must name the reserved version; later observations
      // can advance only along the note's own causal history.
      Map<String, WorkspaceRevision> observations = new java.util.TreeMap<>();
      List<WorkspaceRevision> noteHistory = snapshot.revisionsFor(note, WorkspaceNote.KIND);
      for (WorkspaceRevision record : records)
        if (!record.parents().isEmpty())
        {
          String parent = record.parents().iterator().next();
          String previous = references.get(parent), current = references.get(record.id());
          if (previous == null || (!previous.equals(current) &&
              (roots.containsKey(parent) ||
               (!sources.get(current).parents().contains(previous) &&
                !WorkspaceMapOwnership.descendsFrom(noteHistory, current, previous)))))
            throw new IOException("Invalid Markdown confirmation");
          observations.merge(current, record,
              (a, b) -> a.id().compareTo(b.id()) <= 0 ? a : b);
        }
      if (roots.size() > 1) return new State(null, null, null, false, true);
      if (roots.isEmpty())
      {
        if (!records.isEmpty()) throw new IOException("Missing Markdown reservation");
        return new State(null, null, null, false, false);
      }
      WorkspaceRevision root = roots.values().iterator().next();
      if (observations.isEmpty()) return new State(root, null, references.get(root.id()), false, false);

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
      return new State(root, latest.getValue(), latest.getKey(), true, false);
    }
    catch (IllegalArgumentException ex) { throw new IOException("Invalid Markdown provenance identity", ex); }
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
