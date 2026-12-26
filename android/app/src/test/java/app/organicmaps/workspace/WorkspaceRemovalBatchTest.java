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

public class WorkspaceRemovalBatchTest
{
  private static final UUID A = new UUID(0, 1), B = new UUID(0, 2);
  private static final ResourceIntent.Key X = new ResourceIntent.Key("comaps", "map", "X");
  private static final ResourceIntent.Key Y = new ResourceIntent.Key("comaps", "map", "Y");
  private static final class Memory implements RevisionStore
  {
    final Map<String, WorkspaceRevision> records = new HashMap<>();
    public void publish(WorkspaceRevision revision) { records.putIfAbsent(revision.id(), revision); }
    public WorkspaceRevision read(String id) throws IOException
    {
      WorkspaceRevision r = records.get(id);
      if (r == null) throw new IOException("Missing revision");
      return r;
    }
    public List<String> listIds() { return new ArrayList<>(records.keySet()); }
  }

  @Test public void groupHereDoesNotCreateGlobalMembershipForUnregisteredMap() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    replica.publish(ResourceIntent.operation(X, ResourceIntent.Action.SYNC_ALL).append(A, List.of()));
    WorkspaceReplica.Snapshot snapshot = replica.refresh();
    var changes = WorkspaceRemovalBatch.prepare(new ResourceInventory(snapshot), snapshot, A,
        List.of(X, Y), ResourceRemoval.Mode.HERE, Set.of(), Set.of(A, B));
    assertEquals(2, changes.size());
    for (var change : changes) replica.publish(change);
    var result = replica.refresh();
    assertTrue(WorkspaceRemovalBatch.approved(new ResourceInventory(result), changes));
    var x = ResourceIntent.evaluate(X, result.revisionsFor(X.id(), ResourceIntent.KIND)).scope();
    var y = ResourceIntent.evaluate(Y, result.revisionsFor(Y.id(), ResourceIntent.KIND)).scope();
    assertFalse(x.wants(A));
    assertTrue(x.wants(B));
    assertTrue(y.isRemoved());
    assertFalse(y.wants(B));
  }

  @Test public void changedHeadOrDuplicateRejectsWholeBatch() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var reviewed = new ResourceInventory(replica.refresh());
    replica.publish(ResourceIntent.operation(Y, ResourceIntent.Action.SYNC_HERE).append(B, List.of()));
    try
    {
      WorkspaceRemovalBatch.prepare(reviewed, replica.refresh(), A, List.of(X, Y),
          ResourceRemoval.Mode.ALL, Set.of(), Set.of(A, B));
      fail();
    }
    catch (IOException expected) {}
    assertTrue(replica.refresh().revisionsFor(X.id(), ResourceIntent.KIND).isEmpty());
    var current = replica.refresh();
    try
    {
      WorkspaceRemovalBatch.prepare(new ResourceInventory(current), current, A, List.of(X, X),
          ResourceRemoval.Mode.ALL, Set.of(), Set.of(A, B));
      fail();
    }
    catch (IOException expected) {}
  }

  @Test public void subsequentChangeIsNotReportedAsExactSuccessfulBatch() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var snapshot = replica.refresh();
    var changes = WorkspaceRemovalBatch.prepare(new ResourceInventory(snapshot), snapshot, A, List.of(X),
        ResourceRemoval.Mode.SELECTED, Set.of(B), Set.of(A, B));
    replica.publish(changes.get(0));
    assertTrue(WorkspaceRemovalBatch.approved(new ResourceInventory(replica.refresh()), changes));
    replica.publish(ResourceIntent.operation(X, ResourceIntent.Action.SYNC_HERE).append(A, changes));
    assertFalse(WorkspaceRemovalBatch.approved(new ResourceInventory(replica.refresh()), changes));
  }
}
