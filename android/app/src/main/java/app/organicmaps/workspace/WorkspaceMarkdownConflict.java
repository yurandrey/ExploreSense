package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Explicitly preserve divergent editable Markdown as an immutable note
 * branch. Does not resolve the conflict, modify a file or acknowledge it. */
public final class WorkspaceMarkdownConflict
{
  private WorkspaceMarkdownConflict() {}

  public static final class Plan
  {
    public final String reviewId, base, path, hash;
    public final List<WorkspaceRevision> publications;
    public final Set<String> initialHeads, finalHeads;
    public final WorkspaceNote external;

    private Plan(String reviewId, String base, WorkspaceMarkdownInventory.FileEntry file,
        List<WorkspaceRevision> publications, Set<String> initialHeads, Set<String> finalHeads)
    {
      this.reviewId = reviewId;
      this.base = base;
      path = file.path();
      hash = file.hash;
      external = file.note;
      this.publications = List.copyOf(publications);
      this.initialHeads = Set.copyOf(initialHeads);
      this.finalHeads = Set.copyOf(finalHeads);
    }
  }

  /** Preserve a conflict against shared history, or preserve both branches
   * when the only competing edit is an unpublished saved local note.
   * A missing local note alone is not authority to restore or delete it. */
  public static Plan prepare(WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory files,
      Map<UUID, String> projected, Map<UUID, String> localBaseline, List<WorkspaceNote> local,
      UUID author, UUID target) throws IOException
  {
    if (!snapshot.sharedComplete() || author == null || target == null || local.size() > 10000)
      throw new IOException("Invalid Markdown conflict review");
    String base = projected.get(target);
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, target, base);
    WorkspaceMarkdownInventory.Review review = null;
    for (var item : files.review(snapshot, projected))
      if (item.id.equals(target)) review = item;
    if (review == null || review.files.size() != 1 ||
        (review.action != WorkspaceMarkdownInventory.Action.CONFLICT &&
         review.action != WorkspaceMarkdownInventory.Action.EXTERNAL_CHANGE))
      throw new IOException("No eligible external Markdown conflict");
    var file = review.files.get(0);
    List<WorkspaceRevision> history = snapshot.revisionsFor(target, WorkspaceNote.KIND);
    WorkspaceRevision original = null;
    for (var revision : history)
      if (revision.id().equals(base) && !revision.deleted()) original = revision;
    if (original == null) throw new IOException("Missing Markdown conflict base");
    byte[] external = file.note.encode();
    if (Arrays.equals(original.payload(), external))
      throw new IOException("Markdown file has no independent change");
    var current = snapshot.history(target, WorkspaceNote.KIND);
    if (current.state() == WorkspaceHistory.State.EMPTY || current.state() == WorkspaceHistory.State.INCOMPLETE)
      throw new IOException("Incomplete Markdown conflict history");
    Set<String> heads = current.headIds();
    for (var head : current.heads())
      if (!head.deleted() && Arrays.equals(head.payload(), external))
        throw new IOException("External version already preserved as a current head");

    WorkspaceNote saved = null;
    for (var note : local)
      if (note.id.equals(target))
      {
        if (saved != null) throw new IOException("Duplicate local note");
        saved = note;
      }
    byte[] localBytes = saved == null ? null : saved.encode();
    String localHead = localBaseline.get(target);
    if (localBaseline.containsKey(target) && !WorkspaceRevision.validHash(localHead))
      throw new IOException("Invalid local note baseline");
    if (localHead != null && history.stream().noneMatch(r -> r.id().equals(localHead)))
      throw new IOException("Missing local note baseline");

    List<WorkspaceRevision> publications = new ArrayList<>();
    if (heads.equals(Set.of(base)))
    {
      // Publishing the external version alone would make it the sole head.
      // First preserve the independently edited saved note as a sibling.
      if (!base.equals(localHead) || localBytes == null ||
          Arrays.equals(localBytes, original.payload()) || Arrays.equals(localBytes, external))
        throw new IOException("No independent saved local edit to preserve");
      publications.add(new WorkspaceRevision(target, author, WorkspaceNote.KIND,
          Set.of(base), false, localBytes));
    }
    publications.add(new WorkspaceRevision(target, author, WorkspaceNote.KIND,
        Set.of(base), false, external));

    Set<String> finalHeads = new TreeSet<>(heads);
    finalHeads.remove(base);
    for (var publication : publications)
    {
      for (var revision : history)
        if (revision.id().equals(publication.id()))
          throw new IOException("Proposed conflict branch already in history");
      finalHeads.add(publication.id());
    }
    if (finalHeads.size() < 2) throw new IOException("External preservation would resolve conflict");
    snapshot.requireCapacity(publications);
    // Path is independently hashed: filenames can contain punctuation.
    String reviewId = WorkspaceRevision.sha256((author + "\n" + target + "\n" + base + "\n" +
        String.join(",", heads) + "\n" +
        WorkspaceRevision.sha256(file.path().getBytes(StandardCharsets.UTF_8)) + "\n" + file.hash + "\n" +
        (localHead == null ? "-" : localHead) + "\n" +
        (localBytes == null ? "-" : WorkspaceRevision.sha256(localBytes)))
        .getBytes(StandardCharsets.UTF_8));
    return new Plan(reviewId, base, file, publications, heads, finalHeads);
  }

  /** Verify the exact expected intermediate or final shared head set.
   * Never treat an extra concurrently published branch as resolved. */
  public static void verifyProgress(WorkspaceReplica.Snapshot snapshot, Plan plan, int count)
      throws IOException
  {
    if (!snapshot.sharedComplete() || count < 0 || count > plan.publications.size())
      throw new IOException("Incomplete Markdown conflict publication");
    Set<String> expected = new TreeSet<>(plan.initialHeads);
    if (count > 0) expected.remove(plan.base);
    for (int i = 0; i < count; i++) expected.add(plan.publications.get(i).id());
    if (!snapshot.history(plan.external.id, WorkspaceNote.KIND).headIds().equals(expected))
      throw new IOException("Markdown conflict heads changed");
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, plan.external.id, plan.base);
  }
}
