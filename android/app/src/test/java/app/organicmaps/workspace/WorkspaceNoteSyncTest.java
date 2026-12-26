package app.organicmaps.workspace;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class WorkspaceNoteSyncTest
{
  private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), N = new UUID(0, 3);
  private static WorkspaceNote note(String text) { return new WorkspaceNote(N, "Folder", "Title", text); }
  private static final class Memory implements RevisionStore
  {
    final Map<String, WorkspaceRevision> records = new HashMap<>();
    public void publish(WorkspaceRevision revision) { records.putIfAbsent(revision.id(), revision); }
    public WorkspaceRevision read(String id) throws IOException
    {
      WorkspaceRevision result = records.get(id);
      if (result == null) throw new IOException("Missing revision");
      return result;
    }
    public List<String> listIds() { return new ArrayList<>(records.keySet()); }
  }

  @Test public void initialImportAndIndependentEdits() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var first = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), Map.of());
    assertEquals(1, first.publications.size());
    replica.publish(first.publications.get(0));
    var second = WorkspaceNoteSync.prepare(replica.refresh(), B, List.of(), Map.of());
    assertEquals("base", second.imports.get(0).text);
    var edit = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("new")), first.acknowledged);
    assertEquals(1, edit.publications.size());
    replica.publish(edit.publications.get(0));
    var pull = WorkspaceNoteSync.prepare(replica.refresh(), B, List.of(note("base")), second.acknowledged);
    assertEquals("new", pull.imports.get(0).text);
    assertTrue(WorkspaceNoteSync.verified(replica.refresh(), pull));
    var conflict = WorkspaceNoteSync.prepare(replica.refresh(), B, List.of(note("independent")), second.acknowledged);
    assertEquals(1L, conflict.conflicts());
    assertTrue(conflict.imports.isEmpty());
    assertTrue(conflict.publications.isEmpty());
    assertEquals(second.acknowledged, conflict.acknowledged);
  }

  @Test public void absenceAndTombstoneNeverDeleteOrReviveLocalData() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var first = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), Map.of());
    var root = first.publications.get(0);
    replica.publish(root);
    var missing = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(), first.acknowledged);
    assertEquals(1L, missing.conflicts());
    assertTrue(missing.imports.isEmpty());
    replica.publish(new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(root.id()), true, new byte[0]));
    var removed = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), first.acknowledged);
    assertEquals(1L, removed.conflicts());
    assertTrue(removed.publications.isEmpty());
  }

  @Test public void concurrentRootsAndUnseenBaselineAreNotAccepted() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var first = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), Map.of());
    replica.publish(first.publications.get(0));
    replica.publish(new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(), false, note("other").encode()));
    assertFalse(WorkspaceNoteSync.verified(replica.refresh(), first));
    var fork = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), first.acknowledged);
    assertEquals(2, fork.entries.get(0).remote.size());
    assertEquals(1L, fork.conflicts());
    try { WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), Map.of(N, "a".repeat(64))); fail(); }
    catch (IOException expected) {}
  }

  @Test public void checkpointRoundTripAndReviewChanges() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var first = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), Map.of());
    var other = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("edit")), Map.of());
    assertNotEquals(first.reviewId, other.reviewId);
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    WorkspaceNoteBaseline.write(new DataOutputStream(bytes), first.acknowledged);
    assertEquals(first.acknowledged, WorkspaceNoteBaseline.read(new DataInputStream(
        new ByteArrayInputStream(bytes.toByteArray()))));
    bytes.write(0);
    try { WorkspaceNoteBaseline.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()))); fail(); }
    catch (IOException expected) {}
  }
}
