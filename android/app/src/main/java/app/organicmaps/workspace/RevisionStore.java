package app.organicmaps.workspace;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/** Backend contract for immutable metadata records, not arbitrary path access.
 * Shared SAF implementation must verify writes and never replace an existing ID.
 * Missing parents, incomplete sync and corrupted files are not successful reads. */
public interface RevisionStore
{
  void publish(WorkspaceRevision revision) throws IOException;
  WorkspaceRevision read(String id) throws IOException;
  List<String> listIds() throws IOException;

  interface Reader { void accept(WorkspaceRevision revision) throws IOException; }

  /** Read an explicitly captured listing. Backends may optimize the scan. */
  default void readListed(Set<String> ids, Reader reader) throws IOException
  {
    for (String id : ids)
    {
      WorkspaceRevision revision = read(id);
      if (!id.equals(revision.id())) throw new IOException("Revision identity mismatch");
      reader.accept(revision);
    }
  }
}
