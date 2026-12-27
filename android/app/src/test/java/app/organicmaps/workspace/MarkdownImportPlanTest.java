package app.organicmaps.workspace;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

public final class MarkdownImportPlanTest
{
  private static final UUID ID = UUID.fromString("12345678-1234-1234-1234-123456789abc");

  private static byte[] bytes(String value)
  {
    return value.getBytes(StandardCharsets.UTF_8);
  }

  private static MarkdownImportPlan.SourceFile file(String folder, String name,
      String documentId, String text)
  {
    return new MarkdownImportPlan.SourceFile(folder, name, documentId, bytes(text));
  }

  @Test public void managedFilenamePreservesUuidTitleFolderAndExactUtf8Body() throws Exception
  {
    String body = "\uFEFF---\r\ntitle: Kept as body\r\n---\r\n# Route\r\n[[Camp]]\r\n";
    var plan = MarkdownImportPlan.prepare("content://local/tree/one", "",
        List.of("Trips", "Trips/Winter"),
        List.of(file("Trips/Winter", "Route -- " + ID + ".md", "doc-1", body)));
    assertEquals(1, plan.notes.size());
    WorkspaceNote note = plan.notes.get(0);
    assertEquals(ID, note.id);
    assertEquals("Trips/Winter", note.folder);
    assertEquals("Route", note.title);
    assertEquals(body, note.text);
    assertEquals(List.of("Trips", "Trips/Winter"), plan.folders);
    assertEquals(List.of("Trips/Winter/Route -- " + ID + ".md"), plan.paths);
  }

  @Test public void ordinaryFilesReceiveStableIdentityFromSourceTreeAndRelativePath() throws Exception
  {
    String body = "# Ordinary note\n\n- exact bytes\n";
    var source = file("Trips/Day 1", "Camp.md", "doc-2", body);
    var first = MarkdownImportPlan.prepare("content://local/tree/one", "Imported",
        List.of("Trips", "Trips/Day 1"), List.of(source));
    var repeated = MarkdownImportPlan.prepare("content://local/tree/one", "Imported",
        List.of("Trips", "Trips/Day 1"), List.of(source));
    var otherRoot = MarkdownImportPlan.prepare("content://local/tree/two", "Imported",
        List.of("Trips", "Trips/Day 1"), List.of(source));
    assertEquals(first.notes.get(0).id, repeated.notes.get(0).id);
    assertNotEquals(first.notes.get(0).id, otherRoot.notes.get(0).id);
    assertEquals("Imported/Trips/Day 1", first.notes.get(0).folder);
    assertEquals("Camp", first.notes.get(0).title);
    assertEquals(body, first.notes.get(0).text);
    assertTrue(first.sameSource(repeated));
    assertTrue(!first.sameSource(otherRoot));
  }

  @Test public void sourceFingerprintIncludesFileIdentityAndExactContents() throws Exception
  {
    var original = MarkdownImportPlan.prepare("content://local/tree/one", "",
        List.of("Trips"), List.of(file("Trips", "Camp.md", "doc-3", "old")));
    var changedBytes = MarkdownImportPlan.prepare("content://local/tree/one", "",
        List.of("Trips"), List.of(file("Trips", "Camp.md", "doc-3", "new")));
    var changedDocument = MarkdownImportPlan.prepare("content://local/tree/one", "",
        List.of("Trips"), List.of(file("Trips", "Camp.md", "doc-4", "old")));
    assertNotEquals(original.sourceFingerprint, changedBytes.sourceFingerprint);
    assertNotEquals(original.sourceFingerprint, changedDocument.sourceFingerprint);
    assertEquals(original.notes.get(0).id, changedBytes.notes.get(0).id);
  }

  @Test public void sourceOrderingDoesNotChangePlanOrFingerprint() throws Exception
  {
    var a = file("A", "One.md", "doc-a", "one");
    var b = file("B", "Two.md", "doc-b", "two");
    var first = MarkdownImportPlan.prepare("content://local/tree/one", "",
        List.of("A", "B"), List.of(a, b));
    var reversed = MarkdownImportPlan.prepare("content://local/tree/one", "",
        List.of("B", "A"), List.of(b, a));
    assertEquals(first.sourceFingerprint, reversed.sourceFingerprint);
    assertEquals(first.notes.get(0).id, reversed.notes.get(0).id);
    assertEquals(first.notes.get(1).id, reversed.notes.get(1).id);
  }

