package app.organicmaps.workspace;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class ResourceIntentTest
{
  private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3);
  private static final ResourceIntent.Key KEY = new ResourceIntent.Key("comaps", "map", "Finland_Helsinki");
  private static ResourceIntent op(ResourceIntent.Action action) { return ResourceIntent.operation(KEY, action); }
  private static ResourceScope scope(List<WorkspaceRevision> history) throws IOException
  {
    return ResourceIntent.evaluate(KEY, history).scope();
  }

  @Test public void allActionsPersistAndPreventAutomaticRedownload() throws Exception
  {
    List<WorkspaceRevision> history = new ArrayList<>();
    history.add(op(ResourceIntent.Action.SYNC_ALL).append(A, history));
    assertTrue(scope(history).wants(C));
    history.add(op(ResourceIntent.Action.REMOVE_HERE).append(B, history));
    assertFalse(scope(history).wants(B));
    assertTrue(scope(history).wants(C));
    history.add(op(ResourceIntent.Action.SYNC_HERE).append(B, history));
    assertTrue(scope(history).wants(B));
    history.add(ResourceIntent.retain(KEY, Set.of(A, B)).append(A, history));
    assertFalse(scope(history).isGlobal());
    assertFalse(scope(history).wants(C));
    history.add(op(ResourceIntent.Action.REMOVE_ALL).append(A, history));
    assertTrue(scope(history).isRemoved());
    history.add(op(ResourceIntent.Action.SYNC_HERE).append(C, history));
    assertEquals(ResourceScope.only(Set.of(C)), scope(history));
  }

  @Test public void concurrentFirstDownloadsMergeWithoutGlobalPromotion() throws Exception
  {
    WorkspaceRevision a = op(ResourceIntent.Action.SYNC_HERE).append(A, List.of());
    WorkspaceRevision b = op(ResourceIntent.Action.SYNC_HERE).append(B, List.of());
    List<WorkspaceRevision> history = new ArrayList<>(List.of(b, a));
    ResourceIntent.Evaluation result = ResourceIntent.evaluate(KEY, history);
    assertEquals(ResourceIntent.State.CONFLICT, result.state());
    assertTrue(result.canMergeAdditions());
    WorkspaceRevision merged = ResourceIntent.merge(KEY, history);
    assertEquals(merged.id(), ResourceIntent.merge(KEY, List.of(a, b)).id());
    history.add(merged);
    assertEquals(ResourceScope.only(Set.of(A, B)), scope(history));
    assertFalse(scope(history).wants(C));
  }

  @Test public void removeAndAddConflictRequiresReviewedHeads() throws Exception
  {
    WorkspaceRevision root = op(ResourceIntent.Action.SYNC_ALL).append(A, List.of());
    WorkspaceRevision remove = op(ResourceIntent.Action.REMOVE_ALL).append(A, List.of(root));
    WorkspaceRevision add = op(ResourceIntent.Action.SYNC_HERE).append(B, List.of(root));
    List<WorkspaceRevision> history = new ArrayList<>(List.of(add, remove, root));
    ResourceIntent.Evaluation conflict = ResourceIntent.evaluate(KEY, history);
    assertEquals(ResourceIntent.State.CONFLICT, conflict.state());
    assertFalse(conflict.canMergeAdditions());
    try { conflict.scope(); fail(); } catch (IllegalStateException expected) {}
    try { ResourceIntent.merge(KEY, history); fail(); } catch (IOException expected) {}
    try { ResourceIntent.resolve(KEY, A, history, Set.of(remove.id()), ResourceScope.removed()); fail(); }
    catch (IOException expected) {}
    history.add(ResourceIntent.resolve(KEY, A, history, conflict.heads(), ResourceScope.only(Set.of(B))));
    assertEquals(ResourceScope.only(Set.of(B)), scope(history));
  }

  @Test public void retainOnlyCannotMasqueradeAsAdditiveOperation() throws Exception
  {
    WorkspaceRevision root = op(ResourceIntent.Action.SYNC_HERE).append(A, List.of());
    WorkspaceRevision a = ResourceIntent.retain(KEY, Set.of(A, B)).append(A, List.of(root));
    WorkspaceRevision b = op(ResourceIntent.Action.SYNC_HERE).append(C, List.of(root));
    assertFalse(ResourceIntent.evaluate(KEY, List.of(root, a, b)).canMergeAdditions());
  }

  @Test public void missingParentAndCorruptOrWrongKeyRejected() throws Exception
  {
    WorkspaceRevision root = op(ResourceIntent.Action.SYNC_ALL).append(A, List.of());
    WorkspaceRevision child = op(ResourceIntent.Action.REMOVE_HERE).append(B, List.of(root));
    assertEquals(ResourceIntent.State.INCOMPLETE, ResourceIntent.evaluate(KEY, List.of(child)).state());
    WorkspaceRevision corrupt = new WorkspaceRevision(KEY.id(), A, ResourceIntent.KIND, Set.of(), false, new byte[] {1});
    try { ResourceIntent.evaluate(KEY, List.of(corrupt)); fail(); } catch (IOException expected) {}
    ResourceIntent.Key other = new ResourceIntent.Key("comaps", "map", "Other");
    assertFalse(KEY.id().equals(other.id()));
    assertEquals(KEY.id(), new ResourceIntent.Key("comaps", "map", "Finland_Helsinki").id());
    try { ResourceIntent.evaluate(other, List.of(root)); fail(); } catch (IllegalArgumentException expected) {}
    try { new ResourceIntent.Key("comaps", "map", "https://example.com"); fail(); }
    catch (IllegalArgumentException expected) {}
  }
}
