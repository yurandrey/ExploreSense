package app.organicmaps.workspace;

import static org.junit.Assert.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class MarkdownDraftStoreTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static final UUID ID=new UUID(0,1);

  private static MarkdownDraftStore.Draft draft(String body)
  { return new MarkdownDraftStore.Draft(ID,"new","Trips","Title",body); }

  @Test public void fullLengthDraftPreservesExactUnicodeAndIncompleteEditorCharacters() throws Exception
  {
    File directory=folder.newFolder();
    String body="Привет\r\n\uD83D\uDE00\uD800".repeat(10000);
    body=body+"x".repeat(WorkspaceNote.MAX_CHARS-body.length());
    var source=draft(body);
    var saved=new MarkdownDraftStore(directory).save(source);
    var reopened=new MarkdownDraftStore(directory);
    assertEquals(source,reopened.read(saved.token()).draft());
    assertEquals(java.util.List.of(saved),reopened.list().drafts());
    assertEquals(0,reopened.list().unreadable());
    assertEquals(WorkspaceNote.MAX_CHARS,reopened.read(saved.token()).draft().text().length());
  }

  @Test public void independentDraftsNeverOverwriteAndOnlyExactReviewMayRemove() throws Exception
  {
    var store=new MarkdownDraftStore(folder.newFolder());
    var first=store.save(draft("old"));
    var next=store.save(draft("new"));
    assertNotEquals(first.token(),next.token());
    assertEquals(2,store.list().drafts().size());
    try { store.remove(new MarkdownDraftStore.Saved(first.token(),draft("different"))); fail(); }
    catch(IOException expected) {}
    assertEquals(first,store.read(first.token()));
    store.remove(first);
    store.remove(first);
    assertEquals(java.util.List.of(next),store.list().drafts());
  }

  @Test public void corruptAndMisnamedRecordsArePreservedWithoutHidingOtherDrafts() throws Exception
  {
    File directory=folder.newFolder();
    var store=new MarkdownDraftStore(directory);
    var good=store.save(draft("good"));
    var bad=store.save(draft("bad"));
    File root=new File(directory,"drafts");
    File damaged=new File(root,bad.token()+".draft");
    byte[] bytes=Files.readAllBytes(damaged.toPath());
    bytes[10]^=1;
    Files.write(damaged.toPath(),bytes);
    File alias=new File(root,UUID.randomUUID()+".draft");
    Files.copy(new File(root,good.token()+".draft").toPath(),alias.toPath());
    Files.write(new File(root,"interrupted.part").toPath(),new byte[]{1,2});
    assertEquals(java.util.List.of(good),store.list().drafts());
    assertEquals(2,store.list().unreadable());
    try { store.read(bad.token()); fail(); }
    catch(IOException expected) {}
    try { store.remove(bad); fail(); }
    catch(IOException expected) {}
    assertArrayEquals(bytes,Files.readAllBytes(damaged.toPath()));
    assertTrue(alias.exists());
  }

  @Test public void exactBaselineAndAlreadyCommittedBytesAreDistinguished()
  {
    var base=new WorkspaceNote(ID,"Trips","Title","original");
    var draft=new MarkdownDraftStore.Draft(ID,WorkspaceRevision.sha256(base.encode()),
        base.folder," New title ","draft");
    assertTrue(draft.matches(base));
    assertFalse(draft.alreadySaved(base));
    var committed=new WorkspaceNote(ID,"Trips","New title","draft");
    assertFalse(draft.matches(committed));
    assertTrue(draft.alreadySaved(committed));
    assertFalse(draft.matches(null));
    assertFalse(draft.matches(new WorkspaceNote(ID,"Other","Title","original")));
    assertFalse(draft.alreadySaved(new WorkspaceNote(new UUID(0,2),"Trips","New title","draft")));
    assertTrue(draft("new").matches(null));
    assertFalse(draft("new").matches(base));
  }

  @Test public void capacityAndInvalidInputsFailWithoutDeletingExistingDrafts() throws Exception
  {
    var store=new MarkdownDraftStore(folder.newFolder());
    var first=store.save(draft("keep"));
    for(int i=1;i<64;i++) store.save(draft("body "+i));
    try { store.save(draft("overflow")); fail(); }
    catch(IOException expected) {}
    assertEquals(first,store.read(first.token()));
    assertEquals(64,store.list().drafts().size());
    store.remove(first);
    var next=store.save(draft("allowed"));
    assertEquals(next,store.read(next.token()));
    try { draft("x".repeat(WorkspaceNote.MAX_CHARS+1)); fail(); }
    catch(IllegalArgumentException expected) {}
    try { new MarkdownDraftStore.Draft(ID,"bad","","",""); fail(); }
    catch(IllegalArgumentException expected) {}
  }
}
