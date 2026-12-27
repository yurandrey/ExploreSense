package app.organicmaps.workspace;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** App-private backend. Do not use this for a SAF URI or a shared directory
 * with external writers; shared storage needs its own publication protocol. */
public final class PrivateRevisionStore implements RevisionStore
{
  private static final String SUFFIX = ".esr";
  private static final Object LOCK = new Object();
  private final File directory;
  private final StageWriter writer;

  @FunctionalInterface interface StageWriter
  {
    void write(FileOutputStream out, byte[] bytes) throws IOException;
  }

  public PrivateRevisionStore(File directory) { this(directory, FileOutputStream::write); }

  // Package-local fault injection for the same publication path used on device.
  PrivateRevisionStore(File directory, StageWriter writer)
  {
    this.directory = directory;
    this.writer = java.util.Objects.requireNonNull(writer);
  }

  private File target(String id) throws IOException
  {
    if (!WorkspaceRevision.validHash(id)) throw new IOException("Invalid revision ID");
    return new File(directory, id + SUFFIX);
  }

  @Override public WorkspaceRevision read(String id) throws IOException
  {
    return readFile(target(id), id);
  }

  private static WorkspaceRevision readFile(File file, String id) throws IOException
  {
    if (!file.isFile()) throw new IOException("Revision is not a regular file");
    try (FileInputStream in = new FileInputStream(file))
    {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int count;
      while ((count = in.read(buffer)) != -1)
      {
        if (count > WorkspaceRevision.MAX_ENCODED - bytes.size()) throw new IOException("Revision size limit");
        bytes.write(buffer, 0, count);
      }
      return WorkspaceRevision.decode(id, bytes.toByteArray());
    }
  }

  @Override public void publish(WorkspaceRevision revision) throws IOException
  {
    synchronized (LOCK)
    {
      if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
        throw new IOException("Cannot create revision directory");
      File file = target(revision.id());
      if (file.exists())
      {
        read(revision.id()); // Existing damaged file must never be silently replaced.
        return;
      }
      File stage = File.createTempFile("revision-", ".tmp", directory);
      try
      {
        try (FileOutputStream out = new FileOutputStream(stage))
        {
          writer.write(out, revision.encode());
          out.getFD().sync();
        }
        // A short write or damaged staging file must not become canonical.
        readFile(stage, revision.id());
        if (file.exists())
        {
          read(revision.id());
          return;
        }
        if (!stage.renameTo(file)) throw new IOException("Cannot publish revision");
        read(revision.id());
      }
      finally
      {
        if (stage.exists()) stage.delete();
      }
    }
  }

  @Override public List<String> listIds() throws IOException
  {
    if (!directory.exists()) return Collections.emptyList();
    String[] entries = directory.list();
    if (entries == null) throw new IOException("Cannot list revisions");
    List<String> ids = new ArrayList<>();
    for (String entry : entries)
    {
      if (!entry.endsWith(SUFFIX)) continue;
      String id = entry.substring(0, entry.length() - SUFFIX.length());
      if (!WorkspaceRevision.validHash(id)) throw new IOException("Invalid revision filename");
      if (ids.size() >= 10000) throw new IOException("Revision count limit");
      ids.add(id);
    }
    Collections.sort(ids);
    return Collections.unmodifiableList(ids);
  }
}
