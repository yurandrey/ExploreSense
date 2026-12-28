package app.organicmaps.settings;

import java.io.File;
import java.io.IOException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, application = android.app.Application.class, sdk = 28)
public class NotesStoreTest
{
  @Rule public TemporaryFolder folder = new TemporaryFolder();

  // Android's compile-time java.nio.file.Files API lacks the Java 11
  // readString/writeString convenience methods. Preserve exact UTF-8 bytes.
  private static String readUtf8(java.nio.file.Path path) throws IOException
  {
    return new String(java.nio.file.Files.readAllBytes(path), java.nio.charset.StandardCharsets.UTF_8);
  }

  private static void writeUtf8(java.nio.file.Path path, String text) throws IOException
  {
    java.nio.file.Files.write(path, text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  @Test public void independentUnicodeNotesSurviveNewStore() throws Exception
  {
    File directory = folder.newFolder();
    NotesStore first = new NotesStore(directory);
    String a = NotesStore.newId(), b = NotesStore.newId();
    first.write(a,"Заметка\n☀");
    first.write(b,"Second");
    NotesStore restored = new NotesStore(directory);
    assertEquals(2,restored.list().size());
    assertEquals("Заметка\n☀",restored.read(a));
    restored.write(a,"Изменено");
    assertEquals("Second",restored.read(b));
    restored.delete(a);
    assertNull(restored.read(a));
    assertEquals(1,restored.list().size());
  }

  @Test public void nestedFoldersRenameMoveAndSafeDelete() throws Exception
  {
    NotesStore store = new NotesStore(folder.newFolder());
    String a = store.createFolder("","Поход"), b = store.createFolder(a,"Маршрут");
    String id = NotesStore.newId();
    store.write(id,b,"Текст");
    assertFalse(store.deleteEmptyFolder(a));
    a = store.renameFolder(a,"Экспедиция");
    b = a+"/Маршрут";
    assertTrue(store.folders().contains(b));
    assertEquals(id,store.list(b).get(0));
    store.move(id,"");
    assertTrue(store.deleteEmptyFolder(b));
    assertTrue(store.deleteEmptyFolder(a));
    assertEquals("Текст",store.read(id));
    assertEquals(id,store.list().get(0));
  }

  @Test public void backupMergePreservesBothEditsAndEmptyFolders() throws Exception
  {
    NotesStore origin = new NotesStore(folder.newFolder());
    NotesStore target = new NotesStore(folder.newFolder());
    String path = origin.createFolder("","Поход");
    origin.createFolder(path,"Пустая");
    String id = NotesStore.newId();
    origin.write(id,path,"imported");
    target.write(id,"local");
    byte[] archive = origin.snapshot();
    NotesStore.validateArchive(archive);
    target.merge(archive);
    target.merge(archive);
    assertEquals("local",target.read(id));
    assertEquals(1,target.list(path).size());
    assertEquals("imported",target.read(target.list(path).get(0)));
    assertTrue(target.folders().contains(path+"/Пустая"));
    byte[] before = target.snapshot();
    try { target.merge(java.util.Arrays.copyOf(archive,archive.length-2)); fail(); }
    catch (IOException expected) {}
    assertArrayEquals(before,target.snapshot());
  }

  @Test public void migratesExistingTextFileIntoRoot() throws Exception
  {
    File directory = folder.newFolder();
    String id = NotesStore.newId();
    try (java.io.FileOutputStream out = new java.io.FileOutputStream(new File(directory,id+".txt")))
    { out.write("Старая заметка".getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
    NotesStore store = new NotesStore(directory);
    assertEquals("Старая заметка",store.read(id));
    assertTrue(new File(directory,"catalog.json").isFile());
    assertEquals(id,store.list().get(0));
  }

  @Test public void maximumLengthAndAttachmentPreview() throws Exception
  {
    NotesStore store = new NotesStore(folder.newFolder());
    String id = NotesStore.newId();
    String path = store.createFolder("","Поход");
    String text = "Я".repeat(NotesStore.MAX_CHARS);
    store.write(id,path,text);
    assertEquals(262144,store.read(id).length());
    assertTrue(store.attachmentPreviews().get(id).startsWith("Поход / "));
    assertTrue(store.attachmentPreviews().get(id).length() < 200);
    NotesStore.validateArchive(store.snapshot());
  }

  @Test public void linkedObjectsResolveOneCanonicalTextAndPreserveDescription() throws Exception
  {
    NotesStore store = new NotesStore(folder.newFolder());
    String id = NotesStore.newId(), other = NotesStore.newId();
    String description = "<p>Existing description</p>\n";
    store.write(id,"first");
    String bookmark = NoteLinks.withLink(description,id), route = NoteLinks.withLink("",id);
    assertEquals(description,NoteLinks.description(bookmark));
    assertEquals(id,NoteLinks.id(bookmark));
    assertEquals(id,NoteLinks.id(route));
    assertEquals("",NoteLinks.description(route));
    assertEquals(description,NoteLinks.withLink(bookmark,null));
    assertEquals(other,NoteLinks.id(NoteLinks.withLink(bookmark,other)));
    assertEquals(description,NoteLinks.description(NoteLinks.withLink(bookmark,other)));
    assertNull(NoteLinks.id(bookmark+"suffix"));
    store.updateText(NoteLinks.id(bookmark),"first","second");
    assertEquals("second",store.read(NoteLinks.id(route)));
    try { store.updateText(id,"first","stale"); fail(); }
    catch (IOException expected) {}
    assertEquals("second",store.read(id));
    String path = store.createFolder("","Trip");
    store.move(id,path);
    store.updateText(id,"second","third");
    assertEquals(path,store.folderOf(id));
    assertEquals("third",store.read(NoteLinks.id(bookmark)));
  }

  @Test public void titledNoteKeepsIdentityThroughMoveAndArchive() throws Exception
  {
    NotesStore source=new NotesStore(folder.newFolder()), target=new NotesStore(folder.newFolder());
    String id=NotesStore.newId();
    source.write(id,"","Title","Body");
    assertEquals("Title",source.titleOf(id));
    source.updateNote(id,"Title","Body","New title","New body");
    String path=source.createFolder("","Trip");
    source.move(id,path);
    source.renameFolder(path,"Renamed");
    target.merge(source.snapshot());
    assertEquals("New title",target.titleOf(id));
    assertEquals("New body",target.read(id));
    assertEquals("Renamed",target.folderOf(id));
    assertTrue(target.previews("Renamed").get(id).startsWith("New title"));
    try { target.updateNote(id,"Title","New body","stale","bad"); fail(); }
    catch (IOException expected) {}
    assertEquals("New title",target.titleOf(id));
  }

  @Test public void rejectsInvalidIdAndOverlongEditWithoutOverwrite() throws Exception
  {
    NotesStore store = new NotesStore(folder.newFolder());
    String id = NotesStore.newId();
    store.write(id,"original");
    try { store.write(id,"x".repeat(NotesStore.MAX_CHARS+1)); fail(); }
    catch (IllegalArgumentException expected) {}
    assertEquals("original",store.read(id));
    try { store.write("../outside","bad"); fail(); }
    catch (IllegalArgumentException expected) {}
    assertEquals(1,store.list().size());
  }

  @Test public void reviewedWorkspaceImportPreservesIdentityFoldersAndConcurrentLocalEdits() throws Exception
  {
    android.content.Context context = org.robolectric.RuntimeEnvironment.getApplication();
    NotesStore store = NotesStore.open(context);
    String id = NotesStore.newId(), other = NotesStore.newId();
    store.createFolder("", "Empty");
    store.write(id, "", "Title", "base");
    store.write(other, "", "", "unchanged");
    var reviewed = NotesStore.workspaceNotes(context);
    var incoming = new app.organicmaps.workspace.WorkspaceNote(java.util.UUID.fromString(id),
        "Trip/Day", "Remote title", "# Remote\\n- [ ] Water");
    store.updateText(id, "base", "independent edit");
    byte[] before = store.snapshot();
    try { NotesStore.applyWorkspaceImports(context, reviewed, java.util.List.of(incoming)); fail(); }
    catch (IOException expected) {}
    assertArrayEquals(before, store.snapshot());
    reviewed = NotesStore.workspaceNotes(context);
    NotesStore.applyWorkspaceImports(context, reviewed, java.util.List.of(incoming));
    NotesStore reopened = NotesStore.open(context);
    assertEquals("Remote title", reopened.titleOf(id));
    assertEquals(incoming.text, reopened.read(id));
    assertEquals("Trip/Day", reopened.folderOf(id));
    assertEquals("unchanged", reopened.read(other));
    assertTrue(reopened.folders().containsAll(java.util.List.of("Empty", "Trip", "Trip/Day")));
    assertEquals(id, reopened.list("Trip/Day").get(0));
  }


  @Test public void openNoteViewBlocksAutomaticImportsUntilClosed() throws Exception
  {
    android.content.Context context = org.robolectric.RuntimeEnvironment.getApplication();
    NotesStore store = NotesStore.open(context);
    String id = NotesStore.newId();
    store.write(id, "local");
    var reviewed = NotesStore.workspaceNotes(context);
    var incoming = new app.organicmaps.workspace.WorkspaceNote(java.util.UUID.fromString(id), "", "", "remote");
    NotesStore.openWorkspaceView();
    NotesStore.openWorkspaceView();
    try
    {
      assertTrue(NotesStore.workspaceViewOpen());
      try { NotesStore.applyWorkspaceImports(context, reviewed, java.util.List.of(incoming)); fail(); }
      catch (IOException expected) {}
      assertEquals("local", store.read(id));
      NotesStore.closeWorkspaceView();
      assertTrue(NotesStore.workspaceViewOpen());
      assertEquals("local", store.read(id));
    }
    finally { NotesStore.closeWorkspaceView(); }
    assertFalse(NotesStore.workspaceViewOpen());
    NotesStore.applyWorkspaceImports(context, reviewed, java.util.List.of(incoming));
    assertEquals("remote", store.read(id));
  }

  @Test public void reviewedDeletionEvidenceSurvivesRestartButNotArchiveTransfer() throws Exception
  {
    File directory = folder.newFolder();
    NotesStore store = new NotesStore(directory);
    String path = store.createFolder("", "Trip");
    String id = NotesStore.newId(), other = NotesStore.newId();
    store.write(id, path, "Title", "Exact body\n");
    store.write(other, "", "", "keep");
    var reviewed = store.deletionCandidate(id);
    var workspace = java.util.UUID.randomUUID();
    var epoch = java.util.UUID.randomUUID();
    var author = java.util.UUID.randomUUID();
    var live = new app.organicmaps.workspace.WorkspaceRevision(reviewed.id, author,
        app.organicmaps.workspace.WorkspaceNote.KIND, java.util.List.of(), false, reviewed.encode());
    store.deleteReviewed(reviewed, workspace, epoch);
    NotesStore restored = new NotesStore(directory);
    assertNull(restored.read(id));
    assertEquals("keep", restored.read(other));
    assertEquals(1, restored.deletionEvidence().size());
    var evidence = restored.deletionEvidence().get(0);
    var snapshot = restored.workspaceSnapshot();
    assertEquals(1, snapshot.notes.size());
    assertEquals(other, snapshot.notes.get(0).id.toString());
    assertEquals(java.util.List.of(evidence), snapshot.deletions);
    assertEquals(reviewed.id, evidence.noteId);
    assertTrue(evidence.matches(workspace, epoch, live));
    assertFalse(evidence.matches(java.util.UUID.randomUUID(), epoch, live));
    assertFalse(evidence.matches(workspace, java.util.UUID.randomUUID(), live));
    var edited = new app.organicmaps.workspace.WorkspaceNote(reviewed.id, path, "Title", "New body");
    var changed = new app.organicmaps.workspace.WorkspaceRevision(reviewed.id, author,
        app.organicmaps.workspace.WorkspaceNote.KIND, java.util.List.of(live.id()), false, edited.encode());
    assertFalse(evidence.matches(workspace, epoch, changed));
    var tombstone = new app.organicmaps.workspace.WorkspaceRevision(reviewed.id, author,
        app.organicmaps.workspace.WorkspaceNote.KIND, java.util.List.of(live.id()), true, new byte[0]);
    assertFalse(evidence.matches(workspace, epoch, tombstone));
    restored.renameFolder(path, "Renamed");
    assertTrue(restored.deletionEvidence().get(0).matches(workspace, epoch, live));
    byte[] archive = restored.snapshot();
    NotesStore.validateArchive(archive);
    NotesStore imported = new NotesStore(folder.newFolder());
    imported.merge(archive);
    assertTrue(imported.deletionEvidence().isEmpty());
    assertNull(imported.read(id));
    assertEquals("keep", imported.read(other));
  }

  @Test public void staleReviewAndLocalOnlyDeletionNeverAuthorizeRemoteDeletion() throws Exception
  {
    NotesStore store = new NotesStore(folder.newFolder());
    String id = NotesStore.newId();
    store.write(id, "", "Title", "first");
    var reviewed = store.deletionCandidate(id);
    var workspace = java.util.UUID.randomUUID();
    var epoch = java.util.UUID.randomUUID();
    store.updateText(id, "first", "second");
    try { store.deleteReviewed(reviewed, workspace, epoch); fail(); }
    catch (IOException expected) {}
    assertEquals("second", store.read(id));
    assertTrue(store.deletionEvidence().isEmpty());
    reviewed = store.deletionCandidate(id);
    try { store.deleteReviewed(reviewed, workspace, null); fail(); }
    catch (IllegalArgumentException expected) {}
    assertEquals("second", store.read(id));
    store.deleteReviewed(reviewed, null, null);
    assertNull(store.read(id));
    assertTrue(store.deletionEvidence().isEmpty());
    try { store.deleteReviewed(reviewed, workspace, epoch); fail(); }
    catch (IOException expected) {}
    assertTrue(store.deletionEvidence().isEmpty());
  }

  @Test public void explicitRecreationOrImportRevokesOldDeletionEvidence() throws Exception
  {
    NotesStore source = new NotesStore(folder.newFolder()), target = new NotesStore(folder.newFolder());
    String id = NotesStore.newId();
    source.write(id, "original");
    target.merge(source.snapshot());
    var workspace = java.util.UUID.randomUUID();
    var epoch = java.util.UUID.randomUUID();
    target.deleteReviewed(target.deletionCandidate(id), workspace, epoch);
    assertEquals(1, target.deletionEvidence().size());
    target.write(id, "recreated");
    assertTrue(target.deletionEvidence().isEmpty());
    assertEquals("recreated", target.read(id));
    target.deleteReviewed(target.deletionCandidate(id), workspace, epoch);
    assertEquals(1, target.deletionEvidence().size());
    target.merge(source.snapshot());
    assertEquals("original", target.read(id));
    assertTrue(target.deletionEvidence().isEmpty());
  }
  @Test public void corruptLocalEvidenceIsRejectedWithoutReplacingCatalog() throws Exception
  {
    File directory = folder.newFolder();
    NotesStore store = new NotesStore(directory);
    String id = NotesStore.newId(), other = NotesStore.newId();
    store.write(id, "to delete");
    store.write(other, "keep");
    store.deleteReviewed(store.deletionCandidate(id), java.util.UUID.randomUUID(), java.util.UUID.randomUUID());
    String hash = store.deletionEvidence().get(0).contentHash;
    File catalog = new File(directory, "catalog.json");
    String original = readUtf8(catalog.toPath());
    String corrupt = original.replace(hash, "invalid");
    assertNotEquals(original, corrupt);
    writeUtf8(catalog.toPath(), corrupt);
    NotesStore restored = new NotesStore(directory);
    try { restored.workspaceSnapshot(); fail(); }
    catch (IOException expected) {}
    try { restored.write(other, "unexpected"); fail(); }
    catch (IOException expected) {}
    assertEquals(corrupt, readUtf8(catalog.toPath()));
  }

  @Test public void workspaceImportOfReviewedLiveVersionRevokesPriorLocalEvidence() throws Exception
  {
    android.content.Context context = org.robolectric.RuntimeEnvironment.getApplication();
    NotesStore store = NotesStore.open(context);
    String id = NotesStore.newId();
    store.write(id, "local");
    var old = store.deletionCandidate(id);
    store.deleteReviewed(old, java.util.UUID.randomUUID(), java.util.UUID.randomUUID());
    assertEquals(1, NotesStore.workspaceSnapshot(context).deletions.size());
    var incoming = new app.organicmaps.workspace.WorkspaceNote(old.id, "", "", "resolved");
    NotesStore.applyWorkspaceImports(context, NotesStore.workspaceNotes(context), java.util.List.of(incoming));
    assertEquals("resolved", store.read(id));
    assertTrue(NotesStore.workspaceSnapshot(context).deletions.isEmpty());
  }

  @Test public void incomingRemovalRetainsNoteOnFailedUnlinkAndRejectsStaleEditor() throws Exception
  {
    NotesStore store = new NotesStore(folder.newFolder());
    String id = NotesStore.newId();
    store.write(id, "", "Title", "base");
    var reviewed = store.deletionCandidate(id);
    try { store.removeWorkspaceNote(reviewed, () -> { throw new IOException("Unlink failed"); }); fail(); }
    catch (IOException expected) {}
    assertEquals("base", store.read(id));
    assertTrue(store.deletionEvidence().isEmpty());

    NotesStore.openWorkspaceView();
    try
    {
      try { store.removeWorkspaceNote(reviewed, () -> fail("Must not unlink open view")); fail(); }
      catch (IOException expected) {}
      assertEquals("base", store.read(id));
    }
    finally { NotesStore.closeWorkspaceView(); }
    store.updateText(id, "base", "edited");
    try { store.removeWorkspaceNote(reviewed, () -> fail("Must not unlink changed note")); fail(); }
    catch (IOException expected) {}
    assertEquals("edited", store.read(id));
    assertTrue(store.deletionEvidence().isEmpty());
  }

  @Test public void incomingRemovalReloadsAfterUnlinkAndDoesNotRepublishTombstone() throws Exception
  {
    NotesStore store = new NotesStore(folder.newFolder());
    String path = store.createFolder("", "Trip");
    String id = NotesStore.newId(), other = NotesStore.newId();
    store.write(id, path, "Title", "base");
    store.write(other, "", "", "unrelated");
    var reviewed = store.deletionCandidate(id);
    store.removeWorkspaceNote(reviewed, () -> store.updateText(other, "unrelated", "new unrelated"));
    assertNull(store.read(id));
    assertEquals("new unrelated", store.read(other));
    assertTrue(store.folders().contains(path));
    assertTrue(store.deletionEvidence().isEmpty());
    try { store.removeWorkspaceNote(reviewed, () -> fail("Must not unlink absent note")); fail(); }
    catch (IOException expected) {}
  }

  @Test public void incomingRemovalDoesNotDiscardReentrantLocalEdit() throws Exception
  {
    NotesStore store = new NotesStore(folder.newFolder());
    String id = NotesStore.newId();
    store.write(id, "base");
    var reviewed = store.deletionCandidate(id);
    try { store.removeWorkspaceNote(reviewed, () -> store.updateText(id, "base", "changed during unlink")); fail(); }
    catch (IOException expected) {}
    assertEquals("changed during unlink", store.read(id));
    assertTrue(store.deletionEvidence().isEmpty());
  }


  @Test public void acknowledgedDeletionCleanupPreservesUnreviewedAndNewerEvidence() throws Exception
  {
    File directory = folder.newFolder();
    NotesStore store = new NotesStore(directory);
    String a = NotesStore.newId(), b = NotesStore.newId(), c = NotesStore.newId();
    var workspace = java.util.UUID.randomUUID();
    var epoch = java.util.UUID.randomUUID();
    store.write(a, "first");
    store.write(b, "second");
    store.write(c, "third");
    store.deleteReviewed(store.deletionCandidate(a), workspace, epoch);
    store.deleteReviewed(store.deletionCandidate(b), workspace, epoch);
    store.deleteReviewed(store.deletionCandidate(c), workspace, epoch);
    var reviewed = store.deletionEvidence();
    var first = reviewed.stream().filter(e -> e.noteId.toString().equals(a)).findFirst().orElseThrow();
    var third = reviewed.stream().filter(e -> e.noteId.toString().equals(c)).findFirst().orElseThrow();
    store.write(c, "new third");
    store.deleteReviewed(store.deletionCandidate(c), workspace, epoch);
    store.clearAcknowledgedDeletions(java.util.List.of(first, third));
    var restored = new NotesStore(directory);
    assertEquals(2, restored.deletionEvidence().size());
    assertTrue(restored.deletionEvidence().stream().anyMatch(e -> e.noteId.toString().equals(b)));
    assertTrue(restored.deletionEvidence().stream().anyMatch(e -> e.noteId.toString().equals(c) && !e.equals(third)));
    assertNull(restored.read(a));
    restored.write(a, "restored");
    restored.clearAcknowledgedDeletions(java.util.List.of(first));
    assertEquals("restored", restored.read(a));
    assertEquals(2, restored.deletionEvidence().size());
  }

  private static File markdownBody(File directory, String id, String text) throws IOException
  {
    return new File(new File(directory, "markdown"),
        id + "-" + MarkdownBodyStore.digest(text) + ".md");
  }

  @Test public void markdownBodyIsCanonicalAndSurvivesRenameMoveAndBackup() throws Exception
  {
    File directory = folder.newFolder();
    NotesStore store = new NotesStore(directory);
    String id = NotesStore.newId();
    String body = "# Markdown body sentinel\r\n- [ ] Вода\n![photo](photo.jpg)\n";
    store.write(id, "", "Title", body);
    File file = markdownBody(directory, id, body);
    assertTrue(file.isFile());
    assertArrayEquals(body.getBytes(java.nio.charset.StandardCharsets.UTF_8),
        java.nio.file.Files.readAllBytes(file.toPath()));
    String index = readUtf8(new File(directory, "catalog.json").toPath());
    assertFalse(index.contains("Markdown body sentinel"));
    assertTrue(index.contains(MarkdownBodyStore.digest(body)));
    assertEquals(body, new NotesStore(directory).read(id));
    String path = store.createFolder("", "Trip");
    store.move(id, path);
    store.renameFolder(path, "New trip");
    store.updateNote(id, "Title", body, "New title", body);
    assertTrue(file.isFile());
    assertEquals(id, store.list("New trip").get(0));
    NotesStore imported = new NotesStore(folder.newFolder());
    imported.merge(store.snapshot());
    assertEquals(body, imported.read(id));
    assertEquals("New title", imported.titleOf(id));
    assertEquals("New trip", imported.folderOf(id));
    store.updateText(id, body, "next");
    assertFalse(file.exists());
    assertTrue(markdownBody(directory, id, "next").isFile());
    store.delete(id);
    assertFalse(markdownBody(directory, id, "next").exists());
    assertNull(store.read(id));
  }

  @Test public void migratesInlineCatalogAndKeepsLocalDeletionEvidence() throws Exception
  {
    File directory = folder.newFolder();
    String id = NotesStore.newId(), deleted = NotesStore.newId();
    String workspace = NotesStore.newId(), epoch = NotesStore.newId();
    String proof = "a".repeat(64), body = "Original body\n# Heading";
    org.json.JSONObject note = new org.json.JSONObject().put("id", id).put("folder", "Trip")
        .put("title", "Old title").put("text", body).put("modified", 42);
    org.json.JSONObject inline = new org.json.JSONObject().put("format", "ExploreSense-notes")
        .put("version", 2).put("folders", new org.json.JSONArray().put("Trip").put("Empty"))
        .put("notes", new org.json.JSONArray().put(note));
    org.json.JSONObject evidence = new org.json.JSONObject().put("id", deleted)
        .put("workspace", workspace).put("epoch", epoch).put("hash", proof);
    org.json.JSONObject legacy = new org.json.JSONObject().put("format", "ExploreSense-notes-local")
        .put("version", 1).put("catalog", inline)
        .put("deletions", new org.json.JSONArray().put(evidence));
    File index = new File(directory, "catalog.json");
    writeUtf8(index.toPath(), legacy.toString());
    NotesStore store = new NotesStore(directory);
    assertEquals(body, store.read(id));
    assertEquals("Old title", store.titleOf(id));
    assertEquals("Trip", store.folderOf(id));
    assertTrue(store.folders().contains("Empty"));
    assertTrue(markdownBody(directory, id, body).isFile());
    assertFalse(readUtf8(index.toPath()).contains("Original body"));
    var restored = new NotesStore(directory).deletionEvidence().get(0);
    assertEquals(deleted, restored.noteId.toString());
    assertEquals(workspace, restored.workspaceId.toString());
    assertEquals(epoch, restored.bindingEpoch.toString());
    assertEquals(proof, restored.contentHash);
  }

  @Test public void failedMarkdownMigrationRetainsOriginalInlineCatalog() throws Exception
  {
    File directory = folder.newFolder();
    NotesStore origin = new NotesStore(folder.newFolder());
    String id = NotesStore.newId();
    origin.write(id, "legacy");
    byte[] legacy = origin.snapshot();
    File index = new File(directory, "catalog.json");
    java.nio.file.Files.write(index.toPath(), legacy);
    File blocker = new File(directory, "markdown");
    writeUtf8(blocker.toPath(), "block directory");
    try { new NotesStore(directory).read(id); fail(); }
    catch (IOException expected) {}
    assertArrayEquals(legacy, java.nio.file.Files.readAllBytes(index.toPath()));
    assertEquals("block directory", readUtf8(blocker.toPath()));
    assertTrue(blocker.delete());
    assertEquals("legacy", new NotesStore(directory).read(id));
    assertTrue(markdownBody(directory, id, "legacy").isFile());
  }

  @Test public void changedOrMissingMarkdownBodyNeverBecomesImplicitDeletion() throws Exception
  {
    File directory = folder.newFolder();
    NotesStore store = new NotesStore(directory);
    String id = NotesStore.newId();
    store.write(id, "base");
    File body = markdownBody(directory, id, "base");
    File index = new File(directory, "catalog.json");
    byte[] before = java.nio.file.Files.readAllBytes(index.toPath());
    writeUtf8(body.toPath(), "external edit");
    try { store.workspaceSnapshot(); fail(); }
    catch (IOException expected) {}
    try { store.write(id, "overwrite"); fail(); }
    catch (IOException expected) {}
    assertEquals("external edit", readUtf8(body.toPath()));
    assertArrayEquals(before, java.nio.file.Files.readAllBytes(index.toPath()));
    assertTrue(body.delete());
    try { store.workspaceSnapshot(); fail(); }
    catch (IOException expected) {}
    assertArrayEquals(before, java.nio.file.Files.readAllBytes(index.toPath()));
    writeUtf8(body.toPath(), "base");
    assertEquals("base", store.read(id));
    assertTrue(store.deletionEvidence().isEmpty());
  }

  @Test public void uncommittedBodyDoesNotReplaceCurrentNoteAndMissingIndexFailsClosed() throws Exception
  {
    File directory = folder.newFolder();
    NotesStore store = new NotesStore(directory);
    String id = NotesStore.newId();
    store.write(id, "base");
    new MarkdownBodyStore(directory).stage(java.util.UUID.fromString(id), "staged but not committed");
    assertEquals("base", new NotesStore(directory).read(id));
    assertTrue(markdownBody(directory, id, "staged but not committed").isFile());
    assertTrue(new File(directory, "catalog.json").delete());
    try { new NotesStore(directory).workspaceSnapshot(); fail(); }
    catch (IOException expected) {}
    assertTrue(markdownBody(directory, id, "base").isFile());
    assertTrue(markdownBody(directory, id, "staged but not committed").isFile());
  }


  @Test public void explicitMarkdownImportIsAdditiveIdempotentAndPreservesManagedIdentity() throws Exception
  {
    android.content.Context context = org.robolectric.RuntimeEnvironment.getApplication();
    NotesStore store = NotesStore.open(context);
    String existingId = NotesStore.newId();
    store.createFolder("", "Existing");
    store.write(existingId, "Existing", "Keep", "unchanged");
    java.util.UUID managedId = java.util.UUID.fromString("12345678-1234-1234-1234-123456789abc");
    var plan = app.organicmaps.workspace.MarkdownImportPlan.prepare("content://local/tree/import", "",
        java.util.List.of("Trips", "Trips/Day 1"),
        java.util.List.of(
            new app.organicmaps.workspace.MarkdownImportPlan.SourceFile("Trips/Day 1",
                "Route -- " + managedId + ".md", "doc-1",
                "# Route\r\n[[Camp]]\r\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
            new app.organicmaps.workspace.MarkdownImportPlan.SourceFile("Trips", "Ordinary.md", "doc-2",
                "---\ntags: [hike]\n---\n# Ordinary\n".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    var before = NotesStore.workspaceSnapshot(context);
    assertTrue(before.folders.contains("Existing"));
    assertEquals(2, NotesStore.applyMarkdownImport(context, before, plan));
    NotesStore restored = NotesStore.open(context);
    assertEquals("unchanged", restored.read(existingId));
    assertEquals("Route", restored.titleOf(managedId.toString()));
    assertEquals("# Route\r\n[[Camp]]\r\n", restored.read(managedId.toString()));
    assertEquals("Trips/Day 1", restored.folderOf(managedId.toString()));
    assertTrue(restored.folders().containsAll(java.util.List.of("Trips", "Trips/Day 1")));
    var after = NotesStore.workspaceSnapshot(context);
    assertEquals(0, NotesStore.applyMarkdownImport(context, after, plan));
    assertEquals(3, restored.workspaceSnapshot().notes.size());
  }

  @Test public void markdownImportRejectsStaleSnapshotIdentityConflictAndDeletionEvidence() throws Exception
  {
    android.content.Context context = org.robolectric.RuntimeEnvironment.getApplication();
    NotesStore store = NotesStore.open(context);
    String existingId = NotesStore.newId();
    store.write(existingId, "original");
    var stale = NotesStore.workspaceSnapshot(context);
    var freshPlan = app.organicmaps.workspace.MarkdownImportPlan.prepare("content://local/tree/stale", "",
        java.util.List.of(), java.util.List.of(
            new app.organicmaps.workspace.MarkdownImportPlan.SourceFile("", "New.md", "doc-new",
                "new".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    store.write(NotesStore.newId(), "concurrent");
    try { NotesStore.applyMarkdownImport(context, stale, freshPlan); fail(); }
    catch (IOException expected) {}
    assertNull(store.read(freshPlan.notes.get(0).id.toString()));

    java.util.UUID conflictId = java.util.UUID.fromString(existingId);
    var conflict = app.organicmaps.workspace.MarkdownImportPlan.prepare("content://local/tree/conflict", "",
        java.util.List.of(), java.util.List.of(
            new app.organicmaps.workspace.MarkdownImportPlan.SourceFile("", "Other -- " + conflictId + ".md",
                "doc-conflict", "different".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    var current = NotesStore.workspaceSnapshot(context);
    byte[] before = store.snapshot();
    try { NotesStore.applyMarkdownImport(context, current, conflict); fail(); }
    catch (IOException expected) {}
    assertArrayEquals(before, store.snapshot());

    String deletedId = NotesStore.newId();
    store.write(deletedId, "", "Deleted", "exact");
    var deleted = store.deletionCandidate(deletedId);
    store.deleteReviewed(deleted, java.util.UUID.randomUUID(), java.util.UUID.randomUUID());
    var resurrection = app.organicmaps.workspace.MarkdownImportPlan.prepare("content://local/tree/deleted", "",
        java.util.List.of(), java.util.List.of(
            new app.organicmaps.workspace.MarkdownImportPlan.SourceFile("", "Deleted -- " + deletedId + ".md",
                "doc-deleted", "exact".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    current = NotesStore.workspaceSnapshot(context);
    before = store.snapshot();
    try { NotesStore.applyMarkdownImport(context, current, resurrection); fail(); }
    catch (IOException expected) {}
    assertArrayEquals(before, store.snapshot());
    assertNull(store.read(deletedId));
  }

  @Test public void markdownImportDoesNotPartiallyAddFoldersWhenAnyIdentityConflicts() throws Exception
  {
    android.content.Context context = org.robolectric.RuntimeEnvironment.getApplication();
    NotesStore store = NotesStore.open(context);
    String id = NotesStore.newId();
    store.write(id, "existing");
    var plan = app.organicmaps.workspace.MarkdownImportPlan.prepare("content://local/tree/partial", "",
        java.util.List.of("New folder"), java.util.List.of(
            new app.organicmaps.workspace.MarkdownImportPlan.SourceFile("New folder",
                "Conflict -- " + id + ".md", "doc-conflict",
                "different".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    byte[] before = store.snapshot();
    try { NotesStore.applyMarkdownImport(context, NotesStore.workspaceSnapshot(context), plan); fail(); }
    catch (IOException expected) {}
    assertArrayEquals(before, store.snapshot());
    assertTrue(!store.folders().contains("New folder"));
  }

  @Test public void missingIndexNeverResurrectsStaleLegacyText() throws Exception
  {
    File directory=folder.newFolder();
    NotesStore store=new NotesStore(directory);
    String id=NotesStore.newId();
    store.write(id,"current");
    File legacy=new File(directory,id+".txt");
    java.nio.file.Files.write(legacy.toPath(),"old".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    assertTrue(new File(directory,"catalog.json").delete());
    try { store.read(id); fail(); }
    catch(IOException expected) {}
    assertTrue(legacy.isFile());
    assertTrue(new File(directory,"markdown").isDirectory());
    assertFalse(new File(directory,"catalog.json").exists());
  }

  @Test public void newDraftCannotOverwriteLiveOrDeletedIdentity() throws Exception
  {
    NotesStore store=new NotesStore(folder.newFolder());
    String id=NotesStore.newId();
    store.createNote(id,"","Title","original");
    var reviewed=store.readNote(id);
    assertNotNull(reviewed);
    assertEquals("original",reviewed.text);
    try { store.createNote(id,"","Other","replacement"); fail(); }
    catch(IOException expected) {}
    assertEquals("original",store.read(id));
    store.deleteReviewed(reviewed,java.util.UUID.randomUUID(),java.util.UUID.randomUUID());
    try { store.createNote(id,"","Other","replacement"); fail(); }
    catch(IOException expected) {}
    assertNull(store.readNote(id));
  }

}
