package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class ResourceRemovalTest
{
  private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3);
  private static final ResourceIntent.Key KEY = new ResourceIntent.Key("comaps", "map", "X");

  @Test public void choicesPreserveGlobalExclusionAndExactMembership() throws Exception
  {
    WorkspaceRevision root = ResourceIntent.operation(KEY, ResourceIntent.Action.SYNC_ALL).append(A, List.of());
    var here = ResourceRemoval.operation(KEY, ResourceRemoval.Mode.HERE, Set.of(), Set.of(A, B))
        .append(A, List.of(root));
    var scope = ResourceIntent.evaluate(KEY, List.of(root, here)).scope();
    assertFalse(scope.wants(A));
    assertTrue(scope.wants(B));
    assertTrue(scope.wants(C));
    var keep = ResourceRemoval.operation(KEY, ResourceRemoval.Mode.SELECTED, Set.of(B), Set.of(A, B))
        .append(A, List.of(root, here));
    assertEquals(ResourceScope.only(Set.of(B)), ResourceIntent.evaluate(KEY, List.of(root, here, keep)).scope());
    var all = ResourceRemoval.operation(KEY, ResourceRemoval.Mode.SELECTED, Set.of(), Set.of(A, B))
        .append(A, List.of(root, here, keep));
    assertTrue(ResourceIntent.evaluate(KEY, List.of(root, here, keep, all)).scope().isRemoved());
    try { ResourceRemoval.operation(KEY, ResourceRemoval.Mode.SELECTED, Set.of(C), Set.of(A, B)); fail(); }
    catch (IOException expected) {}
    try { ResourceRemoval.operation(KEY, ResourceRemoval.Mode.ALL, Set.of(B), Set.of(A, B)); fail(); }
    catch (IOException expected) {}
  }

  @Test public void claimsAreOneShotAndIsolatedByWorkspaceDeviceAndDirective() throws Exception
  {
    Path root = Files.createTempDirectory("es-removal-ledger");
    String first = "a".repeat(64), second = "b".repeat(64);
    try
    {
      RemovalLedger ledger = new RemovalLedger(root.toFile(), A, B);
      assertFalse(ledger.claimed(KEY.id(), first));
      assertTrue(ledger.claim(KEY.id(), first));
      RemovalLedger reopened = new RemovalLedger(root.toFile(), A, B);
      assertTrue(reopened.claimed(KEY.id(), first));
      assertFalse(reopened.claim(KEY.id(), first));
      assertTrue(reopened.claim(KEY.id(), second));
      assertFalse(new RemovalLedger(root.toFile(), C, B).claimed(KEY.id(), first));
      assertFalse(new RemovalLedger(root.toFile(), A, C).claimed(KEY.id(), first));
      try { ledger.claim(KEY.id(), "../outside"); fail(); }
      catch (IOException expected) {}
    }
    finally
    {
      try (var paths = Files.walk(root))
      {
        for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList())) Files.delete(path);
      }
    }
  }
}
