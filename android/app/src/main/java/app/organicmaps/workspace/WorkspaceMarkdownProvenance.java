package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Workspace-wide, append-only first-projection evidence. A reservation is
 * published before touching SAF. Even an interrupted reservation prevents
 * another device from treating an absent document as a new note. */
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
    public final WorkspaceRevision reservation;
    public final String head;
    public final boolean verified, conflict;

    private State(WorkspaceRevision reservation, String head, boolean verified, boolean conflict)
    {
      this.reservation = reservation;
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
      for (WorkspaceRevision record : records)
      {
        if (record.deleted()) throw new IOException("Deleted Markdown provenance");
        String[] parts = new String(record.payload(), StandardCharsets.US_ASCII).split(":", -1);
        if (parts.length != 4 || !"ESMP1".equals(parts[0]) || !note.toString().equals(parts[1]) ||
            !WorkspaceRevision.validHash(parts[2]) ||
            !("reserved".equals(parts[3]) || "verified".equals(parts[3])))
          throw new IOException("Invalid Markdown provenance");
        boolean verified = "verified".equals(parts[3]);
        if (!Arrays.equals(record.payload(), payload(note, parts[2], verified)) ||
            (verified ? record.parents().size() != 1 : !record.parents().isEmpty()))
          throw new IOException("Invalid Markdown provenance relationship");
        boolean found = false;
        for (WorkspaceRevision revision : snapshot.revisionsFor(note, WorkspaceNote.KIND))
          if (revision.id().equals(parts[2]) && !revision.deleted())
          {
            WorkspaceNote.decode(revision);
            found = true;
            break;
          }
        if (!found) throw new IOException("Markdown provenance source missing");
        references.put(record.id(), parts[2]);
        if (!verified) roots.put(record.id(), record);
      }
      boolean verified = false;
      for (WorkspaceRevision record : records)
        if (!record.parents().isEmpty())
        {
          String parent = record.parents().iterator().next();
          if (!roots.containsKey(parent) || !references.get(parent).equals(references.get(record.id())))
            throw new IOException("Invalid Markdown confirmation");
          verified = true;
        }
      if (roots.size() > 1) return new State(null, null, false, true);
      if (roots.isEmpty()) return new State(null, null, false, false);
      WorkspaceRevision root = roots.values().iterator().next();
      return new State(root, references.get(root.id()), verified, false);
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
    snapshot.requireCapacity(List.of(record));
    return record;
  }

  /** Only the exact unique unconfirmed reservation may authorize a first
   * write in the same live operation. Never use this to retry absent files. */
  public static void requireReservation(WorkspaceReplica.Snapshot snapshot, UUID note,
      WorkspaceRevision reservation, String head) throws IOException
  {
    State state = inspect(snapshot, note);
    if (state.conflict || state.verified || state.reservation == null ||
        !state.reservation.id().equals(reservation.id()) || !head.equals(state.head))
      throw new IOException("Markdown reservation changed");
  }

  /** Recovery can confirm only a unique exact file and its original live
   * shared head. It cannot authorize a new write, an adoption of unrelated
   * bytes, or a rollback from a newer shared note. */
  public static WorkspaceRevision confirm(WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, Map<UUID, String> projected,
      UUID author, UUID note, String head) throws IOException
  {
    State state = inspect(snapshot, note);
    if (author == null || state.conflict || state.reservation == null || !head.equals(state.head))
      throw new IOException("Markdown reservation not recoverable");
    files.acknowledgeExact(snapshot, projected, Map.of(note, head));
    if (state.verified) return null;
    WorkspaceRevision record = new WorkspaceRevision(objectId(note), author, KIND,
        Set.of(state.reservation.id()), false, payload(note, head, true));
    snapshot.requireCapacity(List.of(record));
    return record;
  }

  public static void requireConfirmed(WorkspaceReplica.Snapshot snapshot, UUID note, String head)
      throws IOException
  {
    State state = inspect(snapshot, note);
    if (state.conflict || !state.verified || !head.equals(state.head))
      throw new IOException("Markdown confirmation not verified");
  }
}
