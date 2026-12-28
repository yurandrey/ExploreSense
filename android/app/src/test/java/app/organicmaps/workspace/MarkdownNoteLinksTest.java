package app.organicmaps.workspace;

import static org.junit.Assert.*;
import static app.organicmaps.workspace.MarkdownNoteLinks.Status.*;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.parser.Parser;
import org.junit.Test;

public final class MarkdownNoteLinksTest
{
  private static final UUID A=UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID B=UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID C=UUID.fromString("33333333-3333-3333-3333-333333333333");

  private static Parser parser()
  {
    return Parser.builder().extensions(List.of(TablesExtension.create(),StrikethroughExtension.create())).build();
  }

  private static MarkdownNoteLinks.Plan plan(String text)
  {
    var p=parser();
    return MarkdownNoteLinks.prepare(text,p.parse(text),p::parse);
  }

  private static MarkdownNoteLinks.Ref ref(String text)
  {
    var refs=plan(text).references();
    assertEquals(1,refs.size());
    return refs.get(0);
  }

  private static WorkspaceNote note(UUID id,String folder,String title,String body)
  {
    return new WorkspaceNote(id,folder,title,body);
  }

  @Test public void wikiAliasesAndRepeatedNamesMapToExactText()
  {
    var result=plan("See [[Camp]] and [[Trips/Camp|Base camp]] and [[Camp]].");
    var pieces=new ArrayList<MarkdownNoteLinks.Piece>();
    for(var list:result.wiki.values()) pieces.addAll(list);
    assertEquals(3,pieces.size());
    assertEquals("Camp",pieces.get(0).ref.target);
    assertEquals("Trips/Camp",pieces.get(1).ref.target);
    assertEquals("Base camp",pieces.get(1).ref.label);
    assertTrue(pieces.get(0).end<=pieces.get(1).start);
    assertTrue(pieces.get(1).end<=pieces.get(2).start);
  }

  @Test public void codeEscapesEntitiesAndImageSyntaxAreInert()
  {
    String source="\\[[Escaped]] &#91;&#91;Entity&#93;&#93; ![[Embed]]\n\n"+
        "\u0060[[Inline]]\u0060\n\n\u0060\u0060\u0060md\n[[Fence]]\n\u0060\u0060\u0060\n\n"+
        "    [[Indented]]\n\n[[Real]]";
    var result=plan(source).references();
    assertEquals(1,result.size());
    assertEquals("Real",result.get(0).target);
  }

  @Test public void externalSchemesAbsolutePathsAndUnsupportedFragmentsAreInert()
  {
    String text="[web](https://example.com/note.md) [file](file:///a.md) "+
        "[content](content://provider/a.md) [absolute](/a.md) [query](a.md?x=1) "+
        "[fragment](a.md#section) [bad](note:123) [[A#section]]";
    assertTrue(plan(text).references().isEmpty());
  }

  @Test public void uuidLinksSurviveRenameMoveAndDuplicateTitles() throws Exception
  {
    var index=new MarkdownNoteLinks.Index(List.of(note(A,"New","Renamed",""),
        note(B,"New","Renamed","")));
    var stable=ref(MarkdownNoteLinks.stableLink(A,"Old [title] | *literal*"));
    assertEquals(A,index.resolve("Old",stable).note.id);
    assertEquals(A,index.resolve("Old",ref("[["+A+"]]")).note.id);
    assertEquals(AMBIGUOUS,index.resolve("New",ref("[[Renamed]]")).status);
    assertEquals(MISSING,index.resolve("",ref("[[Old title]]")).status);
  }

  @Test public void nameResolutionPrefersExactLocalNameThenUniqueGlobalName() throws Exception
  {
    var index=new MarkdownNoteLinks.Index(List.of(note(A,"Trips","Camp",""),
        note(B,"Other","Camp",""),note(C,"Other","Water","")));
    assertEquals(A,index.resolve("Trips",ref("[[Camp]]")).note.id);
    assertEquals(AMBIGUOUS,index.resolve("",ref("[[Camp]]")).status);
    assertEquals(C,index.resolve("",ref("[[Water]]")).note.id);
    assertEquals(MISSING,index.resolve("",ref("[[water]]")).status);
    assertEquals(B,index.resolve("Trips",ref("[[Other/Camp|Camp]]")).note.id);
  }

  @Test public void relativeMarkdownAndWikiPathsNeverTraverseOutsideLogicalRoot() throws Exception
  {
    var target=note(A,"Trips","Base camp","");
    var index=new MarkdownNoteLinks.Index(List.of(target));
    assertEquals(A,index.resolve("Trips/Day",ref("[camp](../Base%20camp.md)")).note.id);
    assertEquals(A,index.resolve("Trips/Day",ref("[[../Base camp]]")).note.id);
    assertEquals(A,index.resolve("",ref("[[/Trips/Base camp]]")).note.id);
    assertEquals(MISSING,index.resolve("",ref("[camp](../Trips/Base%20camp.md)")).status);
    String filename=WorkspaceMarkdownFile.filename(target).replace(" ","%20");
    assertEquals(A,index.resolve("Trips",ref("[camp]("+filename+")")).note.id);
    assertEquals(MISSING,index.resolve("Other",ref("[camp]("+filename+")")).status);
  }

