package app.organicmaps.workspace;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Objects;
import java.util.UUID;

/** One-shot local removal claim, not a proof of successful deletion. An
 * interrupted or failed claim is deliberately not replayed. Private storage
 * only; retain claims across disconnects and never include them in backups. */
public final class RemovalLedger
{
  private final File directory;

  public RemovalLedger(File privateRoot, UUID workspace, UUID device)
  {
    Objects.requireNonNull(privateRoot);
    directory = new File(new File(new File(privateRoot, "exploresense-removals"),
        Objects.requireNonNull(workspace).toString()), Objects.requireNonNull(device).toString());
  }

  private File marker(UUID resource, String directive) throws IOException
  {
    if (resource == null || !WorkspaceRevision.validHash(directive))
      throw new IOException("Invalid removal claim");
    return new File(directory, resource + "-" + directive + ".claimed");
  }

  public boolean claimed(UUID resource, String directive) throws IOException
  {
    return marker(resource, directive).exists();
  }

  /** Claim before invoking native deletion. Never remove a claim after an
   * exception: the caller cannot know whether the side effect occurred. */
  public boolean claim(UUID resource, String directive) throws IOException
  {
    File file = marker(resource, directive);
    if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
      throw new IOException("Cannot create removal ledger");
    if (!file.createNewFile()) return false;
    try (FileOutputStream stream = new FileOutputStream(file))
    {
      stream.write(1);
      stream.getFD().sync();
    }
    return true;
  }
}
