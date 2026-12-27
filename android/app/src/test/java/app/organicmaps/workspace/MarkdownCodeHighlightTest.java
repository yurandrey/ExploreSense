package app.organicmaps.workspace;

import static org.junit.Assert.*;
import java.util.List;
import org.junit.Test;

public final class MarkdownCodeHighlightTest
{
  private static List<String> values(String language,String source)
  {
    var tokens=MarkdownCodeHighlight.tokens(language,source);
    int end=0;
    for(var t:tokens)
    {
      assertTrue(t.start()>=end && t.end()>t.start() && t.end()<=source.length());
      end=t.end();
    }
    return tokens.stream().map(t->t.kind()+":"+source.substring(t.start(),t.end())).toList();
  }

  @Test public void cLikeKeywordsNumbersStringsAndCommentsDoNotOverlap()
  {
    String source="int n=0xff; // return 7\r\nconst char* s=\"while 5\"; if(n>1.5e-2) return;";
    assertEquals(List.of("KEYWORD:int","NUMBER:0xff","COMMENT:// return 7","KEYWORD:const",
        "KEYWORD:char","STRING:\"while 5\"","KEYWORD:if","NUMBER:1.5e-2","KEYWORD:return"),
        values("cpp",source));
  }

  @Test public void pythonCommentsAndTripleStringsPreserveLineEndings()
  {
    String source="def f():\n  x='''return\r\n# text'''\n  # None\n  return True";
    assertEquals(List.of("KEYWORD:def","STRING:'''return\r\n# text'''","COMMENT:# None",
        "KEYWORD:return","KEYWORD:True"),values("python",source));
  }

  @Test public void jsonStringsAndValuesAreDistinct()
  {
    assertEquals(List.of("STRING:\"true\"","KEYWORD:false","STRING:\"n\"","NUMBER:12.5",
        "STRING:\"nil\"","KEYWORD:null"),values("json","{\"true\":false,\"n\":12.5,\"nil\":null}"));
  }

  @Test public void nestedKotlinCommentsAndLanguageAliases()
  {
    assertEquals(List.of("COMMENT:/* outer /* inner */ tail */","KEYWORD:val","NUMBER:3"),
        values("KT extra","/* outer /* inner */ tail */ val n=3"));
    assertEquals(List.of("KEYWORD:let","STRING:\u0060return\u0060"),values("typescript","let s=\u0060return\u0060"));
    assertEquals(List.of("KEYWORD:public","KEYWORD:class"),values("java","public class A {}"));
  }

  @Test public void escapedQuotesAndIncompleteStringsAreBounded()
  {
    assertEquals(List.of("STRING:\"a\\\"b\"","KEYWORD:return"),values("java","\"a\\\"b\" return"));
    assertEquals(List.of("STRING:\"unfinished","KEYWORD:return"),values("java","\"unfinished\nreturn"));
    assertEquals(List.of("COMMENT:/* incomplete"),values("c","/* incomplete"));
    assertEquals(List.of(),values("cpp","myreturn count1 intValue"));
  }

  @Test public void unknownLanguagesAndLimitsFallBackToPlainCode()
  {
    assertTrue(MarkdownCodeHighlight.tokens("unknown","int n=2;").isEmpty());
    assertTrue(MarkdownCodeHighlight.tokens(null,"int n=2;").isEmpty());
    assertTrue(MarkdownCodeHighlight.tokens("c","x".repeat(65537)).isEmpty());
    assertTrue(MarkdownCodeHighlight.tokens("c","int ".repeat(4097)).isEmpty());
  }
}
