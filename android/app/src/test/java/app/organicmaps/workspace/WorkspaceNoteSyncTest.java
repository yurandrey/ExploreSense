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

  @Test public void absenceCannotPublishDeletionAndIncomingRemovalRequiresMaterialization() throws Exception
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
    assertEquals(0L, removed.conflicts());
    assertEquals(WorkspaceNoteSync.Action.REMOVE, removed.firstRemoval().action);
    assertEquals(root.id(), removed.acknowledged.get(N));
    assertTrue(removed.publications.isEmpty());
    assertTrue(removed.imports.isEmpty());
    assertEquals("base", removed.firstRemoval().local.text);
    var completed = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(), first.acknowledged);
    assertNull(completed.firstRemoval());
    assertEquals(removed.firstRemoval().remote.get(0).id(), completed.acknowledged.get(N));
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
  @Test public void reviewedDeletionPublishesOnceAndAcknowledgesAfterInterruptedCheckpoint() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var first = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), Map.of());
    var root = first.publications.get(0);
    replica.publish(root);
    var proof = Map.of(N, WorkspaceRevision.sha256(root.payload()));
    var deletion = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(), first.acknowledged, proof);
    assertEquals(1, deletion.publications.size());
    assertTrue(deletion.imports.isEmpty());
    var tombstone = deletion.publications.get(0);
    assertTrue(tombstone.deleted());
    assertEquals(Set.of(root.id()), tombstone.parents());
    assertEquals(tombstone.id(), deletion.acknowledged.get(N));
    replica.publish(tombstone);
    assertTrue(WorkspaceNoteSync.verified(replica.refresh(), deletion));
    // Publication survived; the local checkpoint did not.
    var resumed = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(), first.acknowledged, proof);
    assertEquals(0L, resumed.conflicts());
    assertTrue(resumed.publications.isEmpty());
    assertEquals(deletion.acknowledged, resumed.acknowledged);
    var again = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(), resumed.acknowledged, proof);
    assertEquals(0L, again.conflicts());
    assertEquals(resumed.acknowledged, again.acknowledged);
    assertTrue(again.publications.isEmpty());
    // An explicit restoration elsewhere is a live descendant of the deletion.
    var restored = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(tombstone.id()), false,
        note("restored").encode());
    replica.publish(restored);
    var receive = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(), again.acknowledged, proof);
    assertEquals("restored", receive.imports.get(0).text);
    assertEquals(restored.id(), receive.acknowledged.get(N));
  }

  @Test public void mismatchedMissingOrRevokedProofCannotPublishDeletion() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var first = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), Map.of());
    var root = first.publications.get(0);
    replica.publish(root);
    var correct = Map.of(N, WorkspaceRevision.sha256(root.payload()));
    for (Map<UUID, String> proof : List.of(Map.<UUID, String>of(),
        Map.of(N, ""), Map.of(N, WorkspaceRevision.sha256(note("edited").encode()))))
    {
      var plan = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(), first.acknowledged, proof);
      assertEquals(1L, plan.conflicts());
      assertTrue(plan.publications.isEmpty());
      assertTrue(plan.imports.isEmpty());
    }
    var noBaseline = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(), Map.of(), correct);
    assertEquals(1L, noBaseline.conflicts());
    assertTrue(noBaseline.imports.isEmpty());
    assertTrue(noBaseline.publications.isEmpty());
    try { WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), first.acknowledged, correct); fail(); }
    catch (IOException expected) {}
    var deletion = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(), first.acknowledged, correct);
    var revoked = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(), first.acknowledged, Map.of(N, ""));
    assertNotEquals(deletion.reviewId, revoked.reviewId);
  }

  @Test public void remoteEditAndLocalRecreationArePreservedAsConflicts() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var first = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), Map.of());
    var root = first.publications.get(0);
    replica.publish(root);
    var proof = Map.of(N, WorkspaceRevision.sha256(root.payload()));
    var deletion = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(), first.acknowledged, proof);
    var edit = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(root.id()), false, note("edit").encode());
    replica.publish(edit);
    var changed = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(), first.acknowledged, proof);
    assertEquals(1L, changed.conflicts());
    assertTrue(changed.publications.isEmpty());
    assertTrue(changed.imports.isEmpty());
    // If both operations escaped the same causal base, both immutable heads survive.
    replica.publish(deletion.publications.get(0));
    assertFalse(WorkspaceNoteSync.verified(replica.refresh(), deletion));
    var fork = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(), first.acknowledged, proof);
    assertEquals(1L, fork.conflicts());
    assertEquals(2, fork.entries.get(0).remote.size());

    WorkspaceReplica other = new WorkspaceReplica(new Memory(), new Memory());
    other.publish(root);
    other.publish(deletion.publications.get(0));
    var recreated = WorkspaceNoteSync.prepare(other.refresh(), A, List.of(note("recreated")), deletion.acknowledged);
    assertEquals(1L, recreated.conflicts());
    assertTrue(recreated.publications.isEmpty());
    assertTrue(recreated.imports.isEmpty());
  }

  @Test public void incomingRemovalNeverDiscardsUnacknowledgedLocalChanges() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var first = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), Map.of());
    var root = first.publications.get(0);
    replica.publish(root);
    var edit = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(root.id()), false, note("remote edit").encode());
    replica.publish(edit);
    var tomb = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(edit.id()), true, new byte[0]);
    replica.publish(tomb);
    var removal = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), first.acknowledged);
    assertNotNull(removal.firstRemoval());
    assertEquals(first.acknowledged, removal.acknowledged);
    assertTrue(WorkspaceNoteSync.verified(replica.refresh(), removal));
    for (var local : List.of(note("changed"), new WorkspaceNote(N, "Moved", "Title", "base"),
        new WorkspaceNote(N, "Folder", "Renamed", "base")))
    {
      var conflict = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(local), first.acknowledged);
      assertEquals(1L, conflict.conflicts());
      assertNull(conflict.firstRemoval());
    }
    var unseen = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), Map.of());
    assertEquals(1L, unseen.conflicts());
    assertNull(unseen.firstRemoval());
    replica.publish(new WorkspaceRevision(N, A, WorkspaceNote.KIND, Set.of(root.id()), false, note("fork").encode()));
    assertFalse(WorkspaceNoteSync.verified(replica.refresh(), removal));
    var fork = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), first.acknowledged);
    assertEquals(1L, fork.conflicts());
    assertNull(fork.firstRemoval());
  }

  @Test public void incomingRemovalIsInvalidatedByExplicitRestoration() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var first = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), Map.of());
    var root = first.publications.get(0);
    replica.publish(root);
    var tomb = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(root.id()), true, new byte[0]);
    replica.publish(tomb);
    var removal = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), first.acknowledged);
    assertNotNull(removal.firstRemoval());
    var restored = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(tomb.id()), false, note("restored").encode());
    replica.publish(restored);
    assertFalse(WorkspaceNoteSync.verified(replica.refresh(), removal));
    var next = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(note("base")), first.acknowledged);
    assertNull(next.firstRemoval());
    assertEquals("restored", next.imports.get(0).text);
  }

}
