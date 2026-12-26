package app.organicmaps.workspace;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class WorkspaceDownloadBatchTest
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

  @Test public void groupLocalThenGlobalAndNoDuplicateIntent() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var keys = List.of(X, Y);
    var batch = WorkspaceDownloadBatch.prepare(replica.refresh(), A, keys, false);
    assertEquals(2, batch.size());
    for (var revision : batch) replica.publish(revision);
    assertTrue(WorkspaceDownloadBatch.approved(new ResourceInventory(replica.refresh()), A, keys, false));
    assertFalse(WorkspaceDownloadBatch.approved(new ResourceInventory(replica.refresh()), B, keys, false));
    assertTrue(WorkspaceDownloadBatch.prepare(replica.refresh(), A, keys, false).isEmpty());
    for (var revision : WorkspaceDownloadBatch.prepare(replica.refresh(), A, keys, true)) replica.publish(revision);
    assertTrue(WorkspaceDownloadBatch.approved(new ResourceInventory(replica.refresh()), B, keys, true));
    assertTrue(WorkspaceDownloadBatch.prepare(replica.refresh(), A, keys, true).isEmpty());
  }

  @Test public void conflictOrDuplicateRejectsWholeBatchBeforePublication() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    replica.publish(ResourceIntent.operation(Y, ResourceIntent.Action.SYNC_HERE).append(A, List.of()));
    replica.publish(ResourceIntent.operation(Y, ResourceIntent.Action.REMOVE_ALL).append(B, List.of()));
    try { WorkspaceDownloadBatch.prepare(replica.refresh(), A, List.of(X, Y), true); fail(); }
    catch (IOException expected) {}
    assertTrue(replica.refresh().revisionsFor(X.id(), ResourceIntent.KIND).isEmpty());
    try { WorkspaceDownloadBatch.prepare(replica.refresh(), A, List.of(X, X), true); fail(); }
    catch (IOException expected) {}
  }

  @Test public void absentKnownRevisionPreventsBatch() throws Exception
  {
    Memory known = new Memory(), shared = new Memory();
    WorkspaceReplica replica = new WorkspaceReplica(known, shared);
    var root = ResourceIntent.operation(X, ResourceIntent.Action.SYNC_ALL).append(A, List.of());
    replica.publish(root);
    shared.records.remove(root.id());
    assertFalse(WorkspaceDownloadBatch.approved(new ResourceInventory(replica.refresh()), A, List.of(X), true));
    try { WorkspaceDownloadBatch.prepare(replica.refresh(), A, List.of(Y), true); fail(); }
    catch (IOException expected) {}
  }
}
