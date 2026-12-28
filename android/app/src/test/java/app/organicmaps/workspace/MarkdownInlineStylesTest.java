package app.organicmaps.workspace;

import static org.junit.Assert.*;
import static app.organicmaps.workspace.MarkdownInlineStyles.Kind.*;
import java.util.List;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.parser.Parser;
import org.junit.Test;

public final class MarkdownInlineStylesTest
{
  private static List<MarkdownInlineStyles.Range> ranges(String source)
  {
    var parser = Parser.builder().extensions(
        List.of(TablesExtension.create(),StrikethroughExtension.create())).build();
    return MarkdownInlineStyles.prepare(source,parser::parse);
  }

  @Test public void simpleStylesMapToExactSourceWithoutDelimiters()
  {
    String source = "**bold** *italic* ~~strike~~ \u0060code\u0060 __also__ _too_";
    var result = ranges(source);
    assertEquals(List.of(BOLD,ITALIC,STRIKE,CODE,BOLD,ITALIC),
        result.stream().map(r->r.kind).toList());
    assertEquals(List.of("bold","italic","strike","code","also","too"),
        result.stream().map(r->source.substring(r.start,r.end)).toList());
    assertEquals(2,result.get(0).start);
  }

  @Test public void headingsPreserveLevelAndCrLfOffsets()
  {
    String source = "# First\r\n\r\n###### Last\r\n";
    var result = ranges(source);
    assertEquals(2,result.size());
    assertEquals(HEADING,result.get(0).kind);
    assertEquals(1,result.get(0).level);
    assertEquals(6,result.get(1).level);
    assertEquals("Last",source.substring(result.get(1).start,result.get(1).end));
  }

  @Test public void duplicateWordsAndUnicodeHaveIndependentOffsets()
  {
    String source = "**\uD83D\uDE00** and **\uD83D\uDE00**";
    var result = ranges(source);
    assertEquals(2,result.size());
    assertEquals(2,result.get(0).end-result.get(0).start);
    assertEquals(source.lastIndexOf("\uD83D\uDE00"),result.get(1).start);
  }

  @Test public void fencedIndentedAndInlineCodeDoNotBecomeBold()
  {
    String source = "\u0060\u0060\u0060md\n**hidden**\n# Heading\n\u0060\u0060\u0060\n\n"+
        "    **indented**\n\n\u0060**literal**\u0060\n\n**real**";
    var result = ranges(source);
    assertEquals(1,result.size());
    assertEquals("real",source.substring(result.get(0).start,result.get(0).end));
  }

  @Test public void unsupportedOrEscapedSyntaxRemainsPlain()
  {
    assertTrue(ranges("\\**escaped**").isEmpty());
    assertTrue(ranges("a_b_c").isEmpty());
    assertTrue(ranges("** spaced **").isEmpty());
    assertTrue(ranges("***nested***").isEmpty());
    assertTrue(ranges("## **complex heading**").stream().noneMatch(r->r.kind==HEADING));
  }

  @Test public void simpleTableCellStylesUseActualParsedCells()
  {
    String source = "| Name | Status |\n| --- | --- |\n| **Camp** | ~~done~~ |\n";
    var result = ranges(source);
    assertEquals(2,result.size());
    assertEquals("Camp",source.substring(result.get(0).start,result.get(0).end));
    assertEquals("done",source.substring(result.get(1).start,result.get(1).end));
  }

