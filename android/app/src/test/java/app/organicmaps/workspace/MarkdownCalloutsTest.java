package app.organicmaps.workspace;

import static org.junit.Assert.*;
import static app.organicmaps.workspace.MarkdownCallouts.Kind.*;
import java.util.Set;
import java.util.stream.Collectors;
import org.commonmark.parser.Parser;
import org.junit.Test;

public final class MarkdownCalloutsTest
{
  private static MarkdownCallouts.Plan plan(String text)
  {
    var parser=Parser.builder().build();
    return MarkdownCallouts.prepare(text,parser.parse(text),parser::parse);
  }

  @Test public void recognizedTypesAliasesAndCustomTitles()
  {
    var plan=plan("> [!note]\r\n> Body\r\n\r\n> [!WARNING] Weather\r\n> Wind\r\n\r\n> [!DONE] Ready");
    assertEquals(3,plan.blocks.size());
    assertEquals(Set.of(NOTE,WARNING,SUCCESS),
        plan.headers.values().stream().map(c->c.kind).collect(Collectors.toSet()));
    for(var entry:plan.headers.entrySet())
    {
      assertTrue(entry.getKey().getLiteral().startsWith("[!"));
      assertTrue(entry.getKey().getLiteral().substring(0,entry.getValue().markerLength).endsWith("]"));
    }
  }

  @Test public void nestedQuotesKeepIndependentCalloutTypes()
  {
    var plan=plan("> [!TIP]\n> Body\n>\n> > [!IMPORTANT] Nested\n> > Text");
    assertEquals(2,plan.blocks.size());
    assertEquals(Set.of(TIP,IMPORTANT),plan.blocks.values().stream().map(c->c.kind).collect(Collectors.toSet()));
  }

  @Test public void ordinaryQuotesUnknownTypesAndInvalidSuffixesStayPlain()
  {
    var plan=plan("> Ordinary [!NOTE]\n\n> [!CUSTOM]\n\n> [!NOTE]-- Fold\n\n> [!TIP]++ Fold\n\n> [!INFO]suffix");
    assertTrue(plan.blocks.isEmpty());
  }

  @Test public void codeAndEscapedMarkersCannotBecomeCallouts()
  {
    String source="\u0060\u0060\u0060md\n> [!NOTE]\n\u0060\u0060\u0060\n\n"+
        "> \\[!TIP] Escaped\n\n> &#91;!NOTE&#93; Entity\n\n> \u0060[!WARNING]\u0060\n\n"+
        "> [!SUCCESS] Real";
    var result=plan(source);
    assertEquals(1,result.blocks.size());
    assertEquals(SUCCESS,result.blocks.values().iterator().next().kind);
  }

  @Test public void markerBoundFailsClosed()
  {
    assertTrue(plan("> [!NOTE]\n\n".repeat(513)).blocks.isEmpty());
  }
  @Test public void allTypedInsertionTemplatesParseAsTheirSelectedType()
  {
    for(var type:MarkdownCallouts.Kind.values())
    {
      String source="before\r\nafter";
      var edit=MarkdownQuickInsert.prepareCallout(source,0,6,type);
      assertNotNull(edit);
      assertEquals(6,edit.start);
      assertEquals(6,edit.end);
      String result=source.substring(0,edit.start)+edit.replacement+source.substring(edit.end);
      assertTrue(result.startsWith("before\r\n\r\n> [!"+type.name()+"]"));
      assertTrue(result.endsWith("\r\nafter"));
      assertEquals(type,plan(result).blocks.values().iterator().next().kind);
    }
    assertNull(MarkdownQuickInsert.prepareCallout("",0,0,null));
  }

