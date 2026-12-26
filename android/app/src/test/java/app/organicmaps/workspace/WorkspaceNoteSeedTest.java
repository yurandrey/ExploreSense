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

public class WorkspaceNoteSeedTest
{
  private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), N = new UUID(0, 3), M = new UUID(0, 4);
  private static final WorkspaceNote NOTE = new WorkspaceNote(N, "Поход/День 1", "План", "# Заголовок\n- [ ] Вода\n[[Маршрут]]\n");
  private static final class Memory implements RevisionStore
  {
    final Map<String, WorkspaceRevision> records = new HashMap<>();
    public void publish(WorkspaceRevision revision) { records.putIfAbsent(revision.id(), revision); }
    public WorkspaceRevision read(String id) throws IOException
    {
      WorkspaceRevision revision = records.get(id);
      if (revision == null) throw new IOException("Missing revision");
      return revision;
    }
    public List<String> listIds() { return new ArrayList<>(records.keySet()); }
  }

  @Test public void initialPublicationRetainsUuidAndExactMarkdown() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var plan = WorkspaceNoteSeed.prepare(replica.refresh(), A, List.of(NOTE));
    assertEquals(1, plan.additions.size());
    var revision = plan.additions.get(0);
    assertEquals(N, revision.objectId());
    assertTrue(revision.parents().isEmpty());
    WorkspaceNote decoded = WorkspaceNote.decode(revision);
    assertEquals(NOTE.folder, decoded.folder);
    assertEquals(NOTE.title, decoded.title);
    assertEquals(NOTE.text, decoded.text);
    replica.publish(revision);
    assertTrue(WorkspaceNoteSeed.published(replica.refresh(), plan));
    var second = WorkspaceNoteSeed.prepare(replica.refresh(), A, List.of(NOTE));
    assertEquals(1, second.identical);
    assertTrue(second.additions.isEmpty());
  }

  @Test public void differingAndDeletedVersionsAreNotOverwritten() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var remote = new WorkspaceNote(N, "", "Other", "remote edit");
    var root = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(), false, remote.encode());
    replica.publish(root);
    var first = WorkspaceNoteSeed.prepare(replica.refresh(), A, List.of(NOTE));
    assertEquals(1, first.divergent);
    assertTrue(first.additions.isEmpty());
    var deleted = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(root.id()), true, new byte[0]);
    replica.publish(deleted);
    var second = WorkspaceNoteSeed.prepare(replica.refresh(), A, List.of(NOTE));
    assertEquals(1, second.divergent);
    assertTrue(second.additions.isEmpty());
    assertNotEquals(first.reviewId, second.reviewId);
  }

  @Test public void reviewChangesOnLocalEditOrRemoteConflict() throws Exception
  {
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var plan = WorkspaceNoteSeed.prepare(replica.refresh(), A, List.of(NOTE));
    var changed = new WorkspaceNote(N, NOTE.folder, NOTE.title, "changed");
    assertNotEquals(plan.reviewId, WorkspaceNoteSeed.prepare(replica.refresh(), A, List.of(changed)).reviewId);
    replica.publish(plan.additions.get(0));
    replica.publish(new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(), false, changed.encode()));
    assertFalse(WorkspaceNoteSeed.published(replica.refresh(), plan));
    assertEquals(1, WorkspaceNoteSeed.prepare(replica.refresh(), A, List.of(NOTE)).divergent);
    assertTrue(WorkspaceNoteSeed.prepare(replica.refresh(), A, List.of()).additions.isEmpty());
  }

  @Test public void rejectsInvalidPayloadAndDuplicateOrIncompleteInventory() throws Exception
  {
    try { new WorkspaceNote(N, "../outside", "", "text"); fail(); }
    catch (IllegalArgumentException expected) {}
    try { new WorkspaceNote(N, "", "", "\ud800"); fail(); }
    catch (IllegalArgumentException expected) {}
    try { WorkspaceNote.decode(new WorkspaceRevision(N, A, WorkspaceNote.KIND, Set.of(), false, new byte[5])); fail(); }
    catch (IOException expected) {}
    Memory known = new Memory(), shared = new Memory();
    WorkspaceReplica replica = new WorkspaceReplica(known, shared);
    try { WorkspaceNoteSeed.prepare(replica.refresh(), A, List.of(NOTE, NOTE)); fail(); }
    catch (IOException expected) {}
    var root = WorkspaceNoteSeed.prepare(replica.refresh(), A, List.of(NOTE)).additions.get(0);
    replica.publish(root);
    shared.records.clear();
    try { WorkspaceNoteSeed.prepare(replica.refresh(), A, List.of(new WorkspaceNote(M, "", "", "x"))); fail(); }
    catch (IOException expected) {}
  }
}
