package app.organicmaps.workspace;

import static org.junit.Assert.*;
import java.util.List;
import org.commonmark.parser.Parser;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.junit.Test;

public final class MarkdownInlineBlocksTest
{
  private static final String REF="attachments/"+"a".repeat(64)+".png";
  private static List<MarkdownInlineBlocks.Block> blocks(String source)
  {
    var parser=Parser.builder().extensions(
        List.of(TablesExtension.create(),StrikethroughExtension.create())).build();
    return MarkdownInlineBlocks.prepare(source,parser::parse);
  }

  @Test public void exactCrLfTableRowsAndAlignment()
  {
    String table="| Name | State |\r\n| :--- | ---: |\r\n| Палатка | [x] |";
    String source="Before\r\n\r\n"+table+"\r\n\r\nAfter";
    var result=blocks(source);
    assertEquals(1,result.size());
    var block=result.get(0);
    assertFalse(block.image());
    assertEquals(table,source.substring(block.start(),block.end()));
    assertEquals(3,block.rows().size());
    assertTrue(block.rows().get(0).header());
    assertTrue(block.rows().get(1).separator());
    assertEquals(List.of(":---","---:"),block.rows().get(1).cells());
    assertEquals(List.of("Палатка","[x]"),block.rows().get(2).cells());
    for(var row:block.rows())
      assertFalse(source.substring(row.start(),row.end()).contains("\r"));
  }

  @Test public void emptyTableCellsAndStandaloneImages()
  {
    String image="![]("+REF+")";
    String source="| | |\n| --- | --- |\n| [ ] | |\n\n"+image;
    var result=blocks(source);
    assertEquals(2,result.size());
    assertEquals(List.of("",""),result.get(0).rows().get(0).cells());
    assertTrue(result.get(1).image());
    assertEquals(REF,result.get(1).reference());
    assertEquals(image,source.substring(result.get(1).start(),result.get(1).end()));
  }

  @Test public void sourceLineSelectionRevealsEntireTable()
  {
    String source="Before\n\n| A | B |\n| --- | --- |\n| 1 | 2 |\n\nAfter";
    var block=blocks(source).get(0);
    assertTrue(block.hidden(MarkdownInlineStyles.activeLines(source,0,0,true)));
    int p=source.indexOf("1");
    assertFalse(block.hidden(MarkdownInlineStyles.activeLines(source,p,p,true)));
    assertFalse(block.hidden(MarkdownInlineStyles.activeLines(source,source.length(),p,true)));
    assertFalse(block.hidden(MarkdownInlineStyles.activeLines(source,0,0,false)));
    assertTrue(block.hidden(MarkdownInlineStyles.activeLines(source,source.length(),source.length(),true)));
  }

  @Test public void codeNestedAndComplexBlocksStaySource()
  {
    String table="| A | B |\n| --- | --- |\n| 1 | 2 |";
    String image="![Map]("+REF+")";
    assertTrue(blocks("\u0060\u0060\u0060md\n\n"+table+"\n\n"+image+"\n\n\u0060\u0060\u0060").isEmpty());
    assertTrue(blocks("> "+image+"\n\n- "+image).isEmpty());
    assertTrue(blocks("| A | B |\n| --- | --- |\n| **bold** | 2 |").isEmpty());
    assertTrue(blocks("![](https://example.com/image.png)").isEmpty());
    assertTrue(blocks("text "+image).isEmpty());
    assertTrue(blocks("![**formatted**]("+REF+")").isEmpty());
    assertTrue(blocks("|\n| --- |").isEmpty());
  }

  @Test public void repeatedIdenticalBlocksUseIndependentOffsets()
  {
    String image="![Map]("+REF+")";
    String source=image+"\n\n"+image;
    var result=blocks(source);
    assertEquals(2,result.size());
    assertEquals(0,result.get(0).start());
    assertEquals(image.length()+2,result.get(1).start());
    var active=MarkdownInlineStyles.activeLines(source,3,3,true);
    assertFalse(result.get(0).hidden(active));
    assertTrue(result.get(1).hidden(active));
  }

  @Test public void oversizedAndUnequalTablesDoNotHidePartialRows()
  {
    assertTrue(blocks("| A | B |\n| --- | --- |\n| 1 |").isEmpty());
    assertTrue(blocks("| A |\n| --- |\n"+"| B |\n".repeat(31)).isEmpty());
    assertTrue(blocks("| A |\n| --- |\n| 1 |\nFollowing text").isEmpty());
    assertTrue(blocks("| A |\n| --- |\n| "+"x".repeat(257)+" |").isEmpty());
  }
}
