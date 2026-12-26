package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Initial publication only. Never interprets absence as deletion, never
 * replaces existing remote notes or revives tombstones. Divergence is retained
 * in both stores until the interactive conflict adapter is available. */
public final class WorkspaceNoteSeed
{
  private WorkspaceNoteSeed() {}

  public static final class Plan
  {
    public final int identical, divergent;
    public final List<WorkspaceRevision> additions;
    public final String reviewId;

    private Plan(int identical, int divergent, List<WorkspaceRevision> additions, String reviewId)
    {
      this.identical = identical;
      this.divergent = divergent;
      this.additions = Collections.unmodifiableList(new ArrayList<>(additions));
      this.reviewId = reviewId;
    }
  }

  public static Plan prepare(WorkspaceReplica.Snapshot snapshot, UUID author, List<WorkspaceNote> notes)
      throws IOException
  {
    if (!snapshot.sharedComplete() || author == null || notes.size() > 10000)
      throw new IOException("Incomplete note inventory");
    Map<UUID, WorkspaceNote> sorted = new TreeMap<>();
    for (WorkspaceNote note : notes)
      if (sorted.put(note.id, note) != null) throw new IOException("Duplicate note UUID");
    List<WorkspaceRevision> additions = new ArrayList<>();
    int identical = 0, divergent = 0;
    StringBuilder review = new StringBuilder(author.toString()).append('\n');
    try
    {
      for (WorkspaceNote note : sorted.values())
      {
        byte[] content = note.encode();
        WorkspaceHistory history = snapshot.history(note.id, WorkspaceNote.KIND);
        review.append(note.id).append(':').append(WorkspaceRevision.sha256(content)).append(':')
            .append(history.state()).append(':');
        for (String head : history.headIds()) review.append(head).append(',');
        review.append('\n');
        for (WorkspaceRevision revision : snapshot.revisionsFor(note.id, WorkspaceNote.KIND))
          if (!revision.deleted()) WorkspaceNote.decode(revision);
        if (history.state() == WorkspaceHistory.State.EMPTY)
          additions.add(history.edit(author, false, content));
        else if (history.state() == WorkspaceHistory.State.LIVE &&
            Arrays.equals(history.heads().get(0).payload(), content))
          identical++;
        else
          divergent++;
      }
    }
    catch (IllegalArgumentException ex) { throw new IOException("Note identity conflicts with another object type", ex); }
    snapshot.requireCapacity(additions);
    return new Plan(identical, divergent, additions,
        WorkspaceRevision.sha256(review.toString().getBytes(StandardCharsets.UTF_8)));
  }

  public static boolean published(WorkspaceReplica.Snapshot snapshot, Plan plan)
  {
    if (!snapshot.sharedComplete()) return false;
    for (WorkspaceRevision addition : plan.additions)
    {
      WorkspaceHistory history = snapshot.history(addition.objectId(), WorkspaceNote.KIND);
      if (history.state() != WorkspaceHistory.State.LIVE ||
          !history.headIds().equals(Collections.singleton(addition.id()))) return false;
    }
    return true;
  }
}
