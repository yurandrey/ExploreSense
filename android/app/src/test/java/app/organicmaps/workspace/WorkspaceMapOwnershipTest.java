package app.organicmaps.workspace;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class WorkspaceMapOwnershipTest
{
  private static final UUID W = new UUID(0, 1), A = new UUID(0, 2), B = new UUID(0, 3);
  private static final UUID EPOCH = new UUID(0, 4), RECONNECTED = new UUID(0, 5);
  private static final ResourceIntent.Key KEY = new ResourceIntent.Key("comaps", "map", "X");

  @Test public void ownershipTokenBoundToWorkspaceAndDevice() throws Exception
  {
    var root = ResourceIntent.operation(KEY, ResourceIntent.Action.SYNC_ALL).append(A, List.of());
    String token = WorkspaceMapOwnership.token(W, A, EPOCH, root.id());
    assertEquals(root.id(), WorkspaceMapOwnership.head(W, A, EPOCH, token));
    assertNull(WorkspaceMapOwnership.head(W, B, EPOCH, token));
    assertNull(WorkspaceMapOwnership.head(B, A, EPOCH, token));
    assertNull(WorkspaceMapOwnership.head(W, A, EPOCH, token + "/invalid"));
    assertNull(WorkspaceMapOwnership.head(W, A, RECONNECTED, token));
  }

  @Test public void onlyCausallyLaterRemovalCanAct() throws Exception
  {
    var root = ResourceIntent.operation(KEY, ResourceIntent.Action.SYNC_ALL).append(A, List.of());
    var removal = ResourceIntent.operation(KEY, ResourceIntent.Action.REMOVE_ALL).append(B, List.of(root));
    var later = ResourceIntent.operation(KEY, ResourceIntent.Action.SYNC_HERE).append(A, List.of(root, removal));
    var history = List.of(root, removal, later);
    assertTrue(WorkspaceMapOwnership.descendsFrom(history, removal.id(), root.id()));
    assertFalse(WorkspaceMapOwnership.descendsFrom(history, removal.id(), later.id()));
    assertFalse(WorkspaceMapOwnership.descendsFrom(history, removal.id(), removal.id()));
    assertFalse(WorkspaceMapOwnership.descendsFrom(List.of(removal), removal.id(), root.id()));
    assertFalse(WorkspaceMapOwnership.descendsFrom(history, null, root.id()));
  }

  private static final class Memory implements RevisionStore
  {
    final Map<String, WorkspaceRevision> records = new HashMap<>();
    public void publish(WorkspaceRevision revision) { records.putIfAbsent(revision.id(), revision); }
    public WorkspaceRevision read(String id) throws IOException
    {
      WorkspaceRevision record = records.get(id);
      if (record == null) throw new IOException("Missing revision");
      return record;
    }
    public List<String> listIds() { return new ArrayList<>(records.keySet()); }
  }

  @Test public void actualInventoryRequiresWantedOriginAndExplicitLaterRemoval() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var root = ResourceIntent.operation(KEY, ResourceIntent.Action.SYNC_ALL).append(A, List.of());
    replica.publish(root);
    var entry = new ResourceInventory(replica.refresh()).entries().get(0);
    String token = entry.ownershipToken(W, A, EPOCH);
    assertEquals(root.id(), WorkspaceMapOwnership.head(W, A, EPOCH, token));
    assertNull(entry.ownedRemovalDirective(W, A, EPOCH, token));
    var remove = ResourceIntent.operation(KEY, ResourceIntent.Action.REMOVE_HERE).append(A, List.of(root));
    replica.publish(remove);
    entry = new ResourceInventory(replica.refresh()).entries().get(0);
    assertEquals(remove.id(), entry.ownedRemovalDirective(W, A, EPOCH, token));
    assertNull(entry.ownershipToken(W, A, EPOCH));
    assertNull(entry.ownedRemovalDirective(W, A, RECONNECTED, token));
    assertNull(entry.ownedRemovalDirective(W, B, EPOCH, token));
    var restore = ResourceIntent.operation(KEY, ResourceIntent.Action.SYNC_HERE).append(A, List.of(root, remove));
    replica.publish(restore);
    entry = new ResourceInventory(replica.refresh()).entries().get(0);
    assertNull(entry.ownedRemovalDirective(W, A, EPOCH, token));
    String replacement = entry.ownershipToken(W, A, EPOCH);
    assertFalse(WorkspaceMapOwnership.descendsFrom(List.of(root, remove, restore), remove.id(),
        WorkspaceMapOwnership.head(W, A, EPOCH, replacement)));
  }

}
