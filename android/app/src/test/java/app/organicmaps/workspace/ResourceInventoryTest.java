package app.organicmaps.workspace;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class ResourceInventoryTest
{
  private static final UUID A = new UUID(0, 1), B = new UUID(0, 2);
  private static final ResourceIntent.Key MAP = new ResourceIntent.Key("comaps", "map", "Finland_Helsinki");
  private static final ResourceIntent.Key OTHER = new ResourceIntent.Key("future", "terrain", "tile-1");

  private static final class Memory implements RevisionStore
  {
    final Map<String, WorkspaceRevision> records = new HashMap<>();
    @Override public void publish(WorkspaceRevision revision) { records.putIfAbsent(revision.id(), revision); }
    @Override public WorkspaceRevision read(String id) throws IOException
    {
      WorkspaceRevision record = records.get(id);
      if (record == null) throw new IOException("Missing revision");
      return record;
    }
    @Override public List<String> listIds() { return new ArrayList<>(records.keySet()); }
  }

  private static ResourceInventory.Entry entry(ResourceInventory inventory, ResourceIntent.Key key)
  {
    return inventory.entries().stream().filter(e -> key.equals(e.key)).findFirst().orElseThrow();
  }

  @Test public void discoversRemoteOnlyRemovedAndUnknownProviderResources() throws Exception
  {
    Memory known = new Memory(), shared = new Memory();
    WorkspaceReplica replica = new WorkspaceReplica(known, shared);
    WorkspaceRevision root = ResourceIntent.operation(MAP, ResourceIntent.Action.SYNC_ALL).append(A, List.of());
    replica.publish(root);
    replica.publish(ResourceIntent.operation(MAP, ResourceIntent.Action.REMOVE_ALL).append(B, List.of(root)));
    replica.publish(ResourceIntent.operation(OTHER, ResourceIntent.Action.SYNC_HERE).append(B, List.of()));
    ResourceInventory inventory = new ResourceInventory(replica.refresh());
    assertTrue(inventory.complete());
    assertEquals(2, inventory.entries().size());
    assertTrue(entry(inventory, MAP).evaluation.scope().isRemoved());
    assertTrue(entry(inventory, OTHER).evaluation.scope().wants(B));
    assertFalse(entry(inventory, OTHER).evaluation.scope().wants(A));
  }

  @Test public void additiveConflictExposedAndMergedWithoutLosingDeviceMembership() throws Exception
  {
    Memory known = new Memory(), shared = new Memory();
    WorkspaceReplica replica = new WorkspaceReplica(known, shared);
    replica.publish(ResourceIntent.operation(MAP, ResourceIntent.Action.SYNC_HERE).append(A, List.of()));
    replica.publish(ResourceIntent.operation(MAP, ResourceIntent.Action.SYNC_HERE).append(B, List.of()));
    ResourceInventory inventory = new ResourceInventory(replica.refresh());
    ResourceInventory.Entry entry = entry(inventory, MAP);
    assertTrue(entry.evaluation.canMergeAdditions());
    replica.publish(entry.automaticMerge());
    ResourceScope scope = entry(new ResourceInventory(replica.refresh()), MAP).evaluation.scope();
    assertTrue(scope.wants(A));
    assertTrue(scope.wants(B));
    assertFalse(scope.isGlobal());
  }

  @Test public void missingKnownRevisionBlocksInventoryAndMalformedResourceRejected() throws Exception
  {
    Memory known = new Memory(), shared = new Memory();
    WorkspaceReplica replica = new WorkspaceReplica(known, shared);
    WorkspaceRevision root = ResourceIntent.operation(MAP, ResourceIntent.Action.SYNC_ALL).append(A, List.of());
    replica.publish(root);
    shared.records.remove(root.id());
    ResourceInventory partial = new ResourceInventory(replica.refresh());
    assertFalse(partial.complete());
    assertEquals(1, partial.entries().size());
    replica.retryKnown(root.id());
    replica.publish(new WorkspaceRevision(OTHER.id(), B, ResourceIntent.KIND, List.of(), false, new byte[] {1}));
    try { new ResourceInventory(replica.refresh()); fail(); } catch (IOException expected) {}
  }
}
