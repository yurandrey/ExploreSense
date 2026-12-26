package app.organicmaps.workspace;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Publish an observed external edit as an immutable note revision.
 * Never writes a mutable Markdown document or changes the local catalog. */
public final class WorkspaceMarkdownEdit
{
  private WorkspaceMarkdownEdit() {}

  public static final class Plan
  {
    public final WorkspaceRevision publication;
    public final String base, path, hash;

    private Plan(WorkspaceRevision publication, String base, String path, String hash)
    {
      this.publication = publication;
      this.base = base;
      this.path = path;
      this.hash = hash;
    }
  }

  /** Requires both the vault and the device to acknowledge the same live
   * head. A different unsynchronized local edit must remain a conflict. */
  public static Plan prepare(WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory inventory,
      Map<UUID, String> projected, Map<UUID, String> localBaseline, List<WorkspaceNote> local,
      UUID author, UUID target, String reviewedHead, String reviewedPath, String reviewedHash)
      throws IOException
  {
    if (author == null || target == null || !WorkspaceRevision.validHash(reviewedHead) ||
        !WorkspaceRevision.validHash(reviewedHash) || reviewedPath == null || local.size() > 10000)
      throw new IOException("Invalid Markdown edit request");
    for (WorkspaceMarkdownInventory.Review review : inventory.review(snapshot, projected))
      if (review.id.equals(target) && review.action == WorkspaceMarkdownInventory.Action.EXTERNAL_CHANGE &&
          review.head != null && !review.head.deleted() && reviewedHead.equals(review.head.id()) &&
          review.files.size() == 1)
      {
        WorkspaceMarkdownInventory.FileEntry file = review.files.get(0);
        if (!reviewedPath.equals(file.path()) || !reviewedHash.equals(file.hash))
          throw new IOException("Markdown edit changed since review");
        if (!reviewedHead.equals(localBaseline.get(target)))
          throw new IOException("Local note baseline diverged");
        WorkspaceNote saved = null;
        for (WorkspaceNote note : local)
          if (note.id.equals(target))
          {
            if (saved != null) throw new IOException("Duplicate local note");
            saved = note;
          }
        byte[] edited = file.note.encode();
        if (saved == null || (!Arrays.equals(saved.encode(), review.head.payload()) &&
            !Arrays.equals(saved.encode(), edited)))
          throw new IOException("Independent local note change");
        WorkspaceRevision publication = new WorkspaceRevision(target, author, WorkspaceNote.KIND,
            Set.of(reviewedHead), false, edited);
        snapshot.requireCapacity(List.of(publication));
        return new Plan(publication, reviewedHead, reviewedPath, reviewedHash);
      }
    throw new IOException("Markdown edit no longer eligible");
  }

  /** Publication and file observation are independent; both must still
   * match before advancing only the projection checkpoint. */
  public static void verify(WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory inventory,
      Map<UUID, String> projected, Plan plan) throws IOException
  {
    UUID target = plan.publication.objectId();
    if (!plan.base.equals(projected.get(target)))
      throw new IOException("Markdown edit baseline changed");
    inventory.acknowledgeExact(snapshot, projected, Map.of(target, plan.publication.id()));
    for (WorkspaceMarkdownInventory.FileEntry file : inventory.files)
      if (file.note != null && target.equals(file.note.id) &&
          plan.path.equals(file.path()) && plan.hash.equals(file.hash))
        return;
    throw new IOException("Published Markdown file changed");
  }
}
