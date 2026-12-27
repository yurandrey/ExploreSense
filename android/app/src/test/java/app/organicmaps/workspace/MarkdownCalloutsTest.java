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

  @Test public void ordinaryQuotesUnknownTypesAndFoldableSyntaxStayPlain()
  {
    var plan=plan("> Ordinary [!NOTE]\n\n> [!CUSTOM]\n\n> [!NOTE]- Fold\n\n> [!TIP]+ Fold\n\n> [!INFO]suffix");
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

}
