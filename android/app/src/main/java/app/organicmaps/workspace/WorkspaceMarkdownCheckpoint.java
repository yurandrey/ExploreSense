package app.organicmaps.workspace;

import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;

/** Independent private checkpoint for exact editable-file projections.
 * Unlike the note checkpoint, this cannot be advanced by note import alone. */
final class WorkspaceMarkdownCheckpoint
{
  private static final Object LOCK = new Object();
  private final WorkspaceNoteCheckpoint storage;

  WorkspaceMarkdownCheckpoint(Context context, UUID workspace, UUID device)
  {
    this(new File(new File(new File(context.getNoBackupFilesDir(), "exploresense-markdown-sync"),
        workspace.toString()), device + ".baseline"));
  }

  WorkspaceMarkdownCheckpoint(File file)
  {
    storage = new WorkspaceNoteCheckpoint(file);
  }

  Map<UUID, String> read() throws IOException
  {
    synchronized (LOCK) { return storage.read(); }
  }

  /** Caller must supply a freshly verified vault inventory and complete
   * shared history under the active workspace binding. Retain the old
   * checkpoint if any requested file is ambiguous or not an exact match. */
  Map<UUID, String> acknowledge(Map<UUID, String> expected, Map<UUID, String> requested,
      WorkspaceMarkdownInventory inventory, WorkspaceReplica.Snapshot snapshot) throws IOException
  {
    synchronized (LOCK)
    {
      if (!storage.read().equals(expected)) throw new IOException("Markdown checkpoint changed");
      Map<UUID, String> next = inventory.acknowledgeExact(snapshot, expected, requested);
      storage.write(expected, next);
      return next;
    }
  }
}
