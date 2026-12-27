package app.organicmaps.workspace;

import static org.junit.Assert.*;
import static app.organicmaps.workspace.MarkdownQuickInsert.Kind.*;
import org.junit.Test;

public final class MarkdownQuickInsertTest
{
  private static String apply(String source, MarkdownQuickInsert.Edit edit)
  {
    assertNotNull(edit);
    return source.substring(0, edit.start) + edit.replacement + source.substring(edit.end);
  }

  @Test public void insertsRequestedTableWithHeaderAndDataRows()
  {
    var edit = MarkdownQuickInsert.prepare("",0,0,TABLE,2,2,null);
    assertEquals("|   |   |\n| --- | --- |\n|   |   |\n|   |   |", apply("", edit));
    assertEquals(2, edit.selectionStart);
    assertEquals(2, edit.selectionEnd);
  }

  @Test public void tableDoesNotReplaceSelectedTextAndUsesExistingLineEndings()
  {
    String source = "alpha\r\nbeta";
    var edit = MarkdownQuickInsert.prepare(source,0,5,TABLE,1,1,null);
    assertEquals("alpha\r\n\r\n|   |\r\n| --- |\r\n|   |\r\n\r\n\r\nbeta",apply(source,edit));
    assertEquals(5,edit.start);
    assertEquals(5,edit.end);
  }

  @Test public void codeBlockPreservesSelectionAndUsesLongerFenceWhenNeeded()
  {
    String selected = "\u0060\u0060\u0060\nx\n\u0060\u0060\u0060";
    var edit = MarkdownQuickInsert.prepare(selected,0,selected.length(),CODE_BLOCK,0,0,null);
    String fence = "\u0060\u0060\u0060\u0060";
    String result = apply(selected,edit);
    assertEquals(fence+"\n"+selected+"\n"+fence,result);
    assertEquals(selected,result.substring(edit.selectionStart,edit.selectionEnd));
  }

  @Test public void linksPreserveSelectedLabelAndLeaveCursorAtDestination()
  {
    var edit = MarkdownQuickInsert.prepare("Camp",0,4,LINK,0,0,null);
    assertEquals("[Camp]()",apply("Camp",edit));
    assertEquals(7,edit.selectionStart);
    assertEquals("[[Camp]]",apply("Camp",MarkdownQuickInsert.prepare("Camp",0,4,WIKI_LINK,0,0,null)));
    assertNull(MarkdownQuickInsert.prepare("[x]",0,3,LINK,0,0,null));
  }

  @Test public void insertsOtherBlockTemplates()
  {
    assertEquals("1. ",apply("",MarkdownQuickInsert.prepare("",0,0,NUMBERED_LIST,0,0,null)));
    assertEquals("---",apply("",MarkdownQuickInsert.prepare("",0,0,RULE,0,0,null)));
    assertEquals("> [!NOTE]\n> ",apply("",MarkdownQuickInsert.prepare("",0,0,CALLOUT,0,0,null)));
  }

  @Test public void onlyCanonicalLocalImageReferencesAreInserted()
  {
    String path = "attachments/"+"a".repeat(64)+".png";
    assertEquals("keep![]("+path+")",apply("keep",
        MarkdownQuickInsert.prepare("keep",0,4,IMAGE,0,0,path)));
    assertNull(MarkdownQuickInsert.prepare("",0,0,IMAGE,0,0,"https://example.com/image.png"));
    assertNull(MarkdownQuickInsert.prepare("",0,0,IMAGE,0,0,"attachments/../x.png"));
  }

  @Test public void rejectsInvalidSizesSelectionsAndOverflow()
  {
    assertNull(MarkdownQuickInsert.prepare("",0,0,TABLE,13,1,null));
    assertNull(MarkdownQuickInsert.prepare("",0,0,TABLE,1,0,null));
    assertNull(MarkdownQuickInsert.prepare("a\r\nb",2,2,TABLE,2,2,null));
    assertNull(MarkdownQuickInsert.prepare("\uD83D\uDE00",1,1,RULE,0,0,null));
    assertNull(MarkdownQuickInsert.prepare("x".repeat(WorkspaceNote.MAX_CHARS),0,0,RULE,0,0,null));
  }
}