  @Test public void initialModesAndExactTitleBoundary()
  {
    String source="> [!NOTE]- **Title**\r\n> Body\r\n>\r\n> - List\r\n\r\n"+
        "> [!TIP]+ Open\n> More\n\n> [!INFO] Fixed";
    var result=plan(source);
    assertEquals(3,result.blocks.size());
    var closed=result.blocks.values().stream().filter(c->c.kind==NOTE).findFirst().orElseThrow();
    var open=result.blocks.values().stream().filter(c->c.kind==TIP).findFirst().orElseThrow();
    var fixed=result.blocks.values().stream().filter(c->c.kind==INFO).findFirst().orElseThrow();
    assertEquals(MarkdownCallouts.Fold.COLLAPSED,closed.fold);
    assertTrue(closed.collapsed(java.util.Map.of()));
    assertEquals(MarkdownCallouts.Fold.EXPANDED,open.fold);
    assertFalse(open.collapsed(java.util.Map.of()));
    assertEquals(MarkdownCallouts.Fold.NONE,fixed.fold);
    assertFalse(fixed.collapsed(java.util.Map.of()));
    assertEquals(2,closed.title.size());
    assertEquals("[!NOTE]- ",((org.commonmark.node.Text)closed.title.get(0)).getLiteral());
    assertTrue(closed.title.get(1) instanceof org.commonmark.node.StrongEmphasis);
    assertEquals(source.indexOf("[!NOTE]-"),closed.offset);
    assertEquals("[!NOTE]-".length(),closed.markerLength);
  }

  @Test public void foldStateIsIndependentForIdenticalAndNestedBlocks()
  {
    String source="> [!NOTE]- Same\n> Text\n>\n> > [!NOTE]+ Nested\n> > Text\n\n> [!NOTE]- Same\n> Text";
    var blocks=new java.util.ArrayList<>(plan(source).blocks.values());
    blocks.sort(java.util.Comparator.comparingInt(c->c.offset));
    assertEquals(3,blocks.size());
    var state=new MarkdownCallouts.FoldState();
    state.select(source);
    assertTrue(state.toggle(source,blocks.get(0)));
    var first=state.snapshot();
    assertFalse(blocks.get(0).collapsed(first));
    assertFalse(blocks.get(1).collapsed(first));
    assertTrue(blocks.get(2).collapsed(first));
    assertTrue(state.toggle(source,blocks.get(1)));
    assertTrue(blocks.get(1).collapsed(state.snapshot()));
    assertFalse(blocks.get(1).collapsed(first));
    state.select(source);
    assertEquals(2,state.snapshot().size());
    state.select(source+"!");
    assertTrue(state.snapshot().isEmpty());
    assertFalse(state.toggle(source,blocks.get(0)));
    state.select(source);
    assertTrue(blocks.get(0).collapsed(state.snapshot()));
  }

  @Test public void unsafeNestedLineBreakDoesNotHideBodyAndEscapedMarkersRemainPlain()
  {
    String source="> [!NOTE]- **title\n> body**\n\n> \\[!TIP]- Escaped\n\n"+
        "> [!INFO]\\- Escaped suffix\n\n> [!WARNING]- Real\n> Body";
    var result=plan(source);
    assertEquals(1,result.blocks.size());
    assertEquals(WARNING,result.blocks.values().iterator().next().kind);
  }

  @Test public void allFoldInsertionModesPreserveSelectionAndNewlines()
  {
    for(var type:MarkdownCallouts.Kind.values())
      for(var mode:MarkdownCallouts.Fold.values())
      {
        String source="before\r\nafter";
        var edit=MarkdownQuickInsert.prepareCallout(source,0,6,type,mode);
        assertNotNull(edit);
        assertEquals(6,edit.start);
        assertEquals(6,edit.end);
        String result=source.substring(0,edit.start)+edit.replacement+source.substring(edit.end);
        var block=plan(result).blocks.values().iterator().next();
        assertEquals(type,block.kind);
        assertEquals(mode,block.fold);
        assertTrue(result.endsWith("\r\nafter"));
        assertEquals(edit.selectionStart,edit.selectionEnd);
      }
    assertNull(MarkdownQuickInsert.prepareCallout("",0,0,NOTE,null));
  }

}
