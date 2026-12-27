package app.organicmaps.workspace;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public final class MarkdownFolderImagesTest
{
  private static final String A="attachments/"+"a".repeat(64)+".png";
  private static final String B="attachments/"+"b".repeat(64)+".jpg";

  @Test public void actualInlineImagesPreserveTitlesAltTextAndCrLf() throws Exception
  {
    String source="# Поход\r\n![Карта](<Map 1.png> \"Title\")\r\n![Фото](../photos/A%20B.JPEG)\r\n";
    var result=MarkdownFolderImages.convert("Trip",source,
        Map.of("Trip/Map 1.png",A,"photos/A B.JPEG",B)::get);
    assertEquals("# Поход\r\n![Карта](<"+A+"> \"Title\")\r\n![Фото]("+B+")\r\n",result.source());
    assertEquals(2,result.converted());
    assertEquals(0,result.unresolved());
  }

  @Test public void codeAndEscapedSyntaxAreNotReadOrModified() throws Exception
  {
    String source="\u0060![code](code.png)\u0060\n\n"+
        "\u0060\u0060\u0060md\n![fence](fence.png)\n\u0060\u0060\u0060\n\n"+
        "\\![escaped](escape.png)\n\n![real](real.png)";
    var paths=new ArrayList<String>();
    var result=MarkdownFolderImages.convert("",source,p->{paths.add(p); return A;});
    assertEquals(List.of("real.png"),paths);
    assertEquals(source.replace("![real](real.png)","![real]("+A+")"),result.source());
  }

  @Test public void unsupportedAndMissingDestinationsStayUnchanged() throws Exception
  {
    String source="![remote](https://example.com/a.png)\n![absolute](/a.png)\n"+
        "![escape](../../a.png)\n![missing](missing.png)\n![svg](x.svg)\n"+
        "![ref][r]\n\n[r]: ref.png";
    var paths=new ArrayList<String>();
    var result=MarkdownFolderImages.convert("Trip",source,p->{paths.add(p); return null;});
    assertEquals(source,result.source());
    assertEquals(List.of("Trip/missing.png"),paths);
    assertEquals(0,result.converted());
    assertEquals(6,result.unresolved());
  }

  @Test public void tableImagesAndOrdinaryLinksStayIndependent() throws Exception
  {
    String source="| Image | Link |\n| --- | --- |\n| ![x](a.png) | [x](a.png) |\n";
    var result=MarkdownFolderImages.convert("",source,p->A);
    assertEquals(source.replace("![x](a.png)","![x]("+A+")"),result.source());
    assertEquals(1,result.converted());
  }

  @Test public void relativePathsAreConfinedToExactLogicalRoot()
  {
    assertEquals("Trips/Photo.png",MarkdownFolderImages.relativePath("Trips/Day","../Photo.png"));
    assertEquals("Trips/Photo.png",MarkdownFolderImages.relativePath("Trips","./Photo.png"));
    for(String path:List.of("../x.png","%2e%2e/x.png","https://example.com/x.png","file:/x.png",
        "/x.png","//host/x.png","a%5cb.png","x.png?q=1","x.png#fragment",".git/x.png",
        "x%2520.png","a//x.png"))
      assertNull(path,MarkdownFolderImages.relativePath("",path));
  }

  @Test public void repeatedReferencesConvertIndependentlyAndLimitsFailClosed() throws Exception
  {
    String source="![a](x.png) ![b](x.png)";
    var result=MarkdownFolderImages.convert("",source,p->A);
    assertEquals("![a]("+A+") ![b]("+A+")",result.source());
    assertEquals(2,result.converted());
    String many="![a](x.png)\n".repeat(2049);
    var bounded=MarkdownFolderImages.convert("",many,p->{fail("No lookup on ambiguous limit"); return A;});
    assertEquals(many,bounded.source());
    assertEquals(0,bounded.converted());
  }
}