  @Test public void tableAndTaskLabelsCanContainSimpleNoteLinks()
  {
    var result=plan("- [ ] [[Camp]]\n\n| Note | Status |\n| --- | --- |\n| [[Water]] | [camp](Camp.md) |\n");
    assertEquals(3,result.references().size());
    assertEquals(2,result.wiki.size());
    assertEquals(1,result.links.size());
  }

  @Test public void backlinksAreDeduplicatedAndOnlyIncludeResolvedSavedNotes() throws Exception
  {
    var target=note(A,"Trips","Camp","[[Camp]]");
    var source=note(B,"Trips","Plan","[[Camp]] and [[Camp]] and [stable](note:"+A+")");
    var other=note(C,"Other","Unrelated","\u0060[[Camp]]\u0060");
    var index=new MarkdownNoteLinks.Index(List.of(target,source,other));
    assertEquals(List.of(B),index.backlinks(A,parser()::parse).stream().map(n->n.id).toList());
    var ambiguous=new MarkdownNoteLinks.Index(List.of(target,
        note(B,"Other","Plan","[[Camp]]"),note(C,"Third","Camp","")));
    assertTrue(ambiguous.backlinks(A,parser()::parse).isEmpty());
  }

  @Test public void parserRejectsOverLimitRatherThanSilentlyTruncatingBacklinks()
  {
    try { plan("[[Camp]] ".repeat(2049)); fail(); }
    catch (IllegalArgumentException expected) {}
    try { new MarkdownNoteLinks.Index(List.of(note(A,"","One",""),note(A,"","Two",""))); fail(); }
    catch (java.io.IOException expected) {}
  }
  @Test public void escapedAliasInTableIsOneLinkNotTwoCells()
  {
    var result=plan("| Note | Status |\n| --- | --- |\n| [[Trips/Camp\\|Camp]] | [ ] |\n");
    assertEquals(1,result.references().size());
    assertEquals("Trips/Camp",result.references().get(0).target);
    assertEquals("Camp",result.references().get(0).label);
  }

  @Test public void slashInTitleIsNotAQualifiedPath() throws Exception
  {
    var index=new MarkdownNoteLinks.Index(List.of(note(A,"","Trips/Camp","")));
    assertEquals(MISSING,index.resolve("",ref("[[Trips/Camp]]")).status);
    assertEquals(MISSING,index.resolve("",ref("[camp](Trips/Camp.md)")).status);
    assertEquals(A,index.resolve("",ref("[camp](note:"+A+")")).note.id);
  }

  @Test public void liveLinksRetainExactIntervalsAcrossRepeatedLabelsAndCrLf()
  {
    String source="[[Camp]] and [[Trips/Camp|Base]]\r\n\r\n[Stable](note:"+A+")";
    var result=MarkdownNoteLinks.inline(source,parser()::parse);
    assertEquals(3,result.size());
    assertEquals("[[Camp]]",source.substring(result.get(0).start(),result.get(0).end()));
    assertEquals("Base",result.get(1).label());
    assertEquals("[Stable](note:"+A+")",source.substring(result.get(2).start(),result.get(2).end()));
    assertEquals("note:"+A,result.get(2).ref().target);
  }

  @Test public void liveLinksNeverActivateCodeEscapesImagesOrExternalUrls()
  {
    String source="\u0060[[Code]]\u0060\n\n\\[[Escaped]]\n\n![[Embed]]\n\n"+
        "[web](https://example.com)\n\n\u0060[code](note:"+A+")\u0060\n\n[[Real]]";
    var result=MarkdownNoteLinks.inline(source,parser()::parse);
    assertEquals(1,result.size());
    assertEquals("Real",result.get(0).ref().target);
  }

  @Test public void liveMapLinksKeepTypedIdentityAndRouteFingerprint()
  {
    var point=new MarkdownMapLinks.Ref(MarkdownMapLinks.Kind.BOOKMARK,A);
    var route=new MarkdownMapLinks.Ref(MarkdownMapLinks.Kind.ROUTE,B,"a".repeat(64));
    String source=MarkdownMapLinks.link(point,"Same")+" and "+MarkdownMapLinks.link(route,"Same");
    var result=MarkdownNoteLinks.inline(source,parser()::parse);
    assertEquals(2,result.size());
    assertEquals(point,MarkdownMapLinks.parse(result.get(0).ref().target));
    assertEquals(route,MarkdownMapLinks.parse(result.get(1).ref().target));
    assertTrue(result.get(0).end()<result.get(1).start());
  }

  @Test public void stableEscapedLabelsRemainLiteralInLiveEditor()
  {
    String label="Camp-1 [water] *north*";
    String source=MarkdownNoteLinks.stableLink(A,label);
    var result=MarkdownNoteLinks.inline(source,parser()::parse);
    assertEquals(1,result.size());
    assertEquals(label,result.get(0).label());
    assertEquals("note:"+A,result.get(0).ref().target);
    assertEquals(source,source.substring(result.get(0).start(),result.get(0).end()));
  }

}