  @Test public void ambiguousChangedTreeAndRangeLimitFailClosed()
  {
    assertTrue(ranges("**x** ".repeat(1025)).isEmpty());
    assertTrue(MarkdownInlineStyles.prepare("**x**", text -> {
      var parser = Parser.builder().build();
      return parser.parse(text.contains("ESInlineStyleSourceQ") ? "# different" : text);
    }).isEmpty());
  }
  @Test public void verifiedDelimitersAreExactAndNeverIncludeNeighboringText()
  {
    String source = "  ## Heading\r\n\r\n**bold** and _italic_ ~~strike~~ \u0060code\u0060";
    var result = ranges(source);
    assertEquals(5,result.size());
    var heading = result.get(0);
    assertEquals("## ",source.substring(heading.opening,heading.start));
    assertEquals(heading.end,heading.closing);
    assertEquals(2,heading.opening);
    for (int i=1;i<result.size();i++)
    {
      var range=result.get(i);
      String open=source.substring(range.opening,range.start);
      String close=source.substring(range.end,range.closing);
      assertEquals(open,close);
      assertTrue(range.opening<range.start && range.end<range.closing);
      assertTrue(!open.contains("\r") && !open.contains("\n"));
    }
  }

  @Test public void caretRevealsAllMarkersOnItsLogicalLine()
  {
    String source="**one** and *two*\n~~three~~\n# Four";
    var result=ranges(source);
    assertEquals(4,result.size());
    var active=MarkdownInlineStyles.activeLines(source,3,3,true);
    assertFalse(active.hides(result.get(0)));
    assertFalse(active.hides(result.get(1)));
    assertTrue(active.hides(result.get(2)));
    assertTrue(active.hides(result.get(3)));
    int p=source.indexOf("three");
    active=MarkdownInlineStyles.activeLines(source,p,p,true);
    assertTrue(active.hides(result.get(0)));
    assertTrue(active.hides(result.get(1)));
    assertFalse(active.hides(result.get(2)));
    assertTrue(active.hides(result.get(3)));
  }

  @Test public void selectionAndReversedSelectionRevealEveryTouchedLine()
  {
    String source="**one**\n*two*\n~~three~~\n# Four";
    var result=ranges(source);
    int a=source.indexOf("two"), b=source.indexOf("three");
    var forward=MarkdownInlineStyles.activeLines(source,a,b,true);
    var reverse=MarkdownInlineStyles.activeLines(source,b,a,true);
    assertEquals(forward.start,reverse.start);
    assertEquals(forward.end,reverse.end);
    assertTrue(forward.hides(result.get(0)));
    assertFalse(forward.hides(result.get(1)));
    assertFalse(forward.hides(result.get(2)));
    assertTrue(forward.hides(result.get(3)));
  }

  @Test public void splitCrLfCaretAndMixedLineEndingsAreConservative()
  {
    String source="**a**\r\n*b*\n~~c~~";
    var result=ranges(source);
    assertEquals(3,result.size());
    var split=MarkdownInlineStyles.activeLines(source,6,6,true);
    assertFalse(split.hides(result.get(0)));
    assertFalse(split.hides(result.get(1)));
    assertTrue(split.hides(result.get(2)));
    var end=MarkdownInlineStyles.activeLines(source,source.length(),source.length(),true);
    assertTrue(end.hides(result.get(0)));
    assertFalse(end.hides(result.get(2)));
  }

  @Test public void invalidSelectionAndUnfocusedEditorRevealAllSyntax()
  {
    String source="**a**\n# B";
    var result=ranges(source);
    for (var range:result)
    {
      assertFalse(MarkdownInlineStyles.activeLines(source,2,2,false).hides(range));
      assertFalse(MarkdownInlineStyles.activeLines(source,-1,0,true).hides(range));
      assertFalse(MarkdownInlineStyles.activeLines(source,0,source.length()+1,true).hides(range));
      assertFalse(MarkdownInlineStyles.activeLines(source,0,source.length(),true).hides(range));
    }
  }


  @Test public void liveDocumentWithoutFocusedLineHidesAllVerifiedDelimiters()
  {
    String source="**one**\n# Two";
    var result=ranges(source);
    assertEquals(2,result.size());
    var inactive=MarkdownInlineStyles.inactiveLines();
    for(var range:result) assertTrue(inactive.hides(range));
    var active=MarkdownInlineStyles.activeLines(source,2,2,true);
    assertFalse(active.hides(result.get(0)));
    assertTrue(active.hides(result.get(1)));
  }

}
