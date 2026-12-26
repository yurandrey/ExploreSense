package app.organicmaps.workspace;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class WorkspaceCoreTest
{
  private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3);
  private static final UUID OBJECT = new UUID(1, 1);
  private static byte[] text(String s) { return s.getBytes(StandardCharsets.UTF_8); }
  private static WorkspaceHistory history(WorkspaceRevision... r)
  {
    return new WorkspaceHistory(OBJECT, "note", Arrays.asList(r));
  }

  @Test public void allThreeRemovalScopesAndTwoSyncActions()
  {
    ResourceScope global = ResourceScope.all();
    assertTrue(global.wants(A));
    assertTrue(global.wants(C));
    ResourceScope exceptA = global.removeHere(A);
    assertFalse(exceptA.wants(A));
    assertTrue(exceptA.wants(B));
    assertTrue(exceptA.wants(C));
    assertEquals(global, exceptA.synchronizeHere(A));
    ResourceScope selected = global.retainOnly(Set.of(A, B));
    assertTrue(selected.wants(A));
    assertFalse(selected.wants(C));
    assertEquals(ResourceScope.only(Set.of(B)), selected.removeHere(A));
    assertEquals(global, selected.synchronizeAll());
    assertTrue(ResourceScope.removed().isRemoved());
    assertFalse(ResourceScope.removed().wants(C));
    assertEquals(ResourceScope.removed(), global.retainOnly(Set.of()));
  }

  @Test public void concurrentDeviceAdditionsConvergeWithoutPromotion()
  {
    ResourceScope base = ResourceScope.only(Set.of(A));
    ResourceScope merged = ResourceScope.mergeDeviceAdditions(base,
        List.of(base.synchronizeHere(B), base.synchronizeHere(C)));
    assertEquals(ResourceScope.only(Set.of(A, B, C)), merged);
    assertFalse(merged.isGlobal());
    ResourceScope excluded = ResourceScope.all().removeHere(A).removeHere(B);
    assertEquals(ResourceScope.all(), ResourceScope.mergeDeviceAdditions(excluded,
        List.of(excluded.synchronizeHere(A), excluded.synchronizeHere(B))));
    try { ResourceScope.mergeDeviceAdditions(base, List.of(base.removeHere(A))); fail(); }
    catch (IllegalArgumentException expected) {}
    try { ResourceScope.mergeDeviceAdditions(base, List.of(ResourceScope.all())); fail(); }
    catch (IllegalArgumentException expected) {}
  }

  @Test public void editEditAndEditDeleteConflictsRequireExplicitResolution()
  {
    WorkspaceRevision root = history().edit(A, false, text("initial"));
    WorkspaceRevision a = history(root).edit(A, false, text("A edit"));
    WorkspaceRevision b = history(root).edit(B, false, text("B edit"));
    WorkspaceHistory fork = history(b, root, a, a);
    assertEquals(WorkspaceHistory.State.CONFLICT, fork.state());
    assertEquals(Set.of(a.id(), b.id()), fork.headIds());
    try { fork.edit(A, false, text("lost")); fail(); }
    catch (IllegalStateException expected) {}
    try { fork.resolve(A, Set.of(a.id()), false, text("lost")); fail(); }
    catch (IllegalStateException expected) {}
    WorkspaceRevision resolution = fork.resolve(A, fork.headIds(), false, text("manual merge"));
    assertEquals(WorkspaceHistory.State.LIVE, history(root, b, resolution, a).state());
    assertEquals(OBJECT, resolution.objectId());
    WorkspaceRevision deleted = history(root).edit(B, true, new byte[0]);
    assertEquals(WorkspaceHistory.State.DELETED, history(root, deleted).state());
    assertEquals(WorkspaceHistory.State.CONFLICT, history(root, a, deleted).state());
  }

  @Test public void incompleteHistoryCannotApplyDeletionOrEdit()
  {
    WorkspaceRevision root = history().edit(A, false, text("initial"));
    WorkspaceRevision deleted = history(root).edit(B, true, new byte[0]);
    WorkspaceHistory partial = history(deleted);
    assertEquals(WorkspaceHistory.State.INCOMPLETE, partial.state());
    assertEquals(Set.of(root.id()), partial.missingParents());
    try { partial.edit(A, false, text("unsafe")); fail(); }
    catch (IllegalStateException expected) {}
    try { partial.resolve(A, partial.headIds(), true, new byte[0]); fail(); }
    catch (IllegalStateException expected) {}
    assertEquals(WorkspaceHistory.State.DELETED, history(deleted, root).state());
  }

  @Test public void immutableEnvelopeRejectsCorruptPartialAndWrongIdentity() throws Exception
  {
    byte[] original = text("Заметка");
    WorkspaceRevision root = history().edit(A, false, original);
    original[0] = 0;
    byte[] copy = root.payload();
    copy[0] = 0;
    assertArrayEquals(text("Заметка"), root.payload());
    assertEquals(root.id(), WorkspaceRevision.decode(root.id(), root.encode()).id());
    byte[] damaged = root.encode();
    damaged[damaged.length - 1] ^= 1;
    try { WorkspaceRevision.decode(root.id(), damaged); fail(); }
    catch (IOException expected) {}
    try { WorkspaceRevision.decode(root.id(), Arrays.copyOf(damaged, 10)); fail(); }
    catch (IOException expected) {}
    try { WorkspaceRevision.decode("0".repeat(64), root.encode()); fail(); }
    catch (IOException expected) {}
    try { new WorkspaceHistory(C, "note", List.of(root)); fail(); }
    catch (IllegalArgumentException expected) {}
  }

  @Test public void privateStoreIdempotentAndDoesNotOverwriteCorruption() throws Exception
  {
    File directory = Files.createTempDirectory("es-workspace-test").toFile();
    try
    {
      RevisionStore store = new PrivateRevisionStore(directory);
      WorkspaceRevision root = history().edit(A, false, text("data"));
      assertTrue(store.listIds().isEmpty());
      store.publish(root);
      store.publish(root);
      assertEquals(List.of(root.id()), store.listIds());
      assertArrayEquals(root.payload(), store.read(root.id()).payload());
      File partial = new File(directory, "sync.tmp");
      Files.write(partial.toPath(), new byte[] {1});
      assertEquals(List.of(root.id()), store.listIds());
      File corrupted = new File(directory, root.id() + ".esr");
      Files.write(corrupted.toPath(), new byte[] {2});
      try { store.publish(root); fail(); }
      catch (IOException expected) {}
      assertArrayEquals(new byte[] {2}, Files.readAllBytes(corrupted.toPath()));
      try { store.read("../outside"); fail(); }
      catch (IOException expected) {}
    }
    finally
    {
      for (File file : directory.listFiles()) Files.deleteIfExists(file.toPath());
      Files.deleteIfExists(directory.toPath());
    }
  }
}
