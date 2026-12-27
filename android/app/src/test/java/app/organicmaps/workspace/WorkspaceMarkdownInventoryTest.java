package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class WorkspaceMarkdownInventoryTest
{
  private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), N = new UUID(0, 3);

  private static final class Memory implements RevisionStore
  {
    final Map<String, WorkspaceRevision> records = new HashMap<>();
    public void publish(WorkspaceRevision revision) { records.putIfAbsent(revision.id(), revision); }
    public WorkspaceRevision read(String id) throws IOException
    {
      WorkspaceRevision revision = records.get(id);
      if (revision == null) throw new IOException("Missing revision");
      return revision;
    }
    public List<String> listIds() { return new ArrayList<>(records.keySet()); }
  }

  private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }
  private static WorkspaceNote note(String folder, String title, String text)
  { return new WorkspaceNote(N, folder, title, text); }

  private static WorkspaceMarkdownInventory.FileEntry file(WorkspaceNote note) throws IOException
  {
    return new WorkspaceMarkdownInventory.FileEntry(note.folder, WorkspaceMarkdownFile.filename(note),
        bytes(note.text));
  }

  private static WorkspaceMarkdownInventory inventory(WorkspaceMarkdownInventory.FileEntry... files)
      throws IOException
  { return new WorkspaceMarkdownInventory(List.of(files)); }

  private static WorkspaceMarkdownInventory.Action action(WorkspaceMarkdownInventory files,
      WorkspaceReplica replica, Map<UUID, String> baseline) throws IOException
  { return files.review(replica.refresh(), baseline).get(0).action; }

  private static WorkspaceRevision live(WorkspaceNote note, UUID author, Set<String> parents)
  { return new WorkspaceRevision(note.id, author, WorkspaceNote.KIND, parents, false, note.encode()); }

  @Test public void stableFilenameAndExactUnicodeMarkdown() throws Exception
  {
    WorkspaceNote note = note("Поход/Day", "Тропа", "---\r\nkey: value\r\n---\n# Вода\n☀️\n");
    String name = WorkspaceMarkdownFile.filename(note);
    assertEquals("Тропа -- " + N + ".md", name);
    assertEquals(N, WorkspaceMarkdownFile.identity(name));
    assertArrayEquals(note.encode(), WorkspaceMarkdownFile.decode(note.folder, name, bytes(note.text)).encode());
    assertEquals(N, WorkspaceMarkdownFile.identity(N + ".MD"));
    assertNull(WorkspaceMarkdownFile.identity("ordinary.md"));
    assertEquals(N + ".md", WorkspaceMarkdownFile.filename(note("", "", "")));
    assertEquals("", WorkspaceMarkdownFile.decode("", N + ".md", new byte[0]).text);
  }

  @Test public void invalidPathsAndInvalidUtf8FailClosed() throws Exception
  {
    for (String folder : List.of("../outside", "Trip/.obsidian", "Trip//Day", "/root", "Trip\\Day"))
    {
      try { WorkspaceMarkdownFile.decode(folder, N + ".md", bytes("body")); fail(); }
      catch (IOException expected) {}
    }
    try { WorkspaceMarkdownFile.decodeBody(new byte[] {(byte) 0xc3, 0x28}); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownFile.decodeBody(bytes("x".repeat(WorkspaceNote.MAX_CHARS + 1))); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownFile.filename(note("", "я".repeat(200), "body")); fail(); }
    catch (IOException expected) {}
  }

  @Test public void inventoryDoesNotAdoptFilesOrInferDeletion() throws Exception
  {
    WorkspaceNote base = note("Trip", "Title", "body");
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    WorkspaceRevision root = live(base, A, Set.of());
    replica.publish(root);
    var baseline = Map.of(N, root.id());
    var original = file(base);
    var ordinary = new WorkspaceMarkdownInventory.FileEntry("", "ordinary.md", bytes("untouched"));
    assertEquals(1, inventory(original, ordinary).unmanaged.size());
    assertTrue(inventory(original, ordinary).sameFiles(inventory(ordinary, original)));
    assertFalse(inventory(original, ordinary).sameFiles(inventory(original)));
    assertEquals(WorkspaceMarkdownInventory.Action.UNCHANGED, action(inventory(original), replica, baseline));
    assertEquals(WorkspaceMarkdownInventory.Action.UNTRACKED, action(inventory(original), replica, Map.of()));
    assertEquals(WorkspaceMarkdownInventory.Action.NEW_SHARED, action(inventory(), replica, Map.of()));
    assertEquals(WorkspaceMarkdownInventory.Action.MISSING, action(inventory(), replica, baseline));
    var moved = file(note("Moved", "Renamed", "body"));
    assertEquals(WorkspaceMarkdownInventory.Action.EXTERNAL_CHANGE, action(inventory(moved), replica, baseline));
    assertEquals(WorkspaceMarkdownInventory.Action.DUPLICATE, action(inventory(original, moved), replica, baseline));
    try { inventory(original, original); fail(); }
    catch (IOException expected) {}
  }

  @Test public void threeWayClassificationPreservesIndependentEditsAndForks() throws Exception
  {
    WorkspaceNote base = note("Trip", "Title", "base");
    WorkspaceNote external = note("Moved", "Renamed", "local");
    WorkspaceNote remote = note("Trip", "Title", "remote");
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var root = live(base, A, Set.of());
    replica.publish(root);
    var baseline = Map.of(N, root.id());
    var edit = live(remote, B, Set.of(root.id()));
    replica.publish(edit);
    assertEquals(WorkspaceMarkdownInventory.Action.SHARED_CHANGE, action(inventory(file(base)), replica, baseline));
    assertEquals(WorkspaceMarkdownInventory.Action.CONVERGED, action(inventory(file(remote)), replica, baseline));
    assertEquals(WorkspaceMarkdownInventory.Action.CONFLICT, action(inventory(file(external)), replica, baseline));
    var tomb = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(edit.id()), true, new byte[0]);
    replica.publish(tomb);
    assertEquals(WorkspaceMarkdownInventory.Action.SHARED_DELETED, action(inventory(file(base)), replica, baseline));
    assertEquals(WorkspaceMarkdownInventory.Action.CONFLICT, action(inventory(file(external)), replica, baseline));
    assertEquals(WorkspaceMarkdownInventory.Action.MISSING, action(inventory(), replica, baseline));
    replica.publish(live(external, A, Set.of(root.id())));
    assertEquals(WorkspaceMarkdownInventory.Action.CONFLICT, action(inventory(file(base)), replica, baseline));
    try { action(inventory(file(base)), replica, Map.of(N, "a".repeat(64))); fail(); }
    catch (IOException expected) {}
  }
  @Test public void projectionAcknowledgementRequiresExplicitExactObservation() throws Exception
  {
    WorkspaceNote base = note("Trip", "Title", "body");
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var root = live(base, A, Set.of());
    replica.publish(root);
    var baseline = Map.of(N, root.id());
    var original = inventory(file(base));
    assertTrue(original.acknowledgeExact(replica.refresh(), Map.of(), Map.of()).isEmpty());
    assertEquals(baseline, original.acknowledgeExact(replica.refresh(), Map.of(), baseline));
    assertEquals(baseline, original.acknowledgeExact(replica.refresh(), baseline, baseline));
    var moved = file(note("Moved", "Title", "body"));
    for (var files : List.of(inventory(), inventory(moved), inventory(file(base), moved)))
    {
      try { files.acknowledgeExact(replica.refresh(), Map.of(), baseline); fail(); }
      catch (IOException expected) {}
    }
  }

  @Test public void projectionAdvancesOnlyAlongVerifiedLiveHistory() throws Exception
  {
    WorkspaceNote base = note("Trip", "Title", "body"), changed = note("Trip", "Title", "edit");
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var root = live(base, A, Set.of());
    replica.publish(root);
    var baseline = Map.of(N, root.id());
    var edit = live(changed, B, Set.of(root.id()));
    replica.publish(edit);
    var next = Map.of(N, edit.id());
    var files = inventory(file(changed));
    assertEquals(next, files.acknowledgeExact(replica.refresh(), baseline, next));
    try { inventory(file(base)).acknowledgeExact(replica.refresh(), baseline, next); fail(); }
    catch (IOException expected) {}
    try { files.acknowledgeExact(replica.refresh(), baseline, baseline); fail(); }
    catch (IOException expected) {}
    replica.publish(new WorkspaceRevision(N, A, WorkspaceNote.KIND, Set.of(edit.id()), true, new byte[0]));
    try { files.acknowledgeExact(replica.refresh(), baseline, next); fail(); }
    catch (IOException expected) {}
    replica.publish(live(note("Moved", "Title", "fork"), A, Set.of(root.id())));
    try { files.acknowledgeExact(replica.refresh(), baseline, next); fail(); }
    catch (IOException expected) {}
  }

  @Test public void firstCreationRequiresUnprojectedAbsentIdentityAndExactSharedHead() throws Exception
  {
    WorkspaceNote base = note("Trip", "Title", "body");
    WorkspaceReplica replica = new WorkspaceReplica(new Memory(), new Memory());
    var root = live(base, A, Set.of());
    replica.publish(root);
    var baseline = Map.of(N, root.id());
    var empty = inventory();
    assertArrayEquals(base.encode(), empty.creationCandidate(replica.refresh(), Map.of(), N, root.id()).encode());
    try { empty.creationCandidate(replica.refresh(), baseline, N, root.id()); fail(); }
    catch (IOException expected) {}
    try { inventory(file(base)).creationCandidate(replica.refresh(), Map.of(), N, root.id()); fail(); }
    catch (IOException expected) {}
    var moved = note("Moved", "Title", "edit");
    try { inventory(file(moved)).creationCandidate(replica.refresh(), Map.of(), N, root.id()); fail(); }
    catch (IOException expected) {}
    var edit = live(moved, B, Set.of(root.id()));
    replica.publish(edit);
    try { empty.creationCandidate(replica.refresh(), Map.of(), N, root.id()); fail(); }
    catch (IOException expected) {}
    assertArrayEquals(moved.encode(), empty.creationCandidate(replica.refresh(), Map.of(), N, edit.id()).encode());
    replica.publish(new WorkspaceRevision(N, A, WorkspaceNote.KIND, Set.of(edit.id()), true, new byte[0]));
    try { empty.creationCandidate(replica.refresh(), Map.of(), N, edit.id()); fail(); }
    catch (IOException expected) {}
    replica.publish(live(base, B, Set.of(root.id())));
    try { empty.creationCandidate(replica.refresh(), Map.of(), N, edit.id()); fail(); }
    catch (IOException expected) {}
  }

  @Test public void inventoryByteLimitIncludesOrdinaryUnmanagedFiles() throws Exception
  {
    byte[] body = bytes("界".repeat(WorkspaceNote.MAX_CHARS));
    var files = new ArrayList<WorkspaceMarkdownInventory.FileEntry>();
    for (int i = 0; i < 22; i++)
      files.add(new WorkspaceMarkdownInventory.FileEntry("", "ordinary-" + i + ".md", body));
    assertEquals(body.length, files.get(0).size);
    assertEquals(21, new WorkspaceMarkdownInventory(files.subList(0, 21)).unmanaged.size());
    try { new WorkspaceMarkdownInventory(files); fail(); }
    catch (IOException expected) {}
  }

  @Test public void reviewedExternalEditPreservesIdentityAndOrdinaryNoteCheckpoint() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var edited = note("Moved", "Renamed", "# Вода\r\n- [ ] Water");
    var replica = new WorkspaceReplica(new Memory(), new Memory());
    var root = live(base, A, Set.of());
    replica.publish(root);
    var baseline = Map.of(N, root.id());
    var observed = file(edited);
    var files = inventory(observed);
    var plan = WorkspaceMarkdownEdit.prepare(replica.refresh(), files, baseline, baseline,
        List.of(base), A, N, root.id(), observed.path(), observed.hash);
    assertEquals(N, plan.publication.objectId());
    assertEquals(Set.of(root.id()), plan.publication.parents());
    assertFalse(plan.publication.deleted());
    assertArrayEquals(edited.encode(), plan.publication.payload());
    assertEquals(plan.publication.id(), WorkspaceMarkdownEdit.prepare(replica.refresh(),
        files, baseline, baseline, List.of(edited), A, N, root.id(),
        observed.path(), observed.hash).publication.id());
    try { WorkspaceMarkdownEdit.verify(replica.refresh(), files, baseline, plan); fail(); }
    catch (IOException expected) {}
    replica.publish(plan.publication);
    WorkspaceMarkdownEdit.verify(replica.refresh(), files, baseline, plan);
    assertEquals(Map.of(N, plan.publication.id()), files.acknowledgeExact(replica.refresh(),
        baseline, Map.of(N, plan.publication.id())));
    assertEquals(root.id(), baseline.get(N));
    var incoming = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(base), baseline);
    assertEquals(1, incoming.imports.size());
    assertArrayEquals(edited.encode(), incoming.imports.get(0).encode());
    assertEquals(1L, WorkspaceNoteSync.prepare(replica.refresh(), A,
        List.of(note("Trip", "Title", "independent")), baseline).conflicts());
  }

  @Test public void externalEditRejectsUntrackedDuplicateStaleAndIndependentLocalChanges() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var edited = note("Moved", "Renamed", "external edit");
    var replica = new WorkspaceReplica(new Memory(), new Memory());
    var root = live(base, A, Set.of());
    replica.publish(root);
    var baseline = Map.of(N, root.id());
    var observed = file(edited);
    var files = inventory(observed);
    for (List<WorkspaceNote> local : List.of(List.of(note("Trip", "Title", "independent")),
        List.<WorkspaceNote>of(), List.of(base, base)))
    {
      try { WorkspaceMarkdownEdit.prepare(replica.refresh(), files, baseline, baseline,
          local, A, N, root.id(), observed.path(), observed.hash); fail(); }
      catch (IOException expected) {}
    }
    for (var inventory : List.of(inventory(), inventory(observed, file(base))))
    {
      try { WorkspaceMarkdownEdit.prepare(replica.refresh(), inventory, baseline, baseline,
          List.of(base), A, N, root.id(), observed.path(), observed.hash); fail(); }
      catch (IOException expected) {}
    }
    try { WorkspaceMarkdownEdit.prepare(replica.refresh(), files, Map.of(), baseline,
        List.of(base), A, N, root.id(), observed.path(), observed.hash); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownEdit.prepare(replica.refresh(), files, baseline, Map.of(),
        List.of(base), A, N, root.id(), observed.path(), observed.hash); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownEdit.prepare(replica.refresh(), files, baseline, baseline,
        List.of(base), A, N, root.id(), "old path", observed.hash); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownEdit.prepare(replica.refresh(), files, baseline, baseline,
        List.of(base), A, N, root.id(), observed.path(), "a".repeat(64)); fail(); }
    catch (IOException expected) {}
    assertEquals(Set.of(root.id()), replica.refresh().history(N, WorkspaceNote.KIND).headIds());
  }

  @Test public void externalEditPublicationRecoversAfterInterruptedCheckpointButRejectsFork() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var edited = note("Trip", "Title", "external");
    var replica = new WorkspaceReplica(new Memory(), new Memory());
    var root = live(base, A, Set.of());
    replica.publish(root);
    var baseline = Map.of(N, root.id());
    var observed = file(edited);
    var files = inventory(observed);
    var plan = WorkspaceMarkdownEdit.prepare(replica.refresh(), files, baseline, baseline,
        List.of(base), A, N, root.id(), observed.path(), observed.hash);
    replica.publish(plan.publication);
    assertEquals(WorkspaceMarkdownInventory.Action.CONVERGED, action(files, replica, baseline));
    for (var changed : List.of(inventory(), inventory(file(base)),
        inventory(file(note("Moved", "Title", edited.text)))))
    {
      try { WorkspaceMarkdownEdit.verify(replica.refresh(), changed, baseline, plan); fail(); }
      catch (IOException expected) {}
    }
    try { WorkspaceMarkdownEdit.verify(replica.refresh(), files,
        Map.of(N, plan.publication.id()), plan); fail(); }
    catch (IOException expected) {}
    replica.publish(live(note("Trip", "Title", "independent remote"), B, Set.of(root.id())));
    try { WorkspaceMarkdownEdit.verify(replica.refresh(), files, baseline, plan); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownEdit.prepare(replica.refresh(), files, baseline, baseline,
        List.of(base), A, N, root.id(), observed.path(), observed.hash); fail(); }
    catch (IOException expected) {}
  }

  @Test public void sharedReservationPreventsRecreationOnNewDevice() throws Exception
  {
    var base = note("Trip", "Title", "body");
    var shared = new Memory();
    var replica = new WorkspaceReplica(new Memory(), shared);
    var root = live(base, A, Set.of());
    replica.publish(root);
    var empty = inventory();
    var reservation = WorkspaceMarkdownProvenance.reserve(replica.refresh(), empty, Map.of(), A, N, root.id());
    assertFalse(WorkspaceMarkdownProvenance.inspect(replica.refresh(), N).seen());
    replica.publish(reservation);
    var second = new WorkspaceReplica(new Memory(), shared);
    var snapshot = second.refresh();
    assertEquals(WorkspaceMarkdownInventory.Action.RESERVED, action(empty, second, Map.of()));
    assertTrue(WorkspaceMarkdownProvenance.inspect(snapshot, N).seen());
    assertFalse(WorkspaceMarkdownProvenance.inspect(snapshot, N).verified);
    try { empty.creationCandidate(snapshot, Map.of(), N, root.id()); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownProvenance.reserve(snapshot, empty, Map.of(), B, N, root.id()); fail(); }
    catch (IOException expected) {}
    assertArrayEquals(base.encode(), empty.creationCandidate(snapshot, Map.of(), N, root.id(),
        reservation).encode());
    try { WorkspaceMarkdownProvenance.confirm(snapshot, empty, Map.of(), B, N, root.id()); fail(); }
    catch (IOException expected) {}
  }

  @Test public void firstProjectionRecoveryRequiresExactFileAndSupportsOtherDevices() throws Exception
  {
    var base = note("Trip", "Title", "body");
    var shared = new Memory();
    var replica = new WorkspaceReplica(new Memory(), shared);
    var root = live(base, A, Set.of());
    replica.publish(root);
    var reservation = WorkspaceMarkdownProvenance.reserve(replica.refresh(), inventory(),
        Map.of(), A, N, root.id());
    replica.publish(reservation);
    var second = new WorkspaceReplica(new Memory(), shared);
    var exact = inventory(file(base));
    var snapshot = second.refresh();
    assertEquals(WorkspaceMarkdownInventory.Action.RECOVERABLE, action(exact, second, Map.of()));
    for (var wrong : List.of(inventory(), inventory(file(note("Trip", "Title", ""))),
        inventory(file(base), file(note("Moved", "Title", "body")))))
    {
      try { WorkspaceMarkdownProvenance.confirm(snapshot, wrong, Map.of(), B, N, root.id()); fail(); }
      catch (IOException expected) {}
    }
    var confirmation = WorkspaceMarkdownProvenance.confirm(snapshot, exact, Map.of(), B, N, root.id());
    assertEquals(Set.of(reservation.id()), confirmation.parents());
    second.publish(confirmation);
    var verified = replica.refresh();
    WorkspaceMarkdownProvenance.requireConfirmed(verified, N, root.id());
    assertNull(WorkspaceMarkdownProvenance.confirm(verified, exact, Map.of(), A, N, root.id()));
    assertEquals(Map.of(N, root.id()), exact.acknowledgeExact(verified, Map.of(), Map.of(N, root.id())));
    assertEquals(WorkspaceMarkdownInventory.Action.RESERVED, action(inventory(), replica, Map.of()));
    try { inventory().creationCandidate(verified, Map.of(), N, root.id(), reservation); fail(); }
    catch (IOException expected) {}
    var newer = live(note("Trip", "Title", "new body"), A, Set.of(root.id()));
    replica.publish(newer);
    assertEquals(WorkspaceMarkdownInventory.Action.CONFLICT, action(exact, replica, Map.of()));
    try { WorkspaceMarkdownProvenance.confirm(replica.refresh(), exact, Map.of(), B, N, root.id()); fail(); }
    catch (IOException expected) {}
  }

  @Test public void concurrentFirstReservationsBlockCreationAndAcknowledgement() throws Exception
  {
    var base = note("Trip", "Title", "body");
    var replica = new WorkspaceReplica(new Memory(), new Memory());
    var root = live(base, A, Set.of());
    replica.publish(root);
    var snapshot = replica.refresh();
    var empty = inventory();
    var first = WorkspaceMarkdownProvenance.reserve(snapshot, empty, Map.of(), A, N, root.id());
    var second = WorkspaceMarkdownProvenance.reserve(snapshot, empty, Map.of(), B, N, root.id());
    replica.publish(first);
    replica.publish(second);
    var conflicted = replica.refresh();
    assertTrue(WorkspaceMarkdownProvenance.inspect(conflicted, N).conflict);
    assertEquals(WorkspaceMarkdownInventory.Action.CONFLICT, action(empty, replica, Map.of()));
    assertEquals(WorkspaceMarkdownInventory.Action.CONFLICT, action(inventory(file(base)),
        replica, Map.of(N, root.id())));
    try { empty.creationCandidate(conflicted, Map.of(), N, root.id(), first); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownProvenance.confirm(conflicted, inventory(file(base)),
        Map.of(), A, N, root.id()); fail(); }
    catch (IOException expected) {}
  }

  @Test public void missingAndMalformedProvenanceFailsClosed() throws Exception
  {
    var base = note("Trip", "Title", "body");
    var shared = new Memory();
    var replica = new WorkspaceReplica(new Memory(), shared);
    var root = live(base, A, Set.of());
    replica.publish(root);
    var reservation = WorkspaceMarkdownProvenance.reserve(replica.refresh(), inventory(),
        Map.of(), A, N, root.id());
    replica.publish(reservation);
    shared.records.remove(reservation.id());
    assertFalse(replica.refresh().sharedComplete());
    try { WorkspaceMarkdownProvenance.inspect(replica.refresh(), N); fail(); }
    catch (IOException expected) {}
    replica.retryKnown(reservation.id());
    var malformed = new WorkspaceRevision(WorkspaceMarkdownProvenance.objectId(N), B,
        WorkspaceMarkdownProvenance.KIND, Set.of(reservation.id()), false, bytes("bad"));
    replica.publish(malformed);
    try { WorkspaceMarkdownProvenance.inspect(replica.refresh(), N); fail(); }
    catch (IOException expected) {}
  }

  @Test public void newDeviceRecoversLaterConfirmedFileWithoutRecreation() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var shared = new Memory();
    var replica = new WorkspaceReplica(new Memory(), shared);
    var root = live(base, A, Set.of());
    replica.publish(root);
    var reservation = WorkspaceMarkdownProvenance.reserve(replica.refresh(), inventory(),
        Map.of(), A, N, root.id());
    replica.publish(reservation);
    var confirmation = WorkspaceMarkdownProvenance.confirm(replica.refresh(),
        inventory(file(base)), Map.of(), A, N, root.id());
    replica.publish(confirmation);
    var changed = note("Moved", "Renamed", "new body");
    var edit = live(changed, A, Set.of(root.id()));
    replica.publish(edit);
    var files = inventory(file(changed));
    var second = new WorkspaceReplica(new Memory(), shared);
    assertEquals(WorkspaceMarkdownInventory.Action.CONFLICT, action(files, second, Map.of()));
    try { WorkspaceMarkdownProvenance.advance(second.refresh(), files,
        Map.of(), B, N, edit.id()); fail(); }
    catch (IOException expected) {}
    var observation = WorkspaceMarkdownProvenance.advance(replica.refresh(), files,
        Map.of(N, root.id()), A, N, edit.id());
    assertEquals(Set.of(confirmation.id()), observation.parents());
    replica.publish(observation);
    assertEquals(WorkspaceMarkdownInventory.Action.RECOVERABLE, action(files, second, Map.of()));
    assertNull(WorkspaceMarkdownProvenance.confirm(second.refresh(), files,
        Map.of(), B, N, edit.id()));
    assertEquals(Map.of(N, edit.id()), files.acknowledgeExact(second.refresh(),
        Map.of(), Map.of(N, edit.id())));
    assertEquals(WorkspaceMarkdownInventory.Action.RESERVED, action(inventory(), second, Map.of()));
  }

  @Test public void lateAndEquivalentObservationsCannotRegressLatestProof() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var replica = new WorkspaceReplica(new Memory(), new Memory());
    var root = live(base, A, Set.of());
    replica.publish(root);
    var reservation = WorkspaceMarkdownProvenance.reserve(replica.refresh(), inventory(),
        Map.of(), A, N, root.id());
    replica.publish(reservation);
    var confirmation = WorkspaceMarkdownProvenance.confirm(replica.refresh(),
        inventory(file(base)), Map.of(), A, N, root.id());
    replica.publish(confirmation);
    var changed = note("Trip", "Title", "new");
    var edit = live(changed, A, Set.of(root.id()));
    replica.publish(edit);
    var snapshot = replica.refresh();
    var files = inventory(file(changed));
    var baseline = Map.of(N, root.id());
    var first = WorkspaceMarkdownProvenance.advance(snapshot, files, baseline, A, N, edit.id());
    var second = WorkspaceMarkdownProvenance.advance(snapshot, files, baseline, B, N, edit.id());
    replica.publish(first);
    replica.publish(second);
    replica.publish(new WorkspaceRevision(reservation.objectId(), B, WorkspaceMarkdownProvenance.KIND,
        Set.of(reservation.id()), false, confirmation.payload()));
    var state = WorkspaceMarkdownProvenance.inspect(replica.refresh(), N);
    assertTrue(state.verified);
    assertFalse(state.conflict);
    assertEquals(edit.id(), state.head);
    assertEquals(first.id().compareTo(second.id()) <= 0 ? first.id() : second.id(), state.proof.id());
    assertNull(WorkspaceMarkdownProvenance.advance(replica.refresh(), files, baseline, A, N, edit.id()));
    try { WorkspaceMarkdownProvenance.requireConfirmed(replica.refresh(), N, root.id()); fail(); }
    catch (IOException expected) {}
  }

  @Test public void competingObservedBranchesStayConflictedAfterOrdinaryNoteMerge() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var replica = new WorkspaceReplica(new Memory(), new Memory());
    var root = live(base, A, Set.of());
    replica.publish(root);
    var reservation = WorkspaceMarkdownProvenance.reserve(replica.refresh(), inventory(),
        Map.of(), A, N, root.id());
    replica.publish(reservation);
    var confirmation = WorkspaceMarkdownProvenance.confirm(replica.refresh(),
        inventory(file(base)), Map.of(), A, N, root.id());
    replica.publish(confirmation);
    var other = new WorkspaceReplica(new Memory(), new Memory());
    other.publish(root); other.publish(reservation); other.publish(confirmation);
    var a = note("Trip", "Title", "A");
    var b = note("Trip", "Title", "B");
    var editA = live(a, A, Set.of(root.id()));
    var editB = live(b, B, Set.of(root.id()));
    replica.publish(editA);
    other.publish(editB);
    var baseline = Map.of(N, root.id());
    var proofA = WorkspaceMarkdownProvenance.advance(replica.refresh(), inventory(file(a)),
        baseline, A, N, editA.id());
    var proofB = WorkspaceMarkdownProvenance.advance(other.refresh(), inventory(file(b)),
        baseline, B, N, editB.id());
    replica.publish(proofA); replica.publish(editB); replica.publish(proofB);
    assertTrue(WorkspaceMarkdownProvenance.inspect(replica.refresh(), N).conflict);
    var merged = note("Trip", "Title", "merged");
    var merge = live(merged, A, Set.of(editA.id(), editB.id()));
    replica.publish(merge);
    assertEquals(WorkspaceMarkdownInventory.Action.CONFLICT,
        action(inventory(file(merged)), replica, baseline));
    try { WorkspaceMarkdownProvenance.advance(replica.refresh(), inventory(file(merged)),
        baseline, A, N, merge.id()); fail(); }
    catch (IOException expected) {}
  }

  private static WorkspaceReplica confirmedMarkdown(WorkspaceNote base, WorkspaceRevision root)
      throws Exception
  {
    var replica = new WorkspaceReplica(new Memory(), new Memory());
    replica.publish(root);
    var reservation = WorkspaceMarkdownProvenance.reserve(replica.refresh(), inventory(),
        Map.of(), A, N, root.id());
    replica.publish(reservation);
    replica.publish(WorkspaceMarkdownProvenance.confirm(replica.refresh(), inventory(file(base)),
        Map.of(), A, N, root.id()));
    return replica;
  }

  @Test public void preserveLocalAndExternalSiblingsWithoutChoosingWinner() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var local = note("Trip", "Title", "local");
    var external = note("Moved", "Renamed", "# Вода\r\n");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var files = inventory(file(external));
    var plan = WorkspaceMarkdownConflict.prepare(replica.refresh(), files, baseline,
        baseline, List.of(local), A, N);
    assertEquals(2, plan.publications.size());
    assertArrayEquals(local.encode(), plan.publications.get(0).payload());
    assertArrayEquals(external.encode(), plan.publications.get(1).payload());
    for (var revision : plan.publications)
    {
      assertEquals(N, revision.objectId());
      assertEquals(Set.of(root.id()), revision.parents());
      assertFalse(revision.deleted());
    }
    WorkspaceMarkdownConflict.verifySource(plan, files, baseline, baseline, List.of(local));
    WorkspaceMarkdownConflict.verifyProgress(replica.refresh(), plan, 0);
    replica.publish(plan.publications.get(0));
    WorkspaceMarkdownConflict.verifyProgress(replica.refresh(), plan, 1);
    var retry = WorkspaceMarkdownConflict.prepare(replica.refresh(), files, baseline,
        baseline, List.of(local), A, N);
    assertEquals(1, retry.publications.size());
    assertEquals(plan.publications.get(1).id(), retry.publications.get(0).id());
    replica.publish(retry.publications.get(0));
    WorkspaceMarkdownConflict.verifyProgress(replica.refresh(), plan, 2);
    assertEquals(plan.finalHeads, replica.refresh().history(N, WorkspaceNote.KIND).headIds());
    var conflict = WorkspaceNoteSync.prepare(replica.refresh(), A, List.of(local), baseline);
    assertEquals(1L, conflict.conflicts());
    assertTrue(conflict.imports.isEmpty());
    var resolution = WorkspaceNoteResolution.prepare(replica.refresh(), A, List.of(local),
        baseline, conflict.reviewId, external, false);
    assertEquals(plan.finalHeads, resolution.publications.get(0).parents());
    assertEquals(root.id(), WorkspaceMarkdownProvenance.inspect(replica.refresh(), N).head);
    try { WorkspaceMarkdownConflict.prepare(replica.refresh(), files, baseline,
        baseline, List.of(local), A, N); fail(); }
    catch (IOException expected) {}
  }

  @Test public void preserveExternalConflictAgainstSharedEditOrTombstone() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var external = note("Moved", "Renamed", "external");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var files = inventory(file(external));
    var remote = live(note("Trip", "Title", "remote"), B, Set.of(root.id()));
    replica.publish(remote);
    var plan = WorkspaceMarkdownConflict.prepare(replica.refresh(), files, baseline,
        baseline, List.of(base), A, N);
    assertEquals(1, plan.publications.size());
    assertTrue(plan.finalHeads.contains(remote.id()));
    var tomb = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(remote.id()), true, new byte[0]);
    replica.publish(tomb);
    try { WorkspaceMarkdownConflict.verifyProgress(replica.refresh(), plan, 0); fail(); }
    catch (IOException expected) {}
    var deletionConflict = WorkspaceMarkdownConflict.prepare(replica.refresh(), files, baseline,
        baseline, List.of(), A, N);
    assertTrue(deletionConflict.finalHeads.contains(tomb.id()));
    replica.publish(deletionConflict.publications.get(0));
    WorkspaceMarkdownConflict.verifyProgress(replica.refresh(), deletionConflict, 1);
    assertEquals(WorkspaceHistory.State.CONFLICT, replica.refresh().history(N, WorkspaceNote.KIND).state());
    replica.publish(live(note("Trip", "Title", "late"), A, Set.of(root.id())));
    try { WorkspaceMarkdownConflict.verifyProgress(replica.refresh(), deletionConflict, 1); fail(); }
    catch (IOException expected) {}
  }

  @Test public void externalConflictReviewRejectsChangedSourcesAndUntrackedFiles() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var local = note("Trip", "Title", "local");
    var external = note("Moved", "Renamed", "external");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var files = inventory(file(external));
    var plan = WorkspaceMarkdownConflict.prepare(replica.refresh(), files, baseline,
        baseline, List.of(local), A, N);
    for (var wrong : List.of(inventory(), inventory(file(base), file(external)),
        inventory(file(note("Elsewhere", external.title, external.text)))))
    {
      try { WorkspaceMarkdownConflict.verifySource(plan, wrong, baseline, baseline,
          List.of(local)); fail(); }
      catch (IOException expected) {}
    }
    for (var changed : List.of(List.of(base), List.<WorkspaceNote>of(), List.of(local, local)))
    {
      try { WorkspaceMarkdownConflict.verifySource(plan, files, baseline, baseline, changed); fail(); }
      catch (IOException expected) {}
    }
    for (var equal : List.of(List.of(base), List.of(external), List.<WorkspaceNote>of()))
    {
      try { WorkspaceMarkdownConflict.prepare(replica.refresh(), files, baseline,
          baseline, equal, A, N); fail(); }
      catch (IOException expected) {}
    }
    try { WorkspaceMarkdownConflict.prepare(replica.refresh(), files, Map.of(),
        baseline, List.of(local), A, N); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownConflict.verifySource(plan, files, baseline, Map.of(), List.of(local)); fail(); }
    catch (IOException expected) {}
  }

  @Test public void reviewedBodyReplacementPreservesOtherFilesAndRejectsMovesOrExternalEdits() throws Exception
  {
    var base = note("Trip", "Title", "base\r\n");
    var changed = note("Trip", "Title", "# Вода\r\n- [ ] Water");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var edit = live(changed, B, Set.of(root.id()));
    replica.publish(edit);
    var ordinary = new WorkspaceMarkdownInventory.FileEntry("Trip", "ordinary.md", bytes("unchanged"));
    var files = inventory(file(base), ordinary);
    var plan = WorkspaceMarkdownUpdate.prepare(replica.refresh(), files, baseline, N, edit.id());
    assertArrayEquals(base.encode(), plan.previous.encode());
    assertArrayEquals(changed.encode(), plan.desired.encode());
    assertTrue(plan.before.sameFiles(files));
    assertTrue(plan.withoutOriginal.sameFiles(inventory(ordinary)));
    assertTrue(plan.after.sameFiles(inventory(file(changed), ordinary)));
    for (var wrong : List.of(inventory(), inventory(file(changed)),
        inventory(file(note("Trip", "Title", "independent edit"))),
        inventory(file(base), file(note("Other", "Title", base.text)))))
    {
      try { WorkspaceMarkdownUpdate.prepare(replica.refresh(), wrong, baseline, N, edit.id()); fail(); }
      catch (IOException expected) {}
    }
    var moved = live(note("Other", "Title", changed.text), B, Set.of(edit.id()));
    replica.publish(moved);
    try { WorkspaceMarkdownUpdate.prepare(replica.refresh(), files, baseline, N, moved.id()); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownUpdate.verifyHistory(replica.refresh(), plan); fail(); }
    catch (IOException expected) {}
  }

  @Test public void interruptedReplacementPhasesDoNotConfuseEmptyOrMissingDocuments() throws Exception
  {
    var base = note("Trip", "Title", "");
    var changed = note("Trip", "Title", "new body");
    byte[] old = bytes(base.text), next = bytes(changed.text);
    assertEquals(WorkspaceMarkdownUpdate.Phase.INITIAL,
        WorkspaceMarkdownUpdate.phase(old, null, null, base, changed));
    assertEquals(WorkspaceMarkdownUpdate.Phase.STAGED,
        WorkspaceMarkdownUpdate.phase(old, next, null, base, changed));
    assertEquals(WorkspaceMarkdownUpdate.Phase.BACKED_UP,
        WorkspaceMarkdownUpdate.phase(null, next, old, base, changed));
    assertEquals(WorkspaceMarkdownUpdate.Phase.PROMOTED,
        WorkspaceMarkdownUpdate.phase(next, null, old, base, changed));
    assertEquals(WorkspaceMarkdownUpdate.Phase.AMBIGUOUS,
        WorkspaceMarkdownUpdate.phase(null, next, null, base, changed));
    assertEquals(WorkspaceMarkdownUpdate.Phase.AMBIGUOUS,
        WorkspaceMarkdownUpdate.phase(next, null, null, base, changed));
    assertEquals(WorkspaceMarkdownUpdate.Phase.STAGE_INCOMPLETE,
        WorkspaceMarkdownUpdate.phase(old, bytes("partial"), null, base, changed));
    assertEquals(WorkspaceMarkdownUpdate.Phase.BACKUP_ONLY,
        WorkspaceMarkdownUpdate.phase(null, null, old, base, changed));
    assertEquals(WorkspaceMarkdownUpdate.Phase.BACKUP_ONLY,
        WorkspaceMarkdownUpdate.phase(null, bytes("partial"), old, base, changed));
    assertEquals(WorkspaceMarkdownUpdate.Phase.AMBIGUOUS,
        WorkspaceMarkdownUpdate.phase(next, next, old, base, changed));
  }

  @Test public void replacementJournalBlocksConcurrentIntentsAndAllowsObservationOnlyCompletion() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var changed = note("Trip", "Title", "new body");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var edit = live(changed, B, Set.of(root.id()));
    replica.publish(edit);
    var plan = WorkspaceMarkdownUpdate.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    var intent = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, A);
    var competing = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, B);
    assertFalse(intent.id().equals(competing.id()));
    replica.publish(intent);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(replica.refresh(), N).pending);
    try { WorkspaceMarkdownUpdateJournal.requireIdle(replica.refresh(), N); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, B); fail(); }
    catch (IOException expected) {}
    var recovered = WorkspaceMarkdownUpdate.recoveryPlan(replica.refresh(), inventory(), baseline, N, intent.id());
    assertTrue(recovered.before.sameFiles(plan.before));
    assertTrue(recovered.after.sameFiles(plan.after));
    try { WorkspaceMarkdownUpdateJournal.complete(replica.refresh(), plan.after, baseline, N, intent, A); fail(); }
    catch (IOException expected) {}
    replica.publish(WorkspaceMarkdownProvenance.advance(replica.refresh(), plan.after, baseline, A, N, edit.id()));
    try { WorkspaceMarkdownUpdateJournal.complete(replica.refresh(), plan.before, baseline, N, intent, A); fail(); }
    catch (IOException expected) {}
    var receipt = WorkspaceMarkdownUpdateJournal.complete(replica.refresh(), plan.after, baseline, N, intent, A);
    replica.publish(receipt);
    WorkspaceMarkdownUpdateJournal.requireIdle(replica.refresh(), N);
    assertEquals(Map.of(N, edit.id()), plan.after.acknowledgeExact(replica.refresh(), baseline, Map.of(N, edit.id())));
    try { WorkspaceMarkdownUpdate.recoveryPlan(replica.refresh(), plan.after, baseline, N, intent.id()); fail(); }
    catch (IOException expected) {}
    replica.publish(competing);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(replica.refresh(), N).conflict);
    try { WorkspaceMarkdownUpdateJournal.requireIdle(replica.refresh(), N); fail(); }
    catch (IOException expected) {}
  }

  @Test public void reviewedRecoveryActionsAreBoundToIntentAndExactPhase() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var edit = live(note("Trip", "Title", "changed"), B, Set.of(root.id()));
    replica.publish(edit);
    var plan = WorkspaceMarkdownUpdate.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    var intent = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, A);
    var other = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, B);
    var tokens = new java.util.HashSet<String>();
    for (var phase : WorkspaceMarkdownUpdate.Phase.values())
    {
      var expected = switch (phase)
      {
        case INITIAL, STAGED, BACKED_UP -> Set.of(WorkspaceMarkdownUpdate.RecoveryAction.RESUME,
            WorkspaceMarkdownUpdate.RecoveryAction.CANCEL);
        case STAGE_INCOMPLETE, BACKUP_ONLY -> Set.of(WorkspaceMarkdownUpdate.RecoveryAction.CANCEL);
        case PROMOTED -> Set.of(WorkspaceMarkdownUpdate.RecoveryAction.FINISH);
        case AMBIGUOUS -> Set.<WorkspaceMarkdownUpdate.RecoveryAction>of();
      };
      assertEquals(expected, WorkspaceMarkdownUpdate.recoveryActions(phase));
      String token = WorkspaceMarkdownUpdate.recoveryReview(plan, intent, phase);
      assertTrue(tokens.add(token));
      assertEquals(token, WorkspaceMarkdownUpdate.recoveryReview(plan, intent, phase));
      assertFalse(token.equals(WorkspaceMarkdownUpdate.recoveryReview(plan, other, phase)));
    }
    try { WorkspaceMarkdownUpdate.recoveryReview(plan, root, WorkspaceMarkdownUpdate.Phase.INITIAL); fail(); }
    catch (IOException expected) {}
  }

  @Test public void cancellationRetainsOriginalProjectionAndAllowsDistinctNewAttempt() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var edit = live(note("Trip", "Title", "changed"), B, Set.of(root.id()));
    replica.publish(edit);
    var plan = WorkspaceMarkdownUpdate.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    var intent = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, A);
    replica.publish(intent);
    var pending = replica.refresh();
    for (var wrong : List.of(plan.withoutOriginal, plan.after))
    {
      try { WorkspaceMarkdownUpdateJournal.cancel(pending, wrong, baseline, N, intent, A); fail(); }
      catch (IOException expected) {}
    }
    var receipt = WorkspaceMarkdownUpdateJournal.cancel(pending, plan.before, baseline, N, intent, A);
    replica.publish(receipt);
    var cancelled = replica.refresh();
    var state = WorkspaceMarkdownUpdateJournal.inspect(cancelled, N);
    assertTrue(state.cancelled);
    assertFalse(state.pending);
    assertFalse(state.conflict);
    assertEquals(root.id(), WorkspaceMarkdownProvenance.inspect(cancelled, N).head);
    assertEquals(Set.of(edit.id()), cancelled.history(N, WorkspaceNote.KIND).headIds());
    WorkspaceMarkdownUpdateJournal.requireIdle(cancelled, N);
    try { WorkspaceMarkdownUpdate.recoveryPlan(cancelled, plan.before, baseline, N, intent.id()); fail(); }
    catch (IOException expected) {}
    var retry = WorkspaceMarkdownUpdateJournal.begin(cancelled, plan, A);
    assertEquals(Set.of(receipt.id()), retry.parents());
    assertFalse(intent.id().equals(retry.id()));
    assertFalse(WorkspaceMarkdownUpdateJournal.stageName(intent).equals(WorkspaceMarkdownUpdateJournal.stageName(retry)));
    replica.publish(retry);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(replica.refresh(), N).pending);
    replica.publish(WorkspaceMarkdownProvenance.advance(replica.refresh(), plan.after, baseline, A, N, edit.id()));
    try { WorkspaceMarkdownUpdateJournal.cancel(replica.refresh(), plan.before, baseline, N, retry, A); fail(); }
    catch (IOException expected) {}
    var done = WorkspaceMarkdownUpdateJournal.complete(replica.refresh(), plan.after, baseline, N, retry, A);
    replica.publish(done);
    assertFalse(WorkspaceMarkdownUpdateJournal.inspect(replica.refresh(), N).cancelled);
  }

  @Test public void cancellationCannotClearCompetingIntentsOrChangedSharedHead() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var edit = live(note("Trip", "Title", "changed"), B, Set.of(root.id()));
    replica.publish(edit);
    var plan = WorkspaceMarkdownUpdate.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    var intent = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, A);
    var competing = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, B);
    replica.publish(intent);
    try { WorkspaceMarkdownUpdateJournal.cancel(replica.refresh(), plan.before, Map.of(), N, intent, A); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownUpdateJournal.cancel(replica.refresh(), plan.before, baseline, N, competing, A); fail(); }
    catch (IOException expected) {}
    replica.publish(live(note("Trip", "Title", "newer"), B, Set.of(edit.id())));
    try { WorkspaceMarkdownUpdateJournal.cancel(replica.refresh(), plan.before, baseline, N, intent, A); fail(); }
    catch (IOException expected) {}
    replica.publish(competing);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(replica.refresh(), N).conflict);
    try { WorkspaceMarkdownUpdateJournal.cancel(replica.refresh(), plan.before, baseline, N, intent, A); fail(); }
    catch (IOException expected) {}
  }

  @Test public void equivalentUpdateReceiptsAreIdleAndNextIntentConsumesAllOfThem() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var edit = live(note("Trip", "Title", "new body"), B, Set.of(root.id()));
    replica.publish(edit);
    var plan = WorkspaceMarkdownUpdate.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    var intent = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, A);
    replica.publish(intent);
    var pending = replica.refresh();
    var first = WorkspaceMarkdownUpdateJournal.cancel(pending, plan.before, baseline, N, intent, A);
    var second = WorkspaceMarkdownUpdateJournal.cancel(pending, plan.before, baseline, N, intent, B);
    replica.publish(first);
    replica.publish(second);
    var cancelled = replica.refresh();
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(cancelled, N).cancelled);
    WorkspaceMarkdownUpdateJournal.requireIdle(cancelled, N);
    var retry = WorkspaceMarkdownUpdateJournal.begin(cancelled, plan, A);
    assertEquals(Set.of(first.id(), second.id()), retry.parents());
    replica.publish(retry);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(replica.refresh(), N).pending);
    replica.publish(WorkspaceMarkdownProvenance.advance(replica.refresh(), plan.after, baseline, A, N, edit.id()));
    var observed = replica.refresh();
    var doneA = WorkspaceMarkdownUpdateJournal.complete(observed, plan.after, baseline, N, retry, A);
    var doneB = WorkspaceMarkdownUpdateJournal.complete(observed, plan.after, baseline, N, retry, B);
    replica.publish(doneA);
    replica.publish(doneB);
    WorkspaceMarkdownUpdateJournal.requireIdle(replica.refresh(), N);
    var newer = live(note("Trip", "Title", "later body"), A, Set.of(edit.id()));
    replica.publish(newer);
    var next = WorkspaceMarkdownUpdate.prepare(replica.refresh(), plan.after, Map.of(N, edit.id()), N, newer.id());
    var nextIntent = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), next, A);
    assertEquals(Set.of(doneA.id(), doneB.id()), nextIntent.parents());
    replica.publish(nextIntent);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(replica.refresh(), N).pending);
  }

  @Test public void reviewedTerminalSettlementRequiresExactConfirmedFileAndAllHeads() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var edit = live(note("Trip", "Title", "new body"), B, Set.of(root.id()));
    replica.publish(edit);
    var plan = WorkspaceMarkdownUpdate.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    var intent = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, A);
    replica.publish(intent);
    var pending = replica.refresh();
    var cancel = WorkspaceMarkdownUpdateJournal.cancel(pending, plan.before, baseline, N, intent, B);
    replica.publish(WorkspaceMarkdownProvenance.advance(pending, plan.after, baseline, A, N, edit.id()));
    var done = WorkspaceMarkdownUpdateJournal.complete(replica.refresh(), plan.after, baseline, N, intent, A);
    replica.publish(done);
    replica.publish(cancel);
    var conflict = replica.refresh();
    var heads = Set.of(done.id(), cancel.id());
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(conflict, N).conflict);
    for (var wrong : List.of(plan.before, plan.withoutOriginal))
    {
      try { WorkspaceMarkdownUpdateJournal.settle(conflict, wrong, baseline, N, A, edit.id(), heads); fail(); }
      catch (IOException expected) {}
    }
    try { WorkspaceMarkdownUpdateJournal.settle(conflict, plan.after, baseline, N, A, edit.id(), Set.of(done.id())); fail(); }
    catch (IOException expected) {}
    var settled = WorkspaceMarkdownUpdateJournal.settle(conflict, plan.after, baseline, N, A, edit.id(), heads);
    var equivalent = WorkspaceMarkdownUpdateJournal.settle(conflict, plan.after, baseline, N, B, edit.id(), heads);
    assertEquals(heads, settled.parents());
    replica.publish(settled);
    replica.publish(equivalent);
    var verified = replica.refresh();
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(verified, N).settled);
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, N);
    assertEquals(Set.of(edit.id()), verified.history(N, WorkspaceNote.KIND).headIds());
    assertEquals(edit.id(), WorkspaceMarkdownProvenance.inspect(verified, N).head);
    assertEquals(root.id(), baseline.get(N));
  }

  @Test public void terminalSettlementCannotClearPendingBranches() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var edit = live(note("Trip", "Title", "new body"), B, Set.of(root.id()));
    replica.publish(edit);
    var plan = WorkspaceMarkdownUpdate.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    var first = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, A);
    var second = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, B);
    replica.publish(first);
    replica.publish(second);
    replica.publish(WorkspaceMarkdownProvenance.advance(replica.refresh(), plan.after, baseline, A, N, edit.id()));
    var heads = Set.of(first.id(), second.id());
    try { WorkspaceMarkdownUpdateJournal.settle(replica.refresh(), plan.after, baseline, N, A, edit.id(), heads); fail(); }
    catch (IOException expected) {}
    var forged = new WorkspaceRevision(first.objectId(), A, WorkspaceMarkdownUpdateJournal.KIND,
        heads, false, bytes("ESMU1:" + edit.id() + ":" + edit.id() + ":settled"));
    replica.publish(forged);
    try { WorkspaceMarkdownUpdateJournal.inspect(replica.refresh(), N); fail(); }
    catch (IOException expected) {}
  }

  @Test public void reviewedProvenanceSettlementUnifiesReservationsAndRetainsAncestry() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var root = live(base, A, Set.of());
    var shared = new Memory();
    var replica = new WorkspaceReplica(new Memory(), shared);
    replica.publish(root);
    var initial = replica.refresh();
    var first = WorkspaceMarkdownProvenance.reserve(initial, inventory(), Map.of(), A, N, root.id());
    var second = WorkspaceMarkdownProvenance.reserve(initial, inventory(), Map.of(), B, N, root.id());
    var late = WorkspaceMarkdownProvenance.reserve(initial, inventory(), Map.of(), new UUID(0, 42), N, root.id());
    replica.publish(first);
    var exact = inventory(file(base));
    var proof = WorkspaceMarkdownProvenance.confirm(replica.refresh(), exact, Map.of(), A, N, root.id());
    replica.publish(proof);
    replica.publish(second);
    var conflict = replica.refresh();
    var heads = Set.of(proof.id(), second.id());
    var baseline = Map.of(N, root.id());
    assertTrue(WorkspaceMarkdownProvenance.inspect(conflict, N).conflict);
    for (var wrong : List.of(inventory(), inventory(file(note("Trip", "Title", "changed"))),
        inventory(file(base), file(note("Other", "Title", "base")))))
    {
      try { WorkspaceMarkdownProvenance.settle(conflict, wrong, baseline, A, N, root.id(), heads); fail(); }
      catch (IOException expected) {}
    }
    try { WorkspaceMarkdownProvenance.settle(conflict, exact, baseline, A, N, root.id(), Set.of(proof.id())); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownProvenance.settle(conflict, exact, Map.of(N, "a".repeat(64)), A, N, root.id(), heads); fail(); }
    catch (IOException expected) {}
    var settled = WorkspaceMarkdownProvenance.settle(conflict, exact, baseline, A, N, root.id(), heads);
    var equivalent = WorkspaceMarkdownProvenance.settle(conflict, exact, Map.of(), B, N, root.id(), heads);
    assertEquals(heads, settled.parents());
    replica.publish(settled);
    replica.publish(equivalent);
    var state = WorkspaceMarkdownProvenance.inspect(replica.refresh(), N);
    assertFalse(state.conflict);
    assertTrue(state.verified);
    assertTrue(Set.of(settled.id(), equivalent.id()).contains(state.proof.id()));
    var other = new WorkspaceReplica(new Memory(), shared);
    assertEquals(WorkspaceMarkdownInventory.Action.RECOVERABLE, action(exact, other, Map.of()));
    assertNull(WorkspaceMarkdownProvenance.confirm(other.refresh(), exact, Map.of(), B, N, root.id()));
    assertEquals(WorkspaceMarkdownInventory.Action.RESERVED, action(inventory(), other, Map.of()));
    var changed = note("Trip", "Title", "new body");
    var edit = live(changed, A, Set.of(root.id()));
    replica.publish(edit);
    var files = inventory(file(changed));
    var observation = WorkspaceMarkdownProvenance.advance(replica.refresh(), files, baseline, A, N, edit.id());
    assertEquals(Set.of(state.proof.id()), observation.parents());
    replica.publish(observation);
    assertEquals(edit.id(), WorkspaceMarkdownProvenance.inspect(replica.refresh(), N).head);
    replica.publish(late);
    var lateConflict = replica.refresh();
    assertTrue(WorkspaceMarkdownProvenance.inspect(lateConflict, N).conflict);
    var again = WorkspaceMarkdownProvenance.settle(lateConflict, files, baseline, A, N, edit.id(),
        lateConflict.history(WorkspaceMarkdownProvenance.objectId(N), WorkspaceMarkdownProvenance.KIND).headIds());
    replica.publish(again);
    assertEquals(again.id(), WorkspaceMarkdownProvenance.inspect(replica.refresh(), N).proof.id());
    assertEquals(root.id(), baseline.get(N));
  }

  @Test public void provenanceSettlementRequiresMergedNoteAndMatchingActualFile() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var other = new WorkspaceReplica(new Memory(), new Memory());
    for (var record : replica.refresh().revisionsFor(WorkspaceMarkdownProvenance.objectId(N),
        WorkspaceMarkdownProvenance.KIND)) other.publish(record);
    other.publish(root);
    var baseline = Map.of(N, root.id());
    var a = note("Trip", "Title", "A");
    var b = note("Trip", "Title", "B");
    var editA = live(a, A, Set.of(root.id()));
    var editB = live(b, B, Set.of(root.id()));
    replica.publish(editA);
    other.publish(editB);
    var proofA = WorkspaceMarkdownProvenance.advance(replica.refresh(), inventory(file(a)), baseline, A, N, editA.id());
    var proofB = WorkspaceMarkdownProvenance.advance(other.refresh(), inventory(file(b)), baseline, B, N, editB.id());
    replica.publish(proofA);
    replica.publish(editB);
    replica.publish(proofB);
    var heads = Set.of(proofA.id(), proofB.id());
    try { WorkspaceMarkdownProvenance.settle(replica.refresh(), inventory(file(a)), baseline, A, N, editA.id(), heads); fail(); }
    catch (IOException expected) {}
    var merged = note("Trip", "Title", "merged");
    var merge = live(merged, A, Set.of(editA.id(), editB.id()));
    replica.publish(merge);
    assertTrue(WorkspaceMarkdownProvenance.inspect(replica.refresh(), N).conflict);
    try { WorkspaceMarkdownProvenance.settle(replica.refresh(), inventory(file(a)), baseline, A, N, merge.id(), heads); fail(); }
    catch (IOException expected) {}
    var settlement = WorkspaceMarkdownProvenance.settle(replica.refresh(), inventory(file(merged)),
        baseline, A, N, merge.id(), heads);
    replica.publish(settlement);
    assertEquals(merge.id(), WorkspaceMarkdownProvenance.inspect(replica.refresh(), N).head);
    assertEquals(Map.of(N, merge.id()), inventory(file(merged)).acknowledgeExact(replica.refresh(),
        baseline, Map.of(N, merge.id())));
  }

  @Test public void provenanceSettlementCannotBypassPendingUpdate() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var root = live(base, A, Set.of());
    var replica = new WorkspaceReplica(new Memory(), new Memory());
    replica.publish(root);
    var initial = replica.refresh();
    var first = WorkspaceMarkdownProvenance.reserve(initial, inventory(), Map.of(), A, N, root.id());
    var second = WorkspaceMarkdownProvenance.reserve(initial, inventory(), Map.of(), B, N, root.id());
    replica.publish(first);
    var proof = WorkspaceMarkdownProvenance.confirm(replica.refresh(), inventory(file(base)), Map.of(), A, N, root.id());
    replica.publish(proof);
    var desired = note("Trip", "Title", "new body");
    var edit = live(desired, B, Set.of(root.id()));
    replica.publish(edit);
    var baseline = Map.of(N, root.id());
    var plan = WorkspaceMarkdownUpdate.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    replica.publish(WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, A));
    replica.publish(second);
    try { WorkspaceMarkdownProvenance.settle(replica.refresh(), inventory(file(desired)), baseline,
        A, N, edit.id(), Set.of(proof.id(), second.id())); fail(); }
    catch (IOException expected) {}
  }

  @Test public void pendingRecoveryRetainsConfirmedOriginalAndAllowsNewIntent() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var desired = note("Trip", "Title", "new body");
    var edit = live(desired, B, Set.of(root.id()));
    replica.publish(edit);
    var plan = WorkspaceMarkdownUpdate.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    var initial = replica.refresh();
    var first = WorkspaceMarkdownUpdateJournal.begin(initial, plan, A);
    var second = WorkspaceMarkdownUpdateJournal.begin(initial, plan, B);
    replica.publish(first);
    replica.publish(second);
    var conflict = replica.refresh();
    var heads = Set.of(first.id(), second.id());
    var review = WorkspaceMarkdownPendingRecovery.prepare(conflict, plan.before, baseline, N, root.id(), heads);
    assertEquals(2, review.artifacts.size());
    assertEquals(edit.id(), review.current);
    var observed = Map.of(first.id(), new WorkspaceMarkdownPendingRecovery.Observation(bytes(desired.text), null),
        second.id(), new WorkspaceMarkdownPendingRecovery.Observation(null, null));
    var receipt = WorkspaceMarkdownPendingRecovery.receipt(conflict, review, observed, A);
    var equivalent = WorkspaceMarkdownPendingRecovery.receipt(conflict, review, observed, B);
    assertEquals(heads, receipt.parents());
    replica.publish(receipt);
    replica.publish(equivalent);
    var recovered = replica.refresh();
    WorkspaceMarkdownUpdateJournal.requireIdle(recovered, N);
    assertEquals(root.id(), WorkspaceMarkdownUpdateJournal.inspect(recovered, N).head);
    assertEquals(root.id(), WorkspaceMarkdownProvenance.inspect(recovered, N).head);
    assertEquals(Set.of(edit.id()), recovered.history(N, WorkspaceNote.KIND).headIds());
    var retry = WorkspaceMarkdownUpdateJournal.begin(recovered, plan, A);
    assertEquals(Set.of(receipt.id(), equivalent.id()), retry.parents());
    assertFalse(WorkspaceMarkdownUpdateJournal.stageName(retry).equals(WorkspaceMarkdownUpdateJournal.stageName(first)));
    replica.publish(retry);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(replica.refresh(), N).pending);
    try { WorkspaceMarkdownPendingRecovery.receipt(replica.refresh(), review, observed, A); fail(); }
    catch (IOException expected) {}
    replica.publish(WorkspaceMarkdownUpdateJournal.begin(initial, plan, new UUID(0, 42)));
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(replica.refresh(), N).conflict);
  }

  @Test public void pendingRecoveryRequiresEveryExactArtifactAndNeverRegressesConfirmedFile() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var desired = note("Trip", "Title", "new body");
    var edit = live(desired, B, Set.of(root.id()));
    replica.publish(edit);
    var plan = WorkspaceMarkdownUpdate.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    var first = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, A);
    var second = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, B);
    replica.publish(first);
    replica.publish(second);
    var conflict = replica.refresh();
    var heads = Set.of(first.id(), second.id());
    var review = WorkspaceMarkdownPendingRecovery.prepare(conflict, plan.before, baseline, N, root.id(), heads);
    var absent = new WorkspaceMarkdownPendingRecovery.Observation(null, null);
    assertNotEquals(absent, new WorkspaceMarkdownPendingRecovery.Observation(new byte[0], null));
    for (var wrong : List.of(new WorkspaceMarkdownPendingRecovery.Observation(bytes("partial"), null),
        new WorkspaceMarkdownPendingRecovery.Observation(bytes(desired.text), bytes(base.text))))
    {
      try { WorkspaceMarkdownPendingRecovery.receipt(conflict, review,
          Map.of(first.id(), wrong, second.id(), absent), A); fail(); }
      catch (IOException expected) {}
    }
    try { WorkspaceMarkdownPendingRecovery.receipt(conflict, review, Map.of(first.id(), absent), A); fail(); }
    catch (IOException expected) {}
    for (var wrong : List.of(plan.after, plan.withoutOriginal))
    {
      try { WorkspaceMarkdownPendingRecovery.prepare(conflict, wrong, baseline, N, root.id(), heads); fail(); }
      catch (IOException expected) {}
    }
    replica.publish(WorkspaceMarkdownProvenance.advance(conflict, plan.after, baseline, A, N, edit.id()));
    var promoted = replica.refresh();
    var updated = WorkspaceMarkdownPendingRecovery.prepare(promoted, plan.after, baseline, N, edit.id(), heads);
    try { WorkspaceMarkdownPendingRecovery.receipt(promoted, updated, Map.of(first.id(),
        new WorkspaceMarkdownPendingRecovery.Observation(null, bytes(desired.text)), second.id(), absent), A); fail(); }
    catch (IOException expected) {}
    var receipt = WorkspaceMarkdownPendingRecovery.receipt(promoted, updated, Map.of(first.id(),
        new WorkspaceMarkdownPendingRecovery.Observation(null, bytes(base.text)), second.id(), absent), A);
    replica.publish(receipt);
    WorkspaceMarkdownUpdateJournal.requireIdle(replica.refresh(), N);
    assertEquals(edit.id(), WorkspaceMarkdownUpdateJournal.inspect(replica.refresh(), N).head);
    assertEquals(Map.of(N, edit.id()), plan.after.acknowledgeExact(replica.refresh(), baseline, Map.of(N, edit.id())));
  }

  @Test public void pendingRecoveryCanReconcileTerminalAndOutstandingBranchesWithoutFileWrites() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var edit = live(note("Trip", "Title", "new body"), B, Set.of(root.id()));
    replica.publish(edit);
    var plan = WorkspaceMarkdownUpdate.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    var first = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, A);
    var second = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), plan, B);
    replica.publish(first);
    var cancelled = WorkspaceMarkdownUpdateJournal.cancel(replica.refresh(), plan.before, baseline, N, first, A);
    replica.publish(cancelled);
    replica.publish(second);
    var snapshot = replica.refresh();
    var review = WorkspaceMarkdownPendingRecovery.prepare(snapshot, plan.before, baseline, N, root.id(),
        Set.of(cancelled.id(), second.id()));
    assertEquals(1, review.artifacts.size());
    assertEquals(second.id(), review.artifacts.get(0).intent.id());
    var receipt = WorkspaceMarkdownPendingRecovery.receipt(snapshot, review,
        Map.of(second.id(), new WorkspaceMarkdownPendingRecovery.Observation(null, null)), A);
    replica.publish(receipt);
    WorkspaceMarkdownUpdateJournal.requireIdle(replica.refresh(), N);
    assertEquals(root.id(), WorkspaceMarkdownProvenance.inspect(replica.refresh(), N).head);
    assertEquals(Set.of(edit.id()), replica.refresh().history(N, WorkspaceNote.KIND).headIds());
  }

  @Test public void missingFileRestoreRequiresPreviouslyConfirmedSoleLiveVersion() throws Exception
  {
    var base = note("Trip/Day", "Title", "# Вода\r\n");
    var root = live(base, A, Set.of());
    var replica = new WorkspaceReplica(new Memory(), new Memory());
    replica.publish(root);
    var baseline = Map.of(N, root.id());
    try { WorkspaceMarkdownRestore.prepare(replica.refresh(), inventory(), baseline, N, root.id()); fail(); }
    catch (IOException expected) {}
    var reserved = WorkspaceMarkdownProvenance.reserve(replica.refresh(), inventory(), Map.of(), A, N, root.id());
    replica.publish(reserved);
    try { WorkspaceMarkdownRestore.prepare(replica.refresh(), inventory(), baseline, N, root.id()); fail(); }
    catch (IOException expected) {}
    replica.publish(WorkspaceMarkdownProvenance.confirm(replica.refresh(), inventory(file(base)), Map.of(), A, N, root.id()));
    var snapshot = replica.refresh();
    var ordinary = new WorkspaceMarkdownInventory.FileEntry("Trip", "ordinary.md", bytes("unchanged"));
    var missing = inventory(ordinary);
    var plan = WorkspaceMarkdownRestore.prepare(snapshot, missing, baseline, N, root.id());
    assertArrayEquals(base.encode(), plan.note.encode());
    assertTrue(plan.before.sameFiles(missing));
    assertTrue(plan.after.sameFiles(inventory(ordinary, file(base))));
    assertEquals(plan.reviewId, WorkspaceMarkdownRestore.prepare(snapshot, missing, Map.of(), N, root.id()).reviewId);
    for (var wrong : List.of(inventory(file(base)), inventory(file(note("Elsewhere", "Moved", base.text)))))
    {
      try { WorkspaceMarkdownRestore.prepare(snapshot, wrong, baseline, N, root.id()); fail(); }
      catch (IOException expected) {}
    }
    try { WorkspaceMarkdownRestore.prepare(snapshot, missing, Map.of(N, "a".repeat(64)), N, root.id()); fail(); }
    catch (IOException expected) {}
    var newer = live(note(base.folder, base.title, "newer"), B, Set.of(root.id()));
    replica.publish(newer);
    try { WorkspaceMarkdownRestore.prepare(replica.refresh(), missing, baseline, N, root.id()); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownRestore.prepare(replica.refresh(), missing, baseline, N, newer.id()); fail(); }
    catch (IOException expected) {}
  }

  @Test public void missingFileRestorePhasesDistinguishEmptyAbsentAndPartial() throws Exception
  {
    var base = note("Trip", "Title", "body");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var snapshot = replica.refresh();
    var plan = WorkspaceMarkdownRestore.prepare(snapshot, inventory(), Map.of(), N, root.id());
    var first = WorkspaceMarkdownUpdateJournal.beginRestore(snapshot, N, A, root.id());
    var second = WorkspaceMarkdownUpdateJournal.beginRestore(snapshot, N, B, root.id());
    byte[] data = bytes(base.text);
    assertEquals(WorkspaceMarkdownRestore.Phase.ABSENT, WorkspaceMarkdownRestore.phase(null, null, null, base));
    assertEquals(WorkspaceMarkdownRestore.Phase.STAGED, WorkspaceMarkdownRestore.phase(null, data, null, base));
    assertEquals(WorkspaceMarkdownRestore.Phase.RESTORED, WorkspaceMarkdownRestore.phase(data, null, null, base));
    assertEquals(WorkspaceMarkdownRestore.Phase.INCOMPLETE, WorkspaceMarkdownRestore.phase(null, new byte[0], null, base));
    assertEquals(WorkspaceMarkdownRestore.Phase.AMBIGUOUS, WorkspaceMarkdownRestore.phase(data, data, null, base));
    assertEquals(WorkspaceMarkdownRestore.Phase.AMBIGUOUS, WorkspaceMarkdownRestore.phase(null, null, data, base));
    var blank = note("Trip", "Title", "");
    assertEquals(WorkspaceMarkdownRestore.Phase.STAGED, WorkspaceMarkdownRestore.phase(null, new byte[0], null, blank));
    assertEquals(WorkspaceMarkdownRestore.Phase.RESTORED, WorkspaceMarkdownRestore.phase(new byte[0], null, null, blank));
    var tokens = new java.util.HashSet<String>();
    for (var phase : WorkspaceMarkdownRestore.Phase.values())
    {
      assertTrue(tokens.add(WorkspaceMarkdownRestore.recoveryReview(plan, first, phase)));
      assertNotEquals(WorkspaceMarkdownRestore.recoveryReview(plan, first, phase),
          WorkspaceMarkdownRestore.recoveryReview(plan, second, phase));
    }
  }

  @Test public void missingFileRestoreJournalBlocksOtherOperationsAndRetainsHistory() throws Exception
  {
    var base = note("Trip", "Title", "body");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var initial = replica.refresh();
    var baseline = Map.of(N, root.id());
    var first = WorkspaceMarkdownUpdateJournal.beginRestore(initial, N, A, root.id());
    var second = WorkspaceMarkdownUpdateJournal.beginRestore(initial, N, B, root.id());
    replica.publish(first);
    var pending = replica.refresh();
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(pending, N).restoring);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(pending, N).pending);
    try { WorkspaceMarkdownUpdateJournal.requireIdle(pending, N); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownUpdateJournal.beginRestore(pending, N, B, root.id()); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownUpdate.recoveryPlan(pending, inventory(), baseline, N, first.id()); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownUpdateJournal.cancel(pending, inventory(file(base)), baseline, N, first, A); fail(); }
    catch (IOException expected) {}
    var recovered = WorkspaceMarkdownRestore.recover(pending, inventory(file(base)), baseline, N, first, root.id());
    assertTrue(recovered.before.sameFiles(inventory()));
    try { WorkspaceMarkdownUpdateJournal.finishRestore(pending, inventory(), baseline, N, first, A, root.id()); fail(); }
    catch (IOException expected) {}
    var done = WorkspaceMarkdownUpdateJournal.finishRestore(pending, recovered.after, baseline, N, first, A, root.id());
    var equivalent = WorkspaceMarkdownUpdateJournal.finishRestore(pending, recovered.after, Map.of(), N, first, B, root.id());
    replica.publish(done);
    replica.publish(equivalent);
    var verified = replica.refresh();
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, N);
    assertEquals(Set.of(root.id()), verified.history(N, WorkspaceNote.KIND).headIds());
    assertEquals(baseline, recovered.after.acknowledgeExact(verified, Map.of(), baseline));
    var retry = WorkspaceMarkdownUpdateJournal.beginRestore(verified, N, A, root.id());
    assertEquals(Set.of(done.id(), equivalent.id()), retry.parents());
    assertNotEquals(WorkspaceMarkdownUpdateJournal.stageName(first), WorkspaceMarkdownUpdateJournal.stageName(retry));
    replica.publish(second);
    var conflict = replica.refresh();
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(conflict, N).conflict);
    var recovery = WorkspaceMarkdownPendingRecovery.prepare(conflict, recovered.after, baseline, N, root.id(),
        conflict.history(WorkspaceMarkdownUpdateJournal.objectId(N), WorkspaceMarkdownUpdateJournal.KIND).headIds());
    assertEquals(1, recovery.artifacts.size());
    assertEquals(second.id(), recovery.artifacts.get(0).intent.id());
    var receipt = WorkspaceMarkdownPendingRecovery.receipt(conflict, recovery,
        Map.of(second.id(), new WorkspaceMarkdownPendingRecovery.Observation(null, null)), A);
    replica.publish(receipt);
    WorkspaceMarkdownUpdateJournal.requireIdle(replica.refresh(), N);
  }

  @Test public void cancelMissingRestoreRetainsStageAndAllowsDistinctNewAttempt() throws Exception
  {
    var base = note("Trip", "Title", "body");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var first = WorkspaceMarkdownUpdateJournal.beginRestore(replica.refresh(), N, A, root.id());
    replica.publish(first);
    var pending = replica.refresh();
    assertFalse(WorkspaceMarkdownRestore.canResume(WorkspaceMarkdownRestore.Phase.INCOMPLETE));
    assertTrue(WorkspaceMarkdownRestore.canCancel(WorkspaceMarkdownRestore.Phase.INCOMPLETE));
    assertFalse(WorkspaceMarkdownRestore.canCancel(WorkspaceMarkdownRestore.Phase.RESTORED));
    assertFalse(WorkspaceMarkdownRestore.canCancel(WorkspaceMarkdownRestore.Phase.AMBIGUOUS));
    try { WorkspaceMarkdownUpdateJournal.cancelRestore(pending, inventory(file(base)),
        baseline, N, first, A, root.id()); fail(); }
    catch (IOException expected) {}
    var cancelled = WorkspaceMarkdownUpdateJournal.cancelRestore(pending, inventory(),
        baseline, N, first, A, root.id());
    var equivalent = WorkspaceMarkdownUpdateJournal.cancelRestore(pending, inventory(),
        baseline, N, first, B, root.id());
    replica.publish(cancelled);
    replica.publish(equivalent);
    var verified = replica.refresh();
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, N);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(verified, N).cancelled);
    assertEquals(root.id(), WorkspaceMarkdownProvenance.inspect(verified, N).head);
    var retry = WorkspaceMarkdownUpdateJournal.beginRestore(verified, N, A, root.id());
    assertEquals(Set.of(cancelled.id(), equivalent.id()), retry.parents());
    assertNotEquals(WorkspaceMarkdownUpdateJournal.stageName(first), WorkspaceMarkdownUpdateJournal.stageName(retry));
  }

  @Test public void reviewedMarkdownMovePreservesIdentityAndOtherFiles() throws Exception
  {
    var base = note("Trip/Day", "Title", "# Вода\r\n![photo](img.jpg)");
    var desired = note("Other/Night", "Renamed", base.text + "\nNew");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var edit = live(desired, B, Set.of(root.id()));
    replica.publish(edit);
    var ordinary = new WorkspaceMarkdownInventory.FileEntry("Trip", "ordinary.md", bytes("unchanged"));
    var files = inventory(file(base), ordinary);
    var plan = WorkspaceMarkdownMove.prepare(replica.refresh(), files, baseline, N, edit.id());
    assertArrayEquals(base.encode(), plan.previous.encode());
    assertArrayEquals(desired.encode(), plan.desired.encode());
    assertEquals(N, plan.desired.id);
    assertTrue(plan.before.sameFiles(files));
    assertTrue(plan.withoutOriginal.sameFiles(inventory(ordinary)));
    assertTrue(plan.after.sameFiles(inventory(file(desired), ordinary)));
    for (var wrong : List.of(inventory(), inventory(file(desired)),
        inventory(file(base), file(desired)),
        inventory(file(note(base.folder, base.title, "external change")))))
    {
      try { WorkspaceMarkdownMove.prepare(replica.refresh(), wrong, baseline, N, edit.id()); fail(); }
      catch (IOException expected) {}
    }
    try { WorkspaceMarkdownMove.prepare(replica.refresh(), files, Map.of(), N, edit.id()); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownMove.prepare(replica.refresh(), files, baseline, N, root.id()); fail(); }
    catch (IOException expected) {}
    for (var invalid : List.of(note(base.folder, "title", base.text),
        note("trip/Other", "Renamed", base.text), note(base.folder, base.title, "body only")))
    {
      try { WorkspaceMarkdownMove.requireDistinctPaths(base, invalid); fail(); }
      catch (IOException expected) {}
    }
    WorkspaceMarkdownMove.requireDistinctPaths(base, note(base.folder, "Another title", base.text));
    WorkspaceMarkdownMove.requireDistinctPaths(base, note("Other", base.title, base.text));
  }

  @Test public void markdownMoveRecoveryDistinguishesOriginalAndDestinationEvenWithIdenticalBody() throws Exception
  {
    var base = note("Trip", "Title", "body");
    var desired = note("Trip", "Renamed", base.text);
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var edit = live(desired, B, Set.of(root.id()));
    replica.publish(edit);
    var snapshot = replica.refresh();
    var plan = WorkspaceMarkdownMove.prepare(snapshot, inventory(file(base)), baseline, N, edit.id());
    var intent = WorkspaceMarkdownUpdateJournal.beginMove(snapshot, plan, A);
    var competing = WorkspaceMarkdownUpdateJournal.beginMove(snapshot, plan, B);
    byte[] data = bytes(base.text);
    assertEquals(WorkspaceMarkdownUpdate.Phase.INITIAL,
        WorkspaceMarkdownMove.phase(data, null, null, null, plan));
    assertEquals(WorkspaceMarkdownUpdate.Phase.STAGED,
        WorkspaceMarkdownMove.phase(data, null, data, null, plan));
    assertEquals(WorkspaceMarkdownUpdate.Phase.STAGE_INCOMPLETE,
        WorkspaceMarkdownMove.phase(data, null, bytes("partial"), null, plan));
    assertEquals(WorkspaceMarkdownUpdate.Phase.BACKED_UP,
        WorkspaceMarkdownMove.phase(null, null, data, data, plan));
    assertEquals(WorkspaceMarkdownUpdate.Phase.BACKUP_ONLY,
        WorkspaceMarkdownMove.phase(null, null, null, data, plan));
    assertEquals(WorkspaceMarkdownUpdate.Phase.PROMOTED,
        WorkspaceMarkdownMove.phase(null, data, null, data, plan));
    assertEquals(WorkspaceMarkdownUpdate.Phase.AMBIGUOUS,
        WorkspaceMarkdownMove.phase(data, data, null, data, plan));
    assertEquals(WorkspaceMarkdownUpdate.Phase.AMBIGUOUS,
        WorkspaceMarkdownMove.phase(null, data, data, data, plan));
    assertEquals(WorkspaceMarkdownUpdate.Phase.AMBIGUOUS,
        WorkspaceMarkdownMove.phase(null, data, null, null, plan));
    var tokens = new java.util.HashSet<String>();
    for (var phase : WorkspaceMarkdownUpdate.Phase.values())
    {
      assertTrue(tokens.add(WorkspaceMarkdownMove.recoveryReview(plan, intent, phase)));
      assertNotEquals(WorkspaceMarkdownMove.recoveryReview(plan, intent, phase),
          WorkspaceMarkdownMove.recoveryReview(plan, competing, phase));
    }
  }

  @Test public void markdownMoveJournalRequiresVerifiedDestinationAndAllowsCancelledRetry() throws Exception
  {
    var base = note("Trip", "Title", "body");
    var desired = note("Other", "Title", "new body");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var edit = live(desired, B, Set.of(root.id()));
    replica.publish(edit);
    var plan = WorkspaceMarkdownMove.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    var first = WorkspaceMarkdownUpdateJournal.beginMove(replica.refresh(), plan, A);
    var competing = WorkspaceMarkdownUpdateJournal.beginMove(replica.refresh(), plan, B);
    replica.publish(first);
    var pending = replica.refresh();
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(pending, N).moving);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(pending, N).pending);
    try { WorkspaceMarkdownUpdateJournal.requireIdle(pending, N); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownUpdate.recoveryPlan(pending, plan.before, baseline, N, first.id()); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownUpdateJournal.cancel(pending, plan.before, baseline, N, first, A); fail(); }
    catch (IOException expected) {}
    for (var observed : List.of(plan.before, plan.withoutOriginal, plan.after))
    {
      var recovered = WorkspaceMarkdownMove.recover(pending, observed, baseline, N, first, edit.id());
      assertTrue(recovered.before.sameFiles(plan.before));
      assertTrue(recovered.after.sameFiles(plan.after));
    }
    try { WorkspaceMarkdownUpdateJournal.finishMove(pending, plan.after, baseline, N, first, A, edit.id()); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownUpdateJournal.cancelMove(pending, plan.withoutOriginal, baseline, N, first, A, edit.id()); fail(); }
    catch (IOException expected) {}
    var cancelled = WorkspaceMarkdownUpdateJournal.cancelMove(pending, plan.before, baseline, N, first, A, edit.id());
    replica.publish(cancelled);
    var retry = WorkspaceMarkdownUpdateJournal.beginMove(replica.refresh(), plan, A);
    assertEquals(Set.of(cancelled.id()), retry.parents());
    assertNotEquals(WorkspaceMarkdownUpdateJournal.stageName(first), WorkspaceMarkdownUpdateJournal.stageName(retry));
    replica.publish(retry);
    replica.publish(WorkspaceMarkdownProvenance.advance(replica.refresh(), plan.after, baseline, A, N, edit.id()));
    var observed = replica.refresh();
    try { WorkspaceMarkdownUpdateJournal.cancelMove(observed, plan.before, baseline, N, retry, A, edit.id()); fail(); }
    catch (IOException expected) {}
    var done = WorkspaceMarkdownUpdateJournal.finishMove(observed, plan.after, baseline, N, retry, A, edit.id());
    var equivalent = WorkspaceMarkdownUpdateJournal.finishMove(observed, plan.after, baseline, N, retry, B, edit.id());
    replica.publish(done);
    replica.publish(equivalent);
    var verified = replica.refresh();
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, N);
    assertEquals(Set.of(edit.id()), verified.history(N, WorkspaceNote.KIND).headIds());
    assertEquals(Map.of(N, edit.id()), plan.after.acknowledgeExact(verified, baseline, Map.of(N, edit.id())));
    replica.publish(competing);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(replica.refresh(), N).conflict);
    var conflict = replica.refresh();
    var recovery = WorkspaceMarkdownPendingRecovery.prepare(conflict, plan.after, baseline, N, edit.id(),
        conflict.history(WorkspaceMarkdownUpdateJournal.objectId(N), WorkspaceMarkdownUpdateJournal.KIND).headIds());
    assertEquals(1, recovery.artifacts.size());
    assertTrue(recovery.artifacts.get(0).oldPathAbsent);
    assertEquals(competing.id(), recovery.artifacts.get(0).intent.id());
    var receipt = WorkspaceMarkdownPendingRecovery.receipt(conflict, recovery,
        Map.of(competing.id(), new WorkspaceMarkdownPendingRecovery.Observation(null, null)), A);
    replica.publish(receipt);
    WorkspaceMarkdownUpdateJournal.requireIdle(replica.refresh(), N);
  }

  @Test public void reviewedMarkdownDeletionNeedsAnExactFileAndSoleDescendantTombstone() throws Exception
  {
    var base = note("Trip/Day", "Title", "# Вода\r\n");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var ordinary = new WorkspaceMarkdownInventory.FileEntry("Trip", "ordinary.md", bytes("unchanged"));
    var files = inventory(file(base), ordinary);
    try { WorkspaceMarkdownDelete.prepare(replica.refresh(), files, baseline, N, root.id()); fail(); }
    catch (IOException expected) {}
    var tomb = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(root.id()), true, new byte[0]);
    replica.publish(tomb);
    var snapshot = replica.refresh();
    var plan = WorkspaceMarkdownDelete.prepare(snapshot, files, baseline, N, tomb.id());
    assertArrayEquals(base.encode(), plan.previous.encode());
    assertTrue(plan.before.sameFiles(files));
    assertTrue(plan.after.sameFiles(inventory(ordinary)));
    for (var wrong : List.of(inventory(ordinary), inventory(file(base), file(note("Elsewhere", base.title, base.text))),
        inventory(file(note(base.folder, base.title, "independent edit"))),
        inventory(file(note("Elsewhere", base.title, base.text)))))
    {
      try { WorkspaceMarkdownDelete.prepare(snapshot, wrong, baseline, N, tomb.id()); fail(); }
      catch (IOException expected) {}
    }
    try { WorkspaceMarkdownDelete.prepare(snapshot, files, Map.of(), N, tomb.id()); fail(); }
    catch (IOException expected) {}
    replica.publish(live(note(base.folder, base.title, "competing"), A, Set.of(root.id())));
    try { WorkspaceMarkdownDelete.prepare(replica.refresh(), files, baseline, N, tomb.id()); fail(); }
    catch (IOException expected) {}
  }

  @Test public void markdownDeletionPhasesRequireExactRetainedBackupAndNeverTreatAbsenceAsSuccess() throws Exception
  {
    var base = note("Trip", "Title", "body");
    byte[] data = bytes(base.text);
    assertEquals(WorkspaceMarkdownDelete.Phase.ORIGINAL, WorkspaceMarkdownDelete.phase(data, null, null, base));
    assertEquals(WorkspaceMarkdownDelete.Phase.RETIRED, WorkspaceMarkdownDelete.phase(null, data, null, base));
    assertEquals(WorkspaceMarkdownDelete.Phase.AMBIGUOUS, WorkspaceMarkdownDelete.phase(null, null, null, base));
    assertEquals(WorkspaceMarkdownDelete.Phase.AMBIGUOUS, WorkspaceMarkdownDelete.phase(data, data, null, base));
    assertEquals(WorkspaceMarkdownDelete.Phase.AMBIGUOUS, WorkspaceMarkdownDelete.phase(null, bytes("wrong"), null, base));
    assertEquals(WorkspaceMarkdownDelete.Phase.AMBIGUOUS, WorkspaceMarkdownDelete.phase(data, null, new byte[0], base));
    var blank = note("Trip", "Title", "");
    assertEquals(WorkspaceMarkdownDelete.Phase.ORIGINAL, WorkspaceMarkdownDelete.phase(new byte[0], null, null, blank));
    assertEquals(WorkspaceMarkdownDelete.Phase.RETIRED, WorkspaceMarkdownDelete.phase(null, new byte[0], null, blank));
    assertEquals(WorkspaceMarkdownDelete.Phase.AMBIGUOUS, WorkspaceMarkdownDelete.phase(null, null, null, blank));
  }

  @Test public void markdownDeletionReceiptDistinguishesRetirementFromMissingFileAndPreservesHistory() throws Exception
  {
    var base = note("Trip", "Title", "body");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var tomb = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(root.id()), true, new byte[0]);
    replica.publish(tomb);
    var snapshot = replica.refresh();
    var plan = WorkspaceMarkdownDelete.prepare(snapshot, inventory(file(base)), baseline, N, tomb.id());
    assertEquals(WorkspaceMarkdownInventory.Action.MISSING, action(plan.after, replica, baseline));
    var first = WorkspaceMarkdownUpdateJournal.beginDelete(snapshot, plan, A);
    var competing = WorkspaceMarkdownUpdateJournal.beginDelete(snapshot, plan, B);
    replica.publish(first);
    var pending = replica.refresh();
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(pending, N).deleting);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(pending, N).pending);
    try { WorkspaceMarkdownUpdateJournal.requireIdle(pending, N); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownUpdateJournal.finishDelete(pending, plan.before, baseline, N, first, A, tomb.id()); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownUpdateJournal.cancelDelete(pending, plan.after, baseline, N, first, A, tomb.id()); fail(); }
    catch (IOException expected) {}
    var cancel = WorkspaceMarkdownUpdateJournal.cancelDelete(pending, plan.before, baseline, N, first, A, tomb.id());
    replica.publish(cancel);
    var retry = WorkspaceMarkdownUpdateJournal.beginDelete(replica.refresh(), plan, A);
    assertEquals(Set.of(cancel.id()), retry.parents());
    assertNotEquals(WorkspaceMarkdownUpdateJournal.backupName(first), WorkspaceMarkdownUpdateJournal.backupName(retry));
    replica.publish(retry);
    var recovered = WorkspaceMarkdownDelete.recover(replica.refresh(), plan.after, baseline, N, retry, tomb.id());
    assertTrue(recovered.before.sameFiles(plan.before));
    assertTrue(recovered.after.sameFiles(plan.after));
    var ready = replica.refresh();
    var done = WorkspaceMarkdownUpdateJournal.finishDelete(ready, plan.after, baseline, N, retry, A, tomb.id());
    var equivalent = WorkspaceMarkdownUpdateJournal.finishDelete(ready, plan.after, baseline, N, retry, B, tomb.id());
    replica.publish(done);
    replica.publish(equivalent);
    var verified = replica.refresh();
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, N);
    assertEquals(WorkspaceMarkdownInventory.Action.RETIRED, action(plan.after, replica, baseline));
    assertEquals(WorkspaceMarkdownInventory.Action.RETIRED, action(plan.after, replica, Map.of()));
    assertEquals(WorkspaceMarkdownInventory.Action.CONFLICT, action(plan.before, replica, baseline));
    assertEquals(root.id(), WorkspaceMarkdownProvenance.inspect(verified, N).head);
    assertEquals(Set.of(tomb.id()), verified.history(N, WorkspaceNote.KIND).headIds());
    try { WorkspaceMarkdownDelete.prepare(verified, plan.before, baseline, N, tomb.id()); fail(); }
    catch (IOException expected) {}
    replica.publish(competing);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(replica.refresh(), N).conflict);
    assertNotEquals(WorkspaceMarkdownInventory.Action.RETIRED, action(plan.after, replica, baseline));
  }

  @Test public void competingRestoresRequireExistingExactFileAndNoBackup() throws Exception
  {
    var base = note("Trip/Day", "Title", "body");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var first = WorkspaceMarkdownUpdateJournal.beginRestore(replica.refresh(), N, A, root.id());
    var second = WorkspaceMarkdownUpdateJournal.beginRestore(replica.refresh(), N, B, root.id());
    replica.publish(first);
    replica.publish(second);
    var conflict = replica.refresh();
    var heads = Set.of(first.id(), second.id());
    try { WorkspaceMarkdownPendingRecovery.prepare(conflict, inventory(), baseline, N, root.id(), heads); fail(); }
    catch (IOException expected) {}
    var review = WorkspaceMarkdownPendingRecovery.prepare(conflict, inventory(file(base)), baseline, N, root.id(), heads);
    assertEquals(2, review.artifacts.size());
    for (var artifact : review.artifacts)
    {
      assertEquals(base.folder, artifact.folder);
      assertEquals(base.folder, artifact.stageFolder);
      assertFalse(artifact.oldPathAbsent);
      assertFalse(artifact.newPathAbsent);
    }
    var absent = new WorkspaceMarkdownPendingRecovery.Observation(null, null);
    for (var wrong : List.of(new WorkspaceMarkdownPendingRecovery.Observation(bytes("partial"), null),
        new WorkspaceMarkdownPendingRecovery.Observation(null, bytes(base.text))))
    {
      try { WorkspaceMarkdownPendingRecovery.receipt(conflict, review,
          Map.of(first.id(), wrong, second.id(), absent), A); fail(); }
      catch (IOException expected) {}
    }
    var receipt = WorkspaceMarkdownPendingRecovery.receipt(conflict, review, Map.of(first.id(),
        new WorkspaceMarkdownPendingRecovery.Observation(bytes(base.text), null), second.id(), absent), A);
    assertEquals(heads, receipt.parents());
    replica.publish(receipt);
    WorkspaceMarkdownUpdateJournal.requireIdle(replica.refresh(), N);
    assertEquals(root.id(), WorkspaceMarkdownProvenance.inspect(replica.refresh(), N).head);
    var retry = WorkspaceMarkdownUpdateJournal.beginRestore(replica.refresh(), N, A, root.id());
    assertEquals(Set.of(receipt.id()), retry.parents());
    assertNotEquals(WorkspaceMarkdownUpdateJournal.stageName(first), WorkspaceMarkdownUpdateJournal.stageName(retry));
  }

  @Test public void competingMovesReviewBothPathsAndRejectUnexpectedBackupBeforePromotion() throws Exception
  {
    var base = note("Trip", "Title", "old");
    var desired = note("Other", "New", "new");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var edit = live(desired, B, Set.of(root.id()));
    replica.publish(edit);
    var move = WorkspaceMarkdownMove.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    var first = WorkspaceMarkdownUpdateJournal.beginMove(replica.refresh(), move, A);
    var second = WorkspaceMarkdownUpdateJournal.beginMove(replica.refresh(), move, B);
    replica.publish(first);
    replica.publish(second);
    var snapshot = replica.refresh();
    var heads = Set.of(first.id(), second.id());
    var old = WorkspaceMarkdownPendingRecovery.prepare(snapshot, move.before, baseline, N, root.id(), heads);
    for (var artifact : old.artifacts)
    {
      assertEquals(base.folder, artifact.folder);
      assertEquals(desired.folder, artifact.stageFolder);
      assertEquals(move.oldName, artifact.oldName);
      assertEquals(move.newName, artifact.newName);
      assertTrue(artifact.newPathAbsent);
      assertFalse(artifact.oldPathAbsent);
    }
    var absent = new WorkspaceMarkdownPendingRecovery.Observation(null, null);
    try { WorkspaceMarkdownPendingRecovery.receipt(snapshot, old, Map.of(first.id(),
        new WorkspaceMarkdownPendingRecovery.Observation(bytes(desired.text), bytes(base.text)), second.id(), absent), A); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownPendingRecovery.prepare(snapshot, inventory(file(base), file(desired)),
        baseline, N, root.id(), heads); fail(); }
    catch (IOException expected) {}
    var cancelled = WorkspaceMarkdownPendingRecovery.receipt(snapshot, old, Map.of(first.id(),
        new WorkspaceMarkdownPendingRecovery.Observation(bytes(desired.text), null), second.id(), absent), A);
    // Observe the other possible outcome without publishing the old receipt.
    replica.publish(WorkspaceMarkdownProvenance.advance(snapshot, move.after, baseline, A, N, edit.id()));
    var promoted = replica.refresh();
    try { WorkspaceMarkdownPendingRecovery.receipt(promoted, old, Map.of(first.id(), absent, second.id(), absent), A); fail(); }
    catch (IOException expected) {}
    var next = WorkspaceMarkdownPendingRecovery.prepare(promoted, move.after, baseline, N, edit.id(), heads);
    for (var artifact : next.artifacts)
    {
      assertFalse(artifact.newPathAbsent);
      assertTrue(artifact.oldPathAbsent);
    }
    try { WorkspaceMarkdownPendingRecovery.receipt(promoted, next, Map.of(first.id(),
        new WorkspaceMarkdownPendingRecovery.Observation(null, bytes("wrong")), second.id(), absent), A); fail(); }
    catch (IOException expected) {}
    var receipt = WorkspaceMarkdownPendingRecovery.receipt(promoted, next, Map.of(first.id(),
        new WorkspaceMarkdownPendingRecovery.Observation(null, bytes(base.text)), second.id(), absent), A);
    assertNotEquals(cancelled.id(), receipt.id());
    replica.publish(receipt);
    WorkspaceMarkdownUpdateJournal.requireIdle(replica.refresh(), N);
    assertEquals(edit.id(), WorkspaceMarkdownProvenance.inspect(replica.refresh(), N).head);
    assertEquals(Map.of(N, edit.id()), move.after.acknowledgeExact(replica.refresh(), baseline, Map.of(N, edit.id())));
  }

  @Test public void competingDeletionsRequireActualOriginalOrExactRetainedBackup() throws Exception
  {
    var base = note("Trip", "Title", "body");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var tomb = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(root.id()), true, new byte[0]);
    replica.publish(tomb);
    var plan = WorkspaceMarkdownDelete.prepare(replica.refresh(), inventory(file(base)), baseline, N, tomb.id());
    var first = WorkspaceMarkdownUpdateJournal.beginDelete(replica.refresh(), plan, A);
    var second = WorkspaceMarkdownUpdateJournal.beginDelete(replica.refresh(), plan, B);
    var late = WorkspaceMarkdownUpdateJournal.beginDelete(replica.refresh(), plan, new UUID(0, 42));
    replica.publish(first);
    replica.publish(second);
    var conflict = replica.refresh();
    var heads = Set.of(first.id(), second.id());
    var absent = new WorkspaceMarkdownPendingRecovery.Observation(null, null);
    var backup = new WorkspaceMarkdownPendingRecovery.Observation(null, bytes(base.text));
    var allAbsent = Map.of(first.id(), absent, second.id(), absent);
    var original = WorkspaceMarkdownDelete.reviewConflict(conflict, plan.before, baseline, N, tomb.id(), heads);
    assertFalse(original.retired);
    try { WorkspaceMarkdownDelete.conflictReceipt(conflict, original, Map.of(first.id(), backup, second.id(), absent), A); fail(); }
    catch (IOException expected) {}
    var cancelled = WorkspaceMarkdownDelete.conflictReceipt(conflict, original, allAbsent, A);
    var retired = WorkspaceMarkdownDelete.reviewConflict(conflict, plan.after, baseline, N, tomb.id(), heads);
    assertTrue(retired.retired);
    try { WorkspaceMarkdownDelete.conflictReceipt(conflict, retired, allAbsent, A); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownDelete.conflictReceipt(conflict, retired, Map.of(first.id(), backup), A); fail(); }
    catch (IOException expected) {}
    for (var wrong : List.of(new WorkspaceMarkdownPendingRecovery.Observation(null, bytes("wrong")),
        new WorkspaceMarkdownPendingRecovery.Observation(bytes("stage"), null)))
    {
      try { WorkspaceMarkdownDelete.conflictReceipt(conflict, retired, Map.of(first.id(), backup, second.id(), wrong), A); fail(); }
      catch (IOException expected) {}
    }
    var done = WorkspaceMarkdownDelete.conflictReceipt(conflict, retired, Map.of(first.id(), backup, second.id(), absent), A);
    assertNotEquals(cancelled.id(), done.id());
    assertEquals(heads, done.parents());
    replica.publish(done);
    WorkspaceMarkdownUpdateJournal.requireIdle(replica.refresh(), N);
    assertEquals(WorkspaceMarkdownInventory.Action.RETIRED, action(plan.after, replica, baseline));
    assertEquals(WorkspaceMarkdownInventory.Action.CONFLICT, action(plan.before, replica, baseline));
    replica.publish(late);
    var again = replica.refresh();
    var reviewed = WorkspaceMarkdownDelete.reviewConflict(again, plan.after, baseline, N, tomb.id(), Set.of(done.id(), late.id()));
    assertEquals(3, reviewed.intents.size());
    assertTrue(reviewed.completionRecorded);
    try { WorkspaceMarkdownDelete.reviewConflict(again, plan.before, baseline, N, tomb.id(), Set.of(done.id(), late.id())); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownDelete.conflictReceipt(again, retired, Map.of(first.id(), backup, second.id(), absent), A); fail(); }
    catch (IOException expected) {}
    var resolved = WorkspaceMarkdownDelete.conflictReceipt(again, reviewed,
        Map.of(first.id(), backup, second.id(), absent, late.id(), absent), A);
    replica.publish(resolved);
    WorkspaceMarkdownUpdateJournal.requireIdle(replica.refresh(), N);
    assertEquals(Set.of(tomb.id()), replica.refresh().history(N, WorkspaceNote.KIND).headIds());
    assertEquals(root.id(), WorkspaceMarkdownProvenance.inspect(replica.refresh(), N).head);
  }

  @Test public void competingDeletionCancellationAllowsDistinctRetryAndRetainsTombstone() throws Exception
  {
    var base = note("Trip", "Title", "");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var tomb = new WorkspaceRevision(N, B, WorkspaceNote.KIND, Set.of(root.id()), true, new byte[0]);
    replica.publish(tomb);
    var plan = WorkspaceMarkdownDelete.prepare(replica.refresh(), inventory(file(base)), baseline, N, tomb.id());
    var first = WorkspaceMarkdownUpdateJournal.beginDelete(replica.refresh(), plan, A);
    var second = WorkspaceMarkdownUpdateJournal.beginDelete(replica.refresh(), plan, B);
    replica.publish(first);
    replica.publish(second);
    var conflict = replica.refresh();
    var heads = Set.of(first.id(), second.id());
    var review = WorkspaceMarkdownDelete.reviewConflict(conflict, plan.before, baseline, N, tomb.id(), heads);
    var absent = new WorkspaceMarkdownPendingRecovery.Observation(null, null);
    var observed = Map.of(first.id(), absent, second.id(), absent);
    var cancelled = WorkspaceMarkdownDelete.conflictReceipt(conflict, review, observed, A);
    var equivalent = WorkspaceMarkdownDelete.conflictReceipt(conflict, review, observed, B);
    replica.publish(cancelled);
    replica.publish(equivalent);
    var verified = replica.refresh();
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, N);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(verified, N).cancelled);
    assertEquals(WorkspaceMarkdownInventory.Action.SHARED_DELETED, action(plan.before, replica, baseline));
    var retry = WorkspaceMarkdownUpdateJournal.beginDelete(verified, plan, A);
    assertEquals(Set.of(cancelled.id(), equivalent.id()), retry.parents());
    assertNotEquals(WorkspaceMarkdownUpdateJournal.backupName(first), WorkspaceMarkdownUpdateJournal.backupName(retry));
    replica.publish(retry);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(replica.refresh(), N).pending);
    assertEquals(Set.of(tomb.id()), replica.refresh().history(N, WorkspaceNote.KIND).headIds());
  }

  @Test public void jointSettlementReconcilesTerminalJournalsInRecoverableOrder() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var root = live(base, A, Set.of());
    var replica = new WorkspaceReplica(new Memory(), new Memory());
    replica.publish(root);
    var initial = replica.refresh();
    var first = WorkspaceMarkdownProvenance.reserve(initial, inventory(), Map.of(), A, N, root.id());
    var second = WorkspaceMarkdownProvenance.reserve(initial, inventory(), Map.of(), B, N, root.id());
    var late = WorkspaceMarkdownProvenance.reserve(initial, inventory(), Map.of(), new UUID(0, 42), N, root.id());
    replica.publish(first);
    replica.publish(WorkspaceMarkdownProvenance.confirm(replica.refresh(), inventory(file(base)), Map.of(), A, N, root.id()));
    var baseline = Map.of(N, root.id());
    var edit = live(note("Trip", "Title", "new body"), B, Set.of(root.id()));
    replica.publish(edit);
    var update = WorkspaceMarkdownUpdate.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    var intent = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), update, A);
    var competing = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), update, B);
    replica.publish(intent);
    var pending = replica.refresh();
    var cancel = WorkspaceMarkdownUpdateJournal.cancel(pending, update.before, baseline, N, intent, B);
    var observation = WorkspaceMarkdownProvenance.advance(pending, update.after, baseline, A, N, edit.id());
    replica.publish(observation);
    var done = WorkspaceMarkdownUpdateJournal.complete(replica.refresh(), update.after, baseline, N, intent, A);
    replica.publish(done);
    replica.publish(cancel);
    replica.publish(second);
    var conflict = replica.refresh();
    var proofs = Set.of(observation.id(), second.id());
    var operations = Set.of(done.id(), cancel.id());
    assertTrue(WorkspaceMarkdownProvenance.inspect(conflict, N).conflict);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(conflict, N).conflict);
    try { WorkspaceMarkdownProvenance.settle(conflict, update.after, baseline, A, N, edit.id(), proofs); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownUpdateJournal.settle(conflict, update.after, baseline, N, A, edit.id(), operations); fail(); }
    catch (IOException expected) {}
    for (var wrong : List.of(update.before, update.withoutOriginal))
    {
      try { WorkspaceMarkdownProvenance.reviewJointSettlement(conflict, wrong, baseline, A, N,
          edit.id(), proofs, operations); fail(); }
      catch (IOException expected) {}
    }
    try { WorkspaceMarkdownProvenance.reviewJointSettlement(conflict, update.after, baseline, A, N,
        edit.id(), Set.of(observation.id()), operations); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownProvenance.reviewJointSettlement(conflict, update.after, baseline, A, N,
        edit.id(), proofs, Set.of(done.id())); fail(); }
    catch (IOException expected) {}
    var review = WorkspaceMarkdownProvenance.reviewJointSettlement(conflict, update.after, baseline, A, N,
        edit.id(), proofs, operations);
    assertEquals(proofs, review.provenance.parents());
    assertEquals(operations, review.journal.parents());
    var other = WorkspaceMarkdownProvenance.reviewJointSettlement(conflict, update.after, Map.of(), A, N,
        edit.id(), proofs, operations);
    assertNotEquals(review.reviewId, other.reviewId);

    // Interrupted after the first publication: ordinary mutation stays blocked,
    // but exact terminal-only settlement can complete without recreating a file.
    replica.publish(review.provenance);
    var interrupted = replica.refresh();
    WorkspaceMarkdownProvenance.requireConfirmed(interrupted, N, edit.id());
    try { WorkspaceMarkdownUpdateJournal.requireIdle(interrupted, N); fail(); }
    catch (IOException expected) {}
    var finish = WorkspaceMarkdownUpdateJournal.settle(interrupted, update.after, baseline, N, A,
        edit.id(), operations);
    assertEquals(review.journal.id(), finish.id());
    replica.publish(finish);
    var verified = replica.refresh();
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, N);
    WorkspaceMarkdownProvenance.requireConfirmed(verified, N, edit.id());
    assertEquals(Set.of(edit.id()), verified.history(N, WorkspaceNote.KIND).headIds());
    assertEquals(root.id(), baseline.get(N));
    assertEquals(Map.of(N, edit.id()), update.after.acknowledgeExact(verified, baseline, Map.of(N, edit.id())));

    // A subsequently received branch cannot be silently incorporated.
    replica.publish(late);
    replica.publish(competing);
    var reopened = replica.refresh();
    assertTrue(WorkspaceMarkdownProvenance.inspect(reopened, N).conflict);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(reopened, N).conflict);
    try { WorkspaceMarkdownProvenance.reviewJointSettlement(reopened, update.after, baseline, A, N, edit.id(),
        reopened.history(WorkspaceMarkdownProvenance.objectId(N), WorkspaceMarkdownProvenance.KIND).headIds(),
        reopened.history(WorkspaceMarkdownUpdateJournal.objectId(N), WorkspaceMarkdownUpdateJournal.KIND).headIds()); fail(); }
    catch (IOException expected) {}
  }

  @Test public void jointPendingReviewVerifiesArtifactsWithoutPublishingAndCanResumeAfterFirstRecord() throws Exception
  {
    var base = note("Trip", "Title", "old");
    var desired = note("Trip", "Title", "new");
    var root = live(base, A, Set.of());
    var replica = new WorkspaceReplica(new Memory(), new Memory());
    replica.publish(root);
    var initial = replica.refresh();
    var reservation = WorkspaceMarkdownProvenance.reserve(initial, inventory(), Map.of(), A, N, root.id());
    var otherReservation = WorkspaceMarkdownProvenance.reserve(initial, inventory(), Map.of(), B, N, root.id());
    replica.publish(reservation);
    var confirmed = WorkspaceMarkdownProvenance.confirm(replica.refresh(), inventory(file(base)), Map.of(), A, N, root.id());
    replica.publish(confirmed);
    var baseline = Map.of(N, root.id());
    var edit = live(desired, B, Set.of(root.id()));
    replica.publish(edit);
    var update = WorkspaceMarkdownUpdate.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    var first = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), update, A);
    var second = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), update, B);
    var late = WorkspaceMarkdownUpdateJournal.begin(replica.refresh(), update, new UUID(0, 42));
    replica.publish(first);
    replica.publish(second);
    replica.publish(otherReservation);
    var conflict = replica.refresh();
    var proofs = Set.of(confirmed.id(), otherReservation.id());
    var operations = Set.of(first.id(), second.id());
    assertTrue(WorkspaceMarkdownProvenance.inspect(conflict, N).conflict);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(conflict, N).conflict);
    try { WorkspaceMarkdownPendingRecovery.prepare(conflict, update.after, baseline, N, edit.id(), operations); fail(); }
    catch (IOException expected) {}
    try { WorkspaceMarkdownProvenance.reviewJointSettlement(conflict, update.after, baseline, A, N,
        edit.id(), proofs, operations); fail(); }
    catch (IOException expected) {}
    for (var wrong : List.of(update.before, update.withoutOriginal))
    {
      try { WorkspaceMarkdownProvenance.prepareJointPending(conflict, wrong, baseline, A, N,
          edit.id(), proofs, operations); fail(); }
      catch (IOException expected) {}
    }
    try { WorkspaceMarkdownProvenance.prepareJointPending(conflict, update.after, baseline, A, N,
        edit.id(), proofs, Set.of(first.id())); fail(); }
    catch (IOException expected) {}
    var draft = WorkspaceMarkdownProvenance.prepareJointPending(conflict, update.after, baseline, A, N,
        edit.id(), proofs, operations);
    assertEquals(2, draft.pending.artifacts.size());
    var absent = new WorkspaceMarkdownPendingRecovery.Observation(null, null);
    var exact = new WorkspaceMarkdownPendingRecovery.Observation(null, bytes(base.text));
    var artifacts = Map.of(first.id(), exact, second.id(), absent);
    try { draft.review(Map.of(first.id(), exact), A); fail(); }
    catch (IOException expected) {}
    try { draft.review(Map.of(first.id(), new WorkspaceMarkdownPendingRecovery.Observation(null, bytes("wrong")),
        second.id(), absent), A); fail(); }
    catch (IOException expected) {}
    try { draft.review(artifacts, B); fail(); }
    catch (IOException expected) {}
    var review = draft.review(artifacts, A);
    assertEquals(proofs, review.provenance.parents());
    assertEquals(operations, review.journal.parents());
    assertNotEquals(review.reviewId, draft.review(Map.of(first.id(), absent, second.id(), absent), A).reviewId);
    assertEquals(proofs, replica.refresh().history(WorkspaceMarkdownProvenance.objectId(N),
        WorkspaceMarkdownProvenance.KIND).headIds());
    assertEquals(operations, replica.refresh().history(WorkspaceMarkdownUpdateJournal.objectId(N),
        WorkspaceMarkdownUpdateJournal.KIND).headIds());

    replica.publish(review.provenance);
    var interrupted = replica.refresh();
    WorkspaceMarkdownProvenance.requireConfirmed(interrupted, N, edit.id());
    try { WorkspaceMarkdownUpdateJournal.requireIdle(interrupted, N); fail(); }
    catch (IOException expected) {}
    var actual = WorkspaceMarkdownPendingRecovery.prepare(interrupted, update.after, baseline, N, edit.id(), operations);
    var receipt = WorkspaceMarkdownPendingRecovery.receipt(interrupted, actual, artifacts, A);
    assertEquals(review.journal.id(), receipt.id());
    replica.publish(receipt);
    var verified = replica.refresh();
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, N);
    WorkspaceMarkdownProvenance.requireConfirmed(verified, N, edit.id());
    assertEquals(root.id(), baseline.get(N));
    assertEquals(Set.of(edit.id()), verified.history(N, WorkspaceNote.KIND).headIds());
    assertEquals(Map.of(N, edit.id()), update.after.acknowledgeExact(verified, baseline, Map.of(N, edit.id())));
    replica.publish(late);
    assertTrue(WorkspaceMarkdownUpdateJournal.inspect(replica.refresh(), N).conflict);
  }

  @Test public void jointPendingReviewRejectsSinglePendingIntentAndDoesNotConfirmFile() throws Exception
  {
    var base = note("Trip", "Title", "old");
    var desired = note("Other", "Renamed", "new");
    var root = live(base, A, Set.of());
    var replica = new WorkspaceReplica(new Memory(), new Memory());
    replica.publish(root);
    var initial = replica.refresh();
    var reservation = WorkspaceMarkdownProvenance.reserve(initial, inventory(), Map.of(), A, N, root.id());
    var other = WorkspaceMarkdownProvenance.reserve(initial, inventory(), Map.of(), B, N, root.id());
    replica.publish(reservation);
    var proof = WorkspaceMarkdownProvenance.confirm(replica.refresh(), inventory(file(base)), Map.of(), A, N, root.id());
    replica.publish(proof);
    var baseline = Map.of(N, root.id());
    var edit = live(desired, B, Set.of(root.id()));
    replica.publish(edit);
    var move = WorkspaceMarkdownMove.prepare(replica.refresh(), inventory(file(base)), baseline, N, edit.id());
    var first = WorkspaceMarkdownUpdateJournal.beginMove(replica.refresh(), move, A);
    var second = WorkspaceMarkdownUpdateJournal.beginMove(replica.refresh(), move, B);
    replica.publish(first);
    replica.publish(other);
    var pending = replica.refresh();
    var proofs = Set.of(proof.id(), other.id());
    try { WorkspaceMarkdownProvenance.prepareJointPending(pending, move.after, baseline, A, N,
        edit.id(), proofs, Set.of(first.id())); fail(); }
    catch (IOException expected) {}
    replica.publish(second);
    var conflict = replica.refresh();
    var operations = Set.of(first.id(), second.id());
    var draft = WorkspaceMarkdownProvenance.prepareJointPending(conflict, move.after, baseline, A, N,
        edit.id(), proofs, operations);
    assertTrue(draft.pending.artifacts.get(0).oldPathAbsent);
    assertEquals(base.folder, draft.pending.artifacts.get(0).folder);
    assertEquals(desired.folder, draft.pending.artifacts.get(0).stageFolder);
    var absent = new WorkspaceMarkdownPendingRecovery.Observation(null, null);
    var exact = new WorkspaceMarkdownPendingRecovery.Observation(null, bytes(base.text));
    var reviewed = draft.review(Map.of(first.id(), exact, second.id(), absent), A);
    assertTrue(WorkspaceMarkdownProvenance.inspect(replica.refresh(), N).conflict);
    replica.publish(reviewed.provenance);
    var actual = replica.refresh();
    var prepared = WorkspaceMarkdownPendingRecovery.prepare(actual, move.after, baseline, N, edit.id(), operations);
    var receipt = WorkspaceMarkdownPendingRecovery.receipt(actual, prepared,
        Map.of(first.id(), exact, second.id(), absent), A);
    assertEquals(reviewed.journal.id(), receipt.id());
    replica.publish(receipt);
    WorkspaceMarkdownUpdateJournal.requireIdle(replica.refresh(), N);
  }

  @Test public void automaticMarkdownObservationRequiresExactLocalAcknowledgementAndConfirmedProvenance() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var edited = note("Trip", "Title", "external edit");
    var root = live(base, A, Set.of());
    var replica = new WorkspaceReplica(new Memory(), new Memory());
    replica.publish(root);
    var baseline = Map.of(N, root.id());
    var changed = inventory(file(edited));
    assertTrue(changed.automaticCandidates(replica.refresh(), baseline, baseline, List.of(base)).isEmpty());
    var reservation = WorkspaceMarkdownProvenance.reserve(replica.refresh(), inventory(), Map.of(), A, N, root.id());
    replica.publish(reservation);
    assertTrue(changed.automaticCandidates(replica.refresh(), baseline, baseline, List.of(base)).isEmpty());
    replica.publish(WorkspaceMarkdownProvenance.confirm(replica.refresh(), inventory(file(base)), Map.of(), A, N, root.id()));
    var snapshot = replica.refresh();
    var candidate = changed.automaticCandidates(snapshot, baseline, baseline, List.of(base));
    assertEquals(1, candidate.size());
    assertEquals(WorkspaceMarkdownInventory.Action.EXTERNAL_CHANGE, candidate.get(0).action);
    assertEquals(root.id(), candidate.get(0).head.id());
    assertEquals(file(edited).hash, candidate.get(0).files.get(0).hash);
    assertTrue(changed.automaticCandidates(snapshot, baseline, Map.of(), List.of(base)).isEmpty());
    assertTrue(changed.automaticCandidates(snapshot, baseline, baseline, List.of()).isEmpty());
    assertTrue(changed.automaticCandidates(snapshot, baseline, baseline, List.of(edited)).isEmpty());
    assertTrue(changed.automaticCandidates(snapshot, baseline, baseline,
        List.of(note("Trip", "Title", "local independent edit"))).isEmpty());
    assertTrue(inventory(file(note("Other", "Title", edited.text))).automaticCandidates(
        snapshot, baseline, baseline, List.of(base)).isEmpty());
    assertTrue(inventory(file(note("Trip", "Renamed", edited.text))).automaticCandidates(
        snapshot, baseline, baseline, List.of(base)).isEmpty());
    assertTrue(inventory(new WorkspaceMarkdownInventory.FileEntry(base.folder,
        WorkspaceMarkdownFile.filename(base).replace(".md", ".MD"), bytes(edited.text)))
        .automaticCandidates(snapshot, baseline, baseline, List.of(base)).isEmpty());
    assertTrue(inventory(file(edited), file(note("Other", "Title", edited.text)))
        .automaticCandidates(snapshot, baseline, baseline, List.of(base)).isEmpty());
    assertTrue(inventory().automaticCandidates(snapshot, baseline, baseline, List.of(base)).isEmpty());
    assertTrue(inventory(file(base)).automaticCandidates(snapshot, baseline, baseline, List.of(base)).isEmpty());
    assertEquals(WorkspaceMarkdownInventory.Action.RECOVERABLE, inventory(file(base))
        .automaticCandidates(snapshot, Map.of(), baseline, List.of(base)).get(0).action);
    assertTrue(inventory(file(base)).automaticCandidates(snapshot, Map.of(), Map.of(), List.of(base)).isEmpty());
    try { changed.automaticCandidates(snapshot, baseline, baseline, List.of(base, base)); fail(); }
    catch (IOException expected) {}
    assertEquals(Set.of(root.id()), replica.refresh().history(N, WorkspaceNote.KIND).headIds());
  }

  @Test public void automaticMarkdownConvergenceNeverResumesAnOutstandingOperation() throws Exception
  {
    var base = note("Trip", "Title", "base");
    var desired = note("Trip", "Title", "new body");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var edit = live(desired, B, Set.of(root.id()));
    replica.publish(edit);
    var current = Map.of(N, edit.id());
    var snapshot = replica.refresh();
    var newFiles = inventory(file(desired));
    var outgoing = inventory(file(base)).automaticCandidates(snapshot, baseline, current, List.of(desired));
    assertEquals(1, outgoing.size());
    assertEquals(WorkspaceMarkdownInventory.Action.SHARED_CHANGE, outgoing.get(0).action);
    assertTrue(newFiles.automaticCandidates(snapshot, baseline, baseline, List.of(base)).isEmpty());
    var converged = newFiles.automaticCandidates(snapshot, baseline, current, List.of(desired));
    assertEquals(1, converged.size());
    assertEquals(WorkspaceMarkdownInventory.Action.CONVERGED, converged.get(0).action);
    var plan = WorkspaceMarkdownUpdate.prepare(snapshot, inventory(file(base)), baseline, N, edit.id());
    var intent = WorkspaceMarkdownUpdateJournal.begin(snapshot, plan, A);
    var competing = WorkspaceMarkdownUpdateJournal.begin(snapshot, plan, B);
    replica.publish(intent);
    assertTrue(newFiles.automaticCandidates(replica.refresh(), baseline, current, List.of(desired)).isEmpty());
    replica.publish(WorkspaceMarkdownProvenance.advance(replica.refresh(), newFiles, baseline, A, N, edit.id()));
    assertTrue(newFiles.automaticCandidates(replica.refresh(), Map.of(), current, List.of(desired)).isEmpty());
    var receipt = WorkspaceMarkdownUpdateJournal.complete(replica.refresh(), newFiles, baseline, N, intent, A);
    replica.publish(receipt);
    assertEquals(WorkspaceMarkdownInventory.Action.CONVERGED,
        newFiles.automaticCandidates(replica.refresh(), baseline, current, List.of(desired)).get(0).action);
    replica.publish(competing);
    assertTrue(newFiles.automaticCandidates(replica.refresh(), baseline, current, List.of(desired)).isEmpty());
  }


  @Test public void automaticMarkdownProjectionRequiresExactConfirmedBaseAndAcknowledgedSharedHead() throws Exception
  {
    var base = note("Trip", "Title", "base\r\n");
    var desired = note("Trip", "Title", "# Shared update\r\n");
    var root = live(base, A, Set.of());
    var replica = confirmedMarkdown(base, root);
    var baseline = Map.of(N, root.id());
    var edit = live(desired, B, Set.of(root.id()));
    replica.publish(edit);
    var snapshot = replica.refresh();
    var files = inventory(file(base));
    var candidates = files.automaticCandidates(snapshot, baseline, Map.of(N, edit.id()), List.of(desired));
    assertEquals(1, candidates.size());
    assertEquals(WorkspaceMarkdownInventory.Action.SHARED_CHANGE, candidates.get(0).action);
    assertEquals(edit.id(), candidates.get(0).head.id());
    var plan = WorkspaceMarkdownUpdate.prepare(snapshot, files, baseline, N, edit.id());
    assertEquals(root.id(), plan.base);
    assertEquals(edit.id(), plan.head);
    assertArrayEquals(desired.encode(), plan.desired.encode());

    // A shared revision is not projected until ordinary local note sync
    // has acknowledged and stored that exact revision.
    assertTrue(files.automaticCandidates(snapshot, baseline, baseline, List.of(desired)).isEmpty());
    assertTrue(files.automaticCandidates(snapshot, baseline, Map.of(N, edit.id()), List.of(base)).isEmpty());
    assertTrue(files.automaticCandidates(snapshot, baseline, Map.of(N, edit.id()),
        List.of(note("Trip", "Title", "independent local edit"))).isEmpty());

    // Body-only updates at the confirmed path are the only automatic writes.
    assertTrue(inventory(file(note("Moved", "Title", base.text))).automaticCandidates(
        snapshot, baseline, Map.of(N, edit.id()), List.of(desired)).isEmpty());
    assertTrue(inventory(file(note("Trip", "Renamed", base.text))).automaticCandidates(
        snapshot, baseline, Map.of(N, edit.id()), List.of(desired)).isEmpty());
    assertTrue(inventory(file(note("Trip", "Title", "external edit"))).automaticCandidates(
        snapshot, baseline, Map.of(N, edit.id()), List.of(desired)).isEmpty());
    assertTrue(inventory(file(base), file(note("Other", "Title", base.text))).automaticCandidates(
        snapshot, baseline, Map.of(N, edit.id()), List.of(desired)).isEmpty());
    assertTrue(inventory().automaticCandidates(snapshot, baseline, Map.of(N, edit.id()), List.of(desired)).isEmpty());

    // A stale or conflicting projection proof and an outstanding operation
    // are blockers, not permission to overwrite the previous file.
    var advanced = WorkspaceMarkdownProvenance.advance(snapshot, inventory(file(desired)),
        baseline, A, N, edit.id());
    var staleProof = new WorkspaceReplica(new Memory(), new Memory());
    staleProof.publish(root);
    staleProof.publish(WorkspaceMarkdownProvenance.reserve(staleProof.refresh(), inventory(),
        Map.of(), A, N, root.id()));
    staleProof.publish(WorkspaceMarkdownProvenance.confirm(staleProof.refresh(), inventory(file(base)),
        Map.of(), A, N, root.id()));
    staleProof.publish(edit);
    staleProof.publish(advanced);
    assertTrue(files.automaticCandidates(staleProof.refresh(), baseline, Map.of(N, edit.id()),
        List.of(desired)).isEmpty());

    var intent = WorkspaceMarkdownUpdateJournal.begin(snapshot, plan, A);
    replica.publish(intent);
    assertTrue(files.automaticCandidates(replica.refresh(), baseline, Map.of(N, edit.id()),
        List.of(desired)).isEmpty());
    assertEquals(Set.of(edit.id()), replica.refresh().history(N, WorkspaceNote.KIND).headIds());
  }

}
