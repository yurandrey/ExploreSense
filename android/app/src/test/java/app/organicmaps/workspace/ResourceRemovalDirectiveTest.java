package app.organicmaps.workspace;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class ResourceRemovalDirectiveTest
{
  private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3);
  private static final ResourceIntent.Key KEY = new ResourceIntent.Key("comaps", "map", "X");
  private static WorkspaceRevision append(List<WorkspaceRevision> history, UUID author, ResourceIntent.Action action)
      throws Exception
  {
    WorkspaceRevision revision = ResourceIntent.operation(KEY, action).append(author, history);
    history.add(revision);
    return revision;
  }
  private static String directive(List<WorkspaceRevision> history, UUID device) throws Exception
  {
    return ResourceIntent.removalDirective(KEY, history, device);
  }

  @Test public void absentMembershipNeverAuthorizesRemoval() throws Exception
  {
    List<WorkspaceRevision> history = new ArrayList<>();
    assertNull(directive(history, B));
    append(history, A, ResourceIntent.Action.SYNC_HERE);
    assertNull(directive(history, B));
    WorkspaceRevision remove = append(history, B, ResourceIntent.Action.REMOVE_HERE);
    assertEquals(remove.id(), directive(history, B));
    assertNull(directive(history, C));
    append(history, B, ResourceIntent.Action.SYNC_HERE);
    assertNull(directive(history, B));
  }

  @Test public void explicitGlobalRemovalAndSelectedRetentionHaveDifferentRecipients() throws Exception
  {
    List<WorkspaceRevision> history = new ArrayList<>();
    append(history, A, ResourceIntent.Action.SYNC_ALL);
    WorkspaceRevision remove = append(history, B, ResourceIntent.Action.REMOVE_ALL);
    assertEquals(remove.id(), directive(history, A));
    assertEquals(remove.id(), directive(history, C));
    append(history, A, ResourceIntent.Action.SYNC_HERE);
    assertNull(directive(history, A));
    assertEquals(remove.id(), directive(history, C));
    WorkspaceRevision retain = ResourceIntent.retain(KEY, Set.of(B)).append(B, history);
    history.add(retain);
    assertEquals(retain.id(), directive(history, A));
    assertEquals(retain.id(), directive(history, C));
    assertNull(directive(history, B));
    append(history, B, ResourceIntent.Action.SYNC_ALL);
    assertNull(directive(history, C));
  }

  @Test public void deterministicMergePreservesExplicitExclusionButNotNewMembership() throws Exception
  {
    List<WorkspaceRevision> history = new ArrayList<>();
    append(history, A, ResourceIntent.Action.SYNC_ALL);
    WorkspaceRevision remove = append(history, C, ResourceIntent.Action.REMOVE_HERE);
    history.add(ResourceIntent.operation(KEY, ResourceIntent.Action.SYNC_HERE).append(A, history));
    List<WorkspaceRevision> base = List.copyOf(history);
    history.add(ResourceIntent.operation(KEY, ResourceIntent.Action.SYNC_HERE).append(A, base));
    history.add(ResourceIntent.operation(KEY, ResourceIntent.Action.SYNC_HERE).append(B, base));
    assertNull(directive(history, C));
    history.add(ResourceIntent.merge(KEY, history));
    assertEquals(remove.id(), directive(history, C));
    append(history, C, ResourceIntent.Action.SYNC_HERE);
    assertNull(directive(history, C));
  }

  @Test public void conflictingIncompleteAndManualResolutionDoNotAuthorizeRemoval() throws Exception
  {
    List<WorkspaceRevision> history = new ArrayList<>();
    WorkspaceRevision root = append(history, A, ResourceIntent.Action.SYNC_ALL);
    WorkspaceRevision remove = ResourceIntent.operation(KEY, ResourceIntent.Action.REMOVE_ALL).append(A, history);
    assertNull(directive(List.of(remove), C));
    history.add(remove);
    history.add(ResourceIntent.operation(KEY, ResourceIntent.Action.SYNC_HERE).append(B, List.of(root)));
    assertNull(directive(history, C));
    ResourceIntent.Evaluation conflict = ResourceIntent.evaluate(KEY, history);
    history.add(ResourceIntent.resolve(KEY, A, history, conflict.heads(), ResourceScope.removed()));
    assertNull(directive(history, C));
    WorkspaceRevision confirmed = append(history, A, ResourceIntent.Action.REMOVE_ALL);
    assertEquals(confirmed.id(), directive(history, C));
  }
}
