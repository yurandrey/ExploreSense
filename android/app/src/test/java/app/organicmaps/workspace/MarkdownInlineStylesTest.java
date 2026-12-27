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
}
