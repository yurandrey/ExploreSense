package app.organicmaps.workspace;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Process-local native ownership token, bound to workspace, device and exact
 * active binding epoch and authorizing revision. No clock or remote report authority. */
public final class WorkspaceMapOwnership
{
  private WorkspaceMapOwnership() {}

  public static String token(UUID workspace, UUID device, UUID epoch, String head)
  {
    if (workspace == null || device == null || epoch == null || !WorkspaceRevision.validHash(head))
      throw new IllegalArgumentException("Invalid ownership token");
    return workspace + "/" + device + "/" + epoch + "/" + head;
  }

  public static String head(UUID workspace, UUID device, UUID epoch, String token)
  {
    if (workspace == null || device == null || epoch == null) return null;
    String prefix = workspace + "/" + device + "/" + epoch + "/";
    if (token == null || !token.startsWith(prefix)) return null;
    String head = token.substring(prefix.length());
    return WorkspaceRevision.validHash(head) ? head : null;
  }

  /** Strict causal successor, never merely a newer timestamp or current head. */
  public static boolean descendsFrom(Collection<WorkspaceRevision> revisions, String descendant, String ancestor)
  {
    if (!WorkspaceRevision.validHash(descendant) || !WorkspaceRevision.validHash(ancestor) ||
        descendant.equals(ancestor)) return false;
    Map<String, WorkspaceRevision> records = new HashMap<>();
    for (WorkspaceRevision r : revisions) records.put(r.id(), r);
    WorkspaceRevision root = records.get(descendant), previous = records.get(ancestor);
    if (root == null || previous == null || !root.objectId().equals(previous.objectId()) ||
        !root.kind().equals(previous.kind())) return false;
    ArrayDeque<String> remaining = new ArrayDeque<>(root.parents());
    Set<String> seen = new HashSet<>();
    while (!remaining.isEmpty())
    {
      String id = remaining.removeFirst();
      if (!seen.add(id)) continue;
      WorkspaceRevision record = records.get(id);
      if (record == null || !root.objectId().equals(record.objectId()) || !root.kind().equals(record.kind()))
        return false;
      if (id.equals(ancestor)) return true;
      remaining.addAll(record.parents());
    }
    return false;
  }
}
