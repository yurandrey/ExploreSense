package app.organicmaps.workspace;

import static org.junit.Assert.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

public final class MarkdownNoteSearchTest
{
  private static WorkspaceNote note(int id,String folder,String title,String body)
  { return new WorkspaceNote(new UUID(0,id),folder,title,body); }

  @Test public void searchAcrossFoldersRanksTitleBeforeFolderAndBody()
      throws Exception
  {
    var a=note(1,"Trips","Camp","water #hike");
    var b=note(2,"Camp/Day","Map","water #hike");
    var c=note(3,"Other","Equipment","camp water");
    var index=new MarkdownNoteSearch.Index(List.of(c,b,a));
    var result=index.search("CAMP water");
    assertEquals(3,result.total());
    assertEquals(List.of(a,b,c),result.hits().stream().map(MarkdownNoteSearch.Hit::note).toList());
    assertEquals(List.of(a,b),index.search("camp #HIKE").hits().stream()
        .map(MarkdownNoteSearch.Hit::note).toList());
    assertTrue(index.search("camp missing").hits().isEmpty());
  }

  @Test public void cyrillicAndCanonicalUnicodeSearchAreCaseInsensitive() throws Exception
  {
    var a=note(1,"Поход","Ёлки","Caf\u00e9 #Лес");
    var index=new MarkdownNoteSearch.Index(List.of(a));
    assertEquals(1,index.search("ёлки CAFE\u0301 #лес").total());
    assertEquals(List.of("лес"),index.search("").tags());
  }

  @Test public void tagsAreExactAndHierarchicalWithNoImplicitParentMatch() throws Exception
  {
    var a=note(1,"","First","#trip/day #Gear #gear #trip");
    var b=note(2,"","Second","#trip/day #gear/food");
    var index=new MarkdownNoteSearch.Index(List.of(a,b));
    assertEquals(List.of("gear","gear/food","trip","trip/day"),index.search("").tags());
    assertEquals(2,index.search("#TRIP/day").total());
    assertEquals(1,index.search("#trip").total());
    assertEquals(1,index.search("#gear #trip").total());
    assertEquals(0,index.search("#tri").total());
  }

  @Test public void codeHeadingsEscapesEntitiesAndLinksDoNotCreateTags() throws Exception
  {
    String body="# Heading\n\n#real #two\n\n\u0060#inline\u0060\n\n"+
        "\u0060\u0060\u0060md\n#fenced\n\u0060\u0060\u0060\n\n    #indented\n\n"+
        "\\#escaped &#35;entity [#label](https://example.com/#destination) ![#alt](a.png)\n\n"+
        "<div>\n#html\n</div>";
    var result=new MarkdownNoteSearch.Index(List.of(note(1,"","Title",body))).search("");
    assertEquals(List.of("real","two"),result.tags());
    // Plain-text search intentionally includes raw Markdown and code.
    assertEquals(1,new MarkdownNoteSearch.Index(List.of(note(1,"","Title",body)))
        .search("fenced").total());
  }

  @Test public void formattedAndTableTagsAreParsedFromActualText() throws Exception
  {
    String body="**#bold** and *#italic*\n\n| State |\n| --- |\n| #table |\n";
    var result=new MarkdownNoteSearch.Index(List.of(note(1,"","Title",body))).search("");
    assertEquals(List.of("bold","italic","table"),result.tags());
  }

  @Test public void resultCapReportsFullCountAndPreviewDoesNotSplitSurrogates() throws Exception
  {
    List<WorkspaceNote> notes=new ArrayList<>();
    for(int i=1;i<=120;i++)
      notes.add(note(i,"","Same","x".repeat(119)+"\uD83D\uDE00 tail"));
    var result=new MarkdownNoteSearch.Index(notes).search("");
    assertEquals(120,result.total());
    assertEquals(MarkdownNoteSearch.MAX_RESULTS,result.hits().size());
    assertEquals(notes.get(0).id,result.hits().get(0).note().id);
    assertEquals("x".repeat(119)+"…",result.hits().get(0).preview());
  }

  @Test public void invalidQueriesDuplicateIdsAndTagLimitsReject() throws Exception
  {
    var n=note(1,"","Title","body");
    var index=new MarkdownNoteSearch.Index(List.of(n));
    try { index.search("x".repeat(MarkdownNoteSearch.MAX_QUERY+1)); fail(); }
    catch(IOException expected) {}
    try { index.search("x ".repeat(25)); fail(); }
    catch(IOException expected) {}
    try { new MarkdownNoteSearch.Index(List.of(n,n)); fail(); }
    catch(IOException expected) {}
    try { new MarkdownNoteSearch.Index(List.of(note(1,"","Title","#x ".repeat(4097)))); fail(); }
    catch(IOException expected) {}
  }
}
