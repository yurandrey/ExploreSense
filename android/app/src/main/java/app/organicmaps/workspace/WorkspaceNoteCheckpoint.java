package app.organicmaps.workspace;

import android.content.Context;
import android.util.AtomicFile;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;

/** Private per-workspace/device note checkpoints. A reconnect to the same
 * workspace retains its baseline; selection identity is verified separately. */
final class WorkspaceNoteCheckpoint
{
  private final File path;

  WorkspaceNoteCheckpoint(Context context, UUID workspace, UUID device)
  {
    this(new File(new File(new File(context.getNoBackupFilesDir(), "exploresense-note-sync"),
        workspace.toString()), device + ".baseline"));
  }

  WorkspaceNoteCheckpoint(File path)
  {
    this.path = path;
  }

  Map<UUID, String> read() throws IOException
  {
    try (DataInputStream in = new DataInputStream(new AtomicFile(path).openRead()))
    {
      return WorkspaceNoteBaseline.read(in);
    }
    catch (FileNotFoundException ex)
    {
      if (path.exists() || new File(path + ".bak").exists() || new File(path + ".new").exists())
        throw ex;
      return java.util.Collections.emptyMap();
    }
  }

  void write(Map<UUID, String> expected, Map<UUID, String> next) throws IOException
  {
    if (!read().equals(expected)) throw new IOException("Note baseline changed");
    if (expected.equals(next)) return;
    File directory = path.getParentFile();
    if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
      throw new IOException("Cannot create note baseline directory");
    AtomicFile file = new AtomicFile(path);
    FileOutputStream stream = file.startWrite();
    try
    {
      DataOutputStream out = new DataOutputStream(stream);
      WorkspaceNoteBaseline.write(out, next);
      out.flush();
      file.finishWrite(stream);
    }
    catch (IOException | RuntimeException ex)
    {
      file.failWrite(stream);
      throw ex;
    }
    if (!read().equals(next)) throw new IOException("Note baseline write not verified");
  }
}
