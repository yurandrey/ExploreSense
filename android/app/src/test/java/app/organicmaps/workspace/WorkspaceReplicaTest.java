package app.organicmaps.workspace;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class WorkspaceReplicaTest
{
  private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), OBJECT = new UUID(1, 1);

  private static final class Memory implements RevisionStore
  {
    final Map<String, WorkspaceRevision> records = new HashMap<>();
    boolean failWrite, failRead, failList;

    @Override public void publish(WorkspaceRevision revision) throws IOException
    {
      if (failWrite) throw new IOException("write failed");
      records.putIfAbsent(revision.id(), revision);
    }
    @Override public WorkspaceRevision read(String id) throws IOException
    {
      if (failRead || !records.containsKey(id)) throw new IOException("read failed");
      return records.get(id);
    }
    @Override public List<String> listIds() throws IOException
    {
      if (failList) throw new IOException("list failed");
      return new ArrayList<>(records.keySet());
    }
  }

  private static WorkspaceRevision root()
  {
    return new WorkspaceRevision(OBJECT, A, "note", Set.of(), false, new byte[] {1});
  }

  @Test public void disappearedBranchRemainsKnownAndBlocksApplication() throws Exception
  {
    Memory known = new Memory(), shared = new Memory();
    WorkspaceReplica replica = new WorkspaceReplica(known, shared);
    WorkspaceRevision root = root();
    WorkspaceRevision a = new WorkspaceRevision(OBJECT, A, "note", Set.of(root.id()), false, new byte[] {2});
    WorkspaceRevision b = new WorkspaceRevision(OBJECT, B, "note", Set.of(root.id()), true, new byte[0]);
    for (WorkspaceRevision r : List.of(root, a, b)) shared.publish(r);
    assertTrue(replica.refresh().sharedComplete());
    assertEquals(WorkspaceHistory.State.CONFLICT, replica.refresh().history(OBJECT, "note").state());
    shared.records.remove(a.id());
    WorkspaceReplica.Snapshot snapshot = replica.refresh();
    assertFalse(snapshot.sharedComplete());
    assertEquals(Set.of(a.id()), snapshot.missingFromShared());
    assertEquals(WorkspaceHistory.State.CONFLICT, snapshot.history(OBJECT, "note").state());
    replica.retryKnown(a.id());
    assertTrue(replica.refresh().sharedComplete());
  }

  @Test public void failedPublicationRetainsLocalRevisionForRetry() throws Exception
  {
    Memory known = new Memory(), shared = new Memory();
    WorkspaceReplica replica = new WorkspaceReplica(known, shared);
    WorkspaceRevision root = root();
    shared.failWrite = true;
    try { replica.publish(root); fail(); }
    catch (IOException expected) {}
    assertEquals(root.id(), known.read(root.id()).id());
    assertFalse(replica.refresh().sharedComplete());
    shared.failWrite = false;
    replica.retryKnown(root.id());
    assertTrue(replica.refresh().sharedComplete());
    assertEquals(WorkspaceHistory.State.LIVE, replica.refresh().history(OBJECT, "note").state());
  }

  @Test public void failedReadOrListNeverReturnsApplicableSnapshot() throws Exception
  {
    Memory known = new Memory(), shared = new Memory();
    WorkspaceReplica replica = new WorkspaceReplica(known, shared);
    WorkspaceRevision root = root();
    replica.publish(root);
    shared.failRead = true;
    try { replica.refresh(); fail(); }
    catch (IOException expected) {}
    shared.failRead = false;
    shared.failList = true;
    try { replica.refresh(); fail(); }
    catch (IOException expected) {}
    assertEquals(root.id(), known.read(root.id()).id());
  }

  @Test public void outOfOrderTombstoneDoesNotApplyWithoutParent() throws Exception
  {
    Memory known = new Memory(), shared = new Memory();
    WorkspaceReplica replica = new WorkspaceReplica(known, shared);
    WorkspaceRevision root = root();
    WorkspaceRevision tombstone = new WorkspaceRevision(OBJECT, B, "note", Set.of(root.id()), true, new byte[0]);
    shared.publish(tombstone);
    WorkspaceReplica.Snapshot partial = replica.refresh();
    assertFalse(partial.sharedComplete());
    assertEquals(Set.of(root.id()), partial.missingAncestors());
    assertEquals(WorkspaceHistory.State.INCOMPLETE, partial.history(OBJECT, "note").state());
    shared.publish(root);
    assertEquals(WorkspaceHistory.State.DELETED, replica.refresh().history(OBJECT, "note").state());
  }

  @Test public void crossObjectParentAndKindCollisionRejected() throws Exception
  {
    Memory known = new Memory(), shared = new Memory();
    WorkspaceReplica replica = new WorkspaceReplica(known, shared);
    WorkspaceRevision root = root();
    UUID other = new UUID(1, 2);
    WorkspaceRevision invalid = new WorkspaceRevision(other, B, "note", Set.of(root.id()), false, new byte[] {3});
    shared.publish(root);
    assertTrue(replica.refresh().sharedComplete());
    shared.publish(invalid);
    try { replica.refresh(); fail(); }
    catch (IOException expected) {}
    assertFalse(known.records.containsKey(invalid.id()));
    shared.records.remove(invalid.id());
    assertTrue(replica.refresh().sharedComplete());
    Memory separate = new Memory();
    WorkspaceReplica second = new WorkspaceReplica(separate, new Memory());
    second.publish(root);
    WorkspaceRevision wrongKind = new WorkspaceRevision(OBJECT, B, "track", Set.of(), false, new byte[] {4});
    second.publish(wrongKind);
    try { second.refresh(); fail(); }
    catch (IOException expected) {}
  }

  @Test public void encodedSizeMatchesActualEnvelope()
  {
    WorkspaceRevision root = root();
    WorkspaceRevision edit = new WorkspaceRevision(OBJECT, B, "note", Set.of(root.id()), false, new byte[] {2, 3});
    assertEquals(root.encode().length, root.encodedSize());
    assertEquals(edit.encode().length, edit.encodedSize());
  }
}
