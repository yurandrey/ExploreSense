package app.organicmaps.workspace;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, application = android.app.Application.class, sdk = 28)
public class WorkspaceMarkdownCheckpointTest
{
  @Rule public TemporaryFolder folder = new TemporaryFolder();
  private static final UUID A = new UUID(0, 1), N = new UUID(0, 2);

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

  private static WorkspaceMarkdownInventory files(WorkspaceNote note) throws IOException
  {
    return new WorkspaceMarkdownInventory(List.of(new WorkspaceMarkdownInventory.FileEntry(
        note.folder, WorkspaceMarkdownFile.filename(note), note.text.getBytes(StandardCharsets.UTF_8))));
  }

  @Test public void persistedCheckpointRequiresExactFileAndRejectsStaleExpectedMap() throws Exception
  {
    File path = new File(folder.newFolder(), "vault.baseline");
    WorkspaceMarkdownCheckpoint checkpoint = new WorkspaceMarkdownCheckpoint(path);
    WorkspaceNote note = new WorkspaceNote(N, "Trip", "Title", "body");
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var root = new WorkspaceRevision(N, A, WorkspaceNote.KIND, Set.of(), false, note.encode());
    replica.publish(root);
    var baseline = Map.of(N, root.id());
    assertTrue(checkpoint.read().isEmpty());
    try
    {
      checkpoint.acknowledge(Map.of(), baseline, new WorkspaceMarkdownInventory(List.of()), replica.refresh());
      fail();
    }
    catch (IOException expected) {}
    assertTrue(checkpoint.read().isEmpty());
    assertEquals(baseline, checkpoint.acknowledge(Map.of(), baseline, files(note), replica.refresh()));
    assertEquals(baseline, new WorkspaceMarkdownCheckpoint(path).read());
    try { checkpoint.acknowledge(Map.of(), baseline, files(note), replica.refresh()); fail(); }
    catch (IOException expected) {}
    assertEquals(baseline, checkpoint.read());
    var newer = new WorkspaceNote(N, "Trip", "Title", "new body");
    var edit = new WorkspaceRevision(N, A, WorkspaceNote.KIND, Set.of(root.id()), false, newer.encode());
    replica.publish(edit);
    var next = Map.of(N, edit.id());
    try { checkpoint.acknowledge(baseline, next, files(note), replica.refresh()); fail(); }
    catch (IOException expected) {}
    assertEquals(baseline, checkpoint.read());
    assertEquals(next, checkpoint.acknowledge(baseline, next, files(newer), replica.refresh()));
    assertEquals(next, new WorkspaceMarkdownCheckpoint(path).read());
  }

  @Test public void noteAndMarkdownCheckpointsAreIndependentPerWorkspaceAndDevice() throws Exception
  {
    android.content.Context context = org.robolectric.RuntimeEnvironment.getApplication();
    UUID workspace = UUID.randomUUID(), device = UUID.randomUUID();
    WorkspaceNoteCheckpoint notes = new WorkspaceNoteCheckpoint(context, workspace, device);
    WorkspaceMarkdownCheckpoint markdown = new WorkspaceMarkdownCheckpoint(context, workspace, device);
    WorkspaceNote note = new WorkspaceNote(N, "", "", "body");
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var root = new WorkspaceRevision(N, A, WorkspaceNote.KIND, Set.of(), false, note.encode());
    replica.publish(root);
    var baseline = Map.of(N, root.id());
    notes.write(Map.of(), baseline);
    assertTrue(markdown.read().isEmpty());
    markdown.acknowledge(Map.of(), baseline, files(note), replica.refresh());
    notes.write(baseline, Map.of());
    assertEquals(baseline, markdown.read());
    assertTrue(new WorkspaceMarkdownCheckpoint(context, UUID.randomUUID(), device).read().isEmpty());
    assertTrue(new WorkspaceMarkdownCheckpoint(context, workspace, UUID.randomUUID()).read().isEmpty());
  }
}
