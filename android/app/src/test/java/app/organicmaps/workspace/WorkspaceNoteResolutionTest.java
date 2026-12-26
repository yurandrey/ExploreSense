package app.organicmaps.workspace;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class WorkspaceNoteResolutionTest
{
  private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), N = new UUID(0, 3);
  private static WorkspaceNote note(String text) { return new WorkspaceNote(N, "Trip", "Title", text); }
  private static final class Memory implements RevisionStore
  {
    final Map<String, WorkspaceRevision> records = new HashMap<>();
    public void publish(WorkspaceRevision revision) { records.putIfAbsent(revision.id(), revision); }
    public WorkspaceRevision read(String id) throws IOException
    {
      WorkspaceRevision value = records.get(id);
      if (value == null) throw new IOException("Missing revision");
      return value;
    }
    public List<String> listIds() { return new ArrayList<>(records.keySet()); }
  }
  private static WorkspaceReplica replica() { return new WorkspaceReplica(new Memory(), new Memory()); }
  private static WorkspaceRevision root(WorkspaceReplica replica, String text) throws IOException
  {
    var root = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(), false, note(text).encode());
    replica.publish(root);
    return root;
  }
  private static void publish(WorkspaceReplica replica, WorkspaceNoteResolution.Plan plan) throws IOException
  {
    for (var revision : plan.publications) replica.publish(revision);
  }

  @Test public void choosingRemotePreservesPreviouslyUnpublishedLocalVersion() throws Exception
  {
    var replica = replica();
    var root = root(replica, "remote");
    var local = List.of(note("local"));
    var review = WorkspaceNoteSync.prepare(replica.refresh(), A, local, Map.of());
    var plan = WorkspaceNoteResolution.prepare(replica.refresh(), A, local, Map.of(), review.reviewId,
        note("remote"), false);
    assertEquals(2, plan.publications.size());
    assertEquals(N, plan.imports.get(0).id);
    assertEquals("local", WorkspaceNote.decode(plan.publications.get(0)).text);
    assertEquals(Set.of(root.id(), plan.publications.get(0).id()), plan.publications.get(1).parents());
    publish(replica, plan);
    assertTrue(WorkspaceNoteResolution.verified(replica.refresh(), plan));
    assertEquals(3, replica.refresh().revisionsFor(N, WorkspaceNote.KIND).size());
    assertEquals(0L, WorkspaceNoteSync.prepare(replica.refresh(), A, plan.imports, plan.acknowledged).conflicts());
  }

  @Test public void keepAllDeduplicatesAndPreservesPrimaryId() throws Exception
  {
    var replica = replica();
    root(replica, "remote");
    var local = List.of(note("local"));
    var review = WorkspaceNoteSync.prepare(replica.refresh(), A, local, Map.of());
    var plan = WorkspaceNoteResolution.prepare(replica.refresh(), A, local, Map.of(), review.reviewId,
        note("local"), true);
    assertEquals(2, plan.imports.size());
    assertNotEquals(N, plan.imports.get(0).id);
    assertEquals("remote", plan.imports.get(0).text);
    assertEquals(N, plan.imports.get(1).id);
    assertEquals("local", plan.imports.get(1).text);
    var same = WorkspaceNoteResolution.prepare(replica.refresh(), A, local, Map.of(), review.reviewId,
        note("local"), true);
    assertEquals(plan.imports.get(0).id, same.imports.get(0).id);
    publish(replica, plan);
    assertTrue(WorkspaceNoteResolution.verified(replica.refresh(), plan));
    assertEquals(0L, WorkspaceNoteSync.prepare(replica.refresh(), A, plan.imports, plan.acknowledged).conflicts());
  }

  @Test public void staleReviewAndConcurrentResolutionAreRejected() throws Exception
  {
    var replica = replica();
    var root = root(replica, "remote");
    var local = List.of(note("local"));
    var review = WorkspaceNoteSync.prepare(replica.refresh(), A, local, Map.of());
    try
    {
      WorkspaceNoteResolution.prepare(replica.refresh(), A, List.of(note("changed")), Map.of(),
          review.reviewId, note("local"), false);
      fail();
    }
    catch (IOException expected) {}
    var plan = WorkspaceNoteResolution.prepare(replica.refresh(), A, local, Map.of(), review.reviewId,
        note("combined"), false);
    publish(replica, plan);
    replica.publish(new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(root.id()), false, note("new").encode()));
    assertFalse(WorkspaceNoteResolution.verified(replica.refresh(), plan));
  }

  @Test public void reviewedResolutionConvergesOnOtherDeviceButPreservesNewEdits() throws Exception
  {
    var replica = replica();
    var root = root(replica, "base");
    var left = new WorkspaceRevision(N, A, WorkspaceNote.KIND, Set.of(root.id()), false, note("left").encode());
    var right = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(root.id()), false, note("right").encode());
    replica.publish(left);
    replica.publish(right);
    var baseline = Map.of(N, root.id());
    var local = List.of(note("left"));
    var review = WorkspaceNoteSync.prepare(replica.refresh(), A, local, baseline);
    var resolution = WorkspaceNoteResolution.prepare(replica.refresh(), A, local, baseline, review.reviewId,
        note("combined"), false);
    publish(replica, resolution);
    var other = WorkspaceNoteSync.prepare(replica.refresh(), B, List.of(note("right")), baseline);
    assertEquals(0L, other.conflicts());
    assertEquals("combined", other.imports.get(0).text);
    var newer = WorkspaceNoteSync.prepare(replica.refresh(), B, List.of(note("new edit")), baseline);
    assertEquals(1L, newer.conflicts());
    assertTrue(newer.imports.isEmpty());
  }

  @Test public void explicitDeletionPreservesUnpublishedLocalNoteBeforeRemoval() throws Exception
  {
    var replica = replica();
    var root = root(replica, "remote");
    var local = List.of(note("local"));
    var review = WorkspaceNoteSync.prepare(replica.refresh(), A, local, Map.of());
    var plan = WorkspaceNoteResolution.prepareDeletion(replica.refresh(), A, local, Map.of(),
        review.reviewId, N, Map.of());
    assertEquals(2, plan.publications.size());
    var preserved = plan.publications.get(0);
    assertEquals("local", WorkspaceNote.decode(preserved).text);
    assertEquals(Set.of(root.id(), preserved.id()), plan.tombstone.parents());
    assertTrue(plan.tombstone.deleted());
    assertEquals(preserved.id(), plan.acknowledged.get(N));
    for (var revision : plan.publications) replica.publish(revision);
    assertTrue(WorkspaceNoteResolution.verifiedDeletion(replica.refresh(), plan));
    var incoming = WorkspaceNoteSync.prepare(replica.refresh(), A, local, plan.acknowledged);
    assertNotNull(incoming.firstRemoval());
    assertEquals(plan.acknowledged, incoming.acknowledged);
    var completed = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(), incoming.acknowledged);
    assertEquals(plan.tombstone.id(), completed.acknowledged.get(N));
    assertNull(completed.firstRemoval());
    assertEquals(3, replica.refresh().revisionsFor(N, WorkspaceNote.KIND).size());
  }

  @Test public void deletionResolutionCoversReviewedBranchesButNotSubsequentEdits() throws Exception
  {
    var replica = replica();
    var root = root(replica, "base");
    var left = new WorkspaceRevision(N, A, WorkspaceNote.KIND, Set.of(root.id()), false, note("left").encode());
    var right = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(root.id()), false, note("right").encode());
    replica.publish(left);
    replica.publish(right);
    var baseline = Map.of(N, root.id());
    var local = List.of(note("left"));
    var review = WorkspaceNoteSync.prepare(replica.refresh(), A, local, baseline);
    var plan = WorkspaceNoteResolution.prepareDeletion(replica.refresh(), A, local, baseline,
        review.reviewId, N, Map.of());
    assertEquals(1, plan.publications.size());
    assertEquals(Set.of(left.id(), right.id()), plan.tombstone.parents());
    replica.publish(plan.tombstone);
    var other = WorkspaceNoteSync.prepare(replica.refresh(), B, List.of(note("right")), baseline);
    assertNotNull(other.firstRemoval());
    assertEquals(baseline, other.acknowledged);
    var newer = WorkspaceNoteSync.prepare(replica.refresh(), B, List.of(note("new edit")), baseline);
    assertEquals(1L, newer.conflicts());
    assertNull(newer.firstRemoval());
    replica.publish(new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(right.id()), false, note("fork").encode()));
    assertFalse(WorkspaceNoteResolution.verifiedDeletion(replica.refresh(), plan));
  }

  @Test public void missingLocalDeletionReviewMustMatchAndAcknowledgesOnlyPublishedTombstone() throws Exception
  {
    var replica = replica();
    var root = root(replica, "base");
    var baseline = Map.of(N, root.id());
    var review = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(), baseline);
    assertEquals(1L, review.conflicts());
    var plan = WorkspaceNoteResolution.prepareDeletion(replica.refresh(), A, List.of(), baseline,
        review.reviewId, N, Map.of());
    assertEquals(1, plan.publications.size());
    assertEquals(plan.tombstone.id(), plan.acknowledged.get(N));
    assertFalse(WorkspaceNoteResolution.verifiedDeletion(replica.refresh(), plan));
    try
    {
      WorkspaceNoteResolution.prepareDeletion(replica.refresh(), A, List.of(note("new")), baseline,
          review.reviewId, N, Map.of());
      fail();
    }
    catch (IOException expected) {}
    var changed = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(root.id()), false, note("changed").encode());
    replica.publish(changed);
    try
    {
      WorkspaceNoteResolution.prepareDeletion(replica.refresh(), A, List.of(), baseline,
          review.reviewId, N, Map.of());
      fail();
    }
    catch (IOException expected) {}
  }

}