  @Test public void duplicatePathsAndManagedIdentitiesAreRejected() throws Exception
  {
    try
    {
      MarkdownImportPlan.prepare("content://local/tree/one", "", List.of("Trips"),
          List.of(file("Trips", "Camp.md", "doc-a", "one"),
              file("Trips", "camp.MD", "doc-b", "two")));
      fail();
    }
    catch (java.io.IOException expected) {}

    try
    {
      MarkdownImportPlan.prepare("content://local/tree/one", "", List.of("Trips"),
          List.of(file("Trips", "One -- " + ID + ".md", "doc-a", "one"),
              file("Trips", "Two -- " + ID + ".md", "doc-b", "two")));
      fail();
    }
    catch (java.io.IOException expected) {}
  }

  @Test public void invalidUtf8AndUnsupportedEditorFoldersAreRejected() throws Exception
  {
    try
    {
      MarkdownImportPlan.prepare("content://local/tree/one", "", List.of(),
          List.of(new MarkdownImportPlan.SourceFile("", "Broken.md", "doc-a", new byte[] {(byte) 0xC3, 0x28})));
      fail();
    }
    catch (java.io.IOException expected) {}

    try
    {
      MarkdownImportPlan.prepare("content://local/tree/one", "", List.of(".git"),
          List.of(file(".git", "Note.md", "doc-b", "body")));
      fail();
    }
    catch (java.io.IOException expected) {}
  }

  @Test public void folderCaseAmbiguityAndDuplicateFolderEntriesAreRejected() throws Exception
  {
    try
    {
      MarkdownImportPlan.prepare("content://local/tree/one", "", List.of("Trips", "trips"),
          List.of(file("Trips", "One.md", "doc-a", "one")));
      fail();
    }
    catch (java.io.IOException expected) {}

    try
    {
      MarkdownImportPlan.prepare("content://local/tree/one", "", List.of("Trips", "Trips"),
          List.of(file("Trips", "One.md", "doc-a", "one")));
      fail();
    }
    catch (java.io.IOException expected) {}
  }

  @Test public void fileAndTotalSizeLimitsAreEnforced() throws Exception
  {
    byte[] tooLarge = new byte[WorkspaceMarkdownFile.MAX_BYTES + 1];
    try
    {
      MarkdownImportPlan.prepare("content://local/tree/one", "", List.of(),
          List.of(new MarkdownImportPlan.SourceFile("", "Large.md", "doc-a", tooLarge)));
      fail();
    }
    catch (java.io.IOException expected) {}
  }

  @Test public void planCopiesInputBytesAndExposesImmutableCollections() throws Exception
  {
    byte[] body = bytes("before");
    var source = new MarkdownImportPlan.SourceFile("", "Note.md", "doc-a", body);
    body[0] = 'X';
    var plan = MarkdownImportPlan.prepare("content://local/tree/one", "", List.of(), List.of(source));
    assertEquals("before", plan.notes.get(0).text);
    try { plan.notes.clear(); fail(); }
    catch (UnsupportedOperationException expected) {}
    try { plan.folders.clear(); fail(); }
    catch (UnsupportedOperationException expected) {}
    assertArrayEquals(bytes("before"), source.data());
  }
  @Test public void managedUnicodeLineSeparatorsDoNotLoseIdentity() throws Exception
  {
    String title="A\u2028B\u2029C";
    var note=new WorkspaceNote(ID,"Trips",title,"exact\r\ntext");
    String filename=WorkspaceMarkdownFile.filename(note);
    assertEquals(ID,WorkspaceMarkdownFile.identity(filename));
    assertArrayEquals(note.encode(),WorkspaceMarkdownFile.decode("Trips",filename,bytes(note.text)).encode());
    var plan=MarkdownImportPlan.prepare("local", "",List.of("Trips"),
        List.of(file("Trips",filename,"doc-1",note.text)));
    assertEquals(ID,plan.notes.get(0).id);
    assertEquals(title,plan.notes.get(0).title);
  }

  @Test public void repeatedDocumentIdentityAndInvalidOrdinaryTitleFailAsIoErrors() throws Exception
  {
    try
    {
      MarkdownImportPlan.prepare("local","",List.of(),
          List.of(file("","A.md","same","one"),file("","B.md","same","two")));
      fail();
    }
    catch(java.io.IOException expected) {}
    for(String name:List.of("Title .md","x".repeat(201)+".md"))
      try
      {
        MarkdownImportPlan.prepare("local","",List.of(),List.of(file("",name,"doc", "body")));
        fail();
      }
      catch(java.io.IOException expected) {}
  }

}
