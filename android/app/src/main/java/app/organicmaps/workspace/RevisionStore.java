package app.organicmaps.workspace;

import java.io.IOException;
import java.util.List;

/** Backend contract for immutable metadata records, not arbitrary path access.
 * Shared SAF implementation must verify writes and never replace an existing ID.
 * Missing parents, incomplete sync and corrupted files are not successful reads. */
public interface RevisionStore
{
  void publish(WorkspaceRevision revision) throws IOException;
  WorkspaceRevision read(String id) throws IOException;
  List<String> listIds() throws IOException;
}
