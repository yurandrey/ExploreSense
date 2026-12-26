package app.organicmaps.workspace;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class WorkspaceMapOwnershipTest
{
  private static final UUID W = new UUID(0, 1), A = new UUID(0, 2), B = new UUID(0, 3);
  private static final ResourceIntent.Key KEY = new ResourceIntent.Key("comaps", "map", "X");

  @Test public void ownershipTokenBoundToWorkspaceAndDevice() throws Exception
  {
    var root = ResourceIntent.operation(KEY, ResourceIntent.Action.SYNC_ALL).append(A, List.of());
    String token = WorkspaceMapOwnership.token(W, A, root.id());
    assertEquals(root.id(), WorkspaceMapOwnership.head(W, A, token));
    assertNull(WorkspaceMapOwnership.head(W, B, token));
    assertNull(WorkspaceMapOwnership.head(B, A, token));
    assertNull(WorkspaceMapOwnership.head(W, A, token + "/invalid"));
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
}
