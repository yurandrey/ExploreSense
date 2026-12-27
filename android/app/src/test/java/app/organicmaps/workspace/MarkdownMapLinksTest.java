package app.organicmaps.workspace;

import static org.junit.Assert.*;
import static app.organicmaps.workspace.MarkdownMapLinks.Kind.*;
import java.util.List;
import java.util.UUID;
import org.commonmark.parser.Parser;
import org.junit.Test;

public final class MarkdownMapLinksTest
{
  private static final UUID A=new UUID(0,1),B=new UUID(0,2);
  private static final String NOTE="[ExploreSense-note:"+B+"]";
  private static final String OBJECT="[ExploreSense-object:"+A+"]";

  @Test public void strictTypedDestinationsRoundTrip()
  {
    for(var kind:MarkdownMapLinks.Kind.values())
    {
      var ref=kind==ROUTE?new MarkdownMapLinks.Ref(kind,A,"a".repeat(64)):
          new MarkdownMapLinks.Ref(kind,A);
      assertEquals(ref,MarkdownMapLinks.parse(MarkdownMapLinks.destination(ref)));
    }
    for(String invalid:List.of("es-map:point:"+A,"es-map:track:1","es-map:track:"+A+"?x=1",
        "es-map:route:"+A+"#x","https://example.com/"+A,"es-map://track/"+A,
        "es-map:bookmark:"+A+" ","ES-MAP:bookmark:"+A,"es-map:route:"+A,"es-map:track:"+A+":"+"a".repeat(64)))
      assertNull(MarkdownMapLinks.parse(invalid));
  }

  @Test public void objectIdentityPreservesExactOriginalDescriptionAndNoteAssociation()
  {
    String original="User description\r\n\n"+NOTE;
    String result=MarkdownMapLinks.withObject(original,A);
    assertEquals("User description\r\n\n"+OBJECT+"\n"+NOTE,result);
    assertEquals("User description\r\n",MarkdownMapLinks.description(result));
    assertEquals(B.toString(),MarkdownMapLinks.noteId(result));
    assertEquals(A,MarkdownMapLinks.objectId(result));
    assertEquals(result,MarkdownMapLinks.withObject(result,A));
    try { MarkdownMapLinks.withObject(result,B); fail(); }
    catch(IllegalArgumentException expected) {}
  }

  @Test public void editingAttachingAndDetachingDoNotRemoveObjectIdentity()
  {
    String value=MarkdownMapLinks.withObject("Text",A);
    value=MarkdownMapLinks.withNote(value,B.toString());
    value=MarkdownMapLinks.withEditedDescription(value,"Renamed description");
    assertEquals("Renamed description\n"+OBJECT+"\n"+NOTE,value);
    value=MarkdownMapLinks.withNote(value,null);
    assertEquals("Renamed description\n"+OBJECT,value);
    assertNull(MarkdownMapLinks.noteId(value));
    assertEquals(A,MarkdownMapLinks.objectId(value));
    assertEquals("Renamed description",MarkdownMapLinks.description(value));
  }

  @Test public void oldNoteOnlyMarkersAndOrdinaryTextRemainCompatible()
  {
    assertEquals("Text",MarkdownMapLinks.description("Text\n"+NOTE));
    assertEquals(B.toString(),MarkdownMapLinks.noteId(NOTE));
    assertNull(MarkdownMapLinks.objectId("Text\n"+NOTE));
    assertEquals("Text",MarkdownMapLinks.withNote("Text\n"+NOTE,null));
    assertEquals("Text\n"+NOTE,MarkdownMapLinks.withEditedDescription(NOTE,"Text"));
    assertEquals("Text "+OBJECT,MarkdownMapLinks.description("Text "+OBJECT));
    assertNull(MarkdownMapLinks.objectId(OBJECT+"\nmore"));
    assertEquals("",MarkdownMapLinks.description(null));
  }

  @Test public void duplicateAndWrongTypeIdentitiesNeverResolveByGuessing()
  {
    var ref=new MarkdownMapLinks.Ref(BOOKMARK,A);
    var point=new MarkdownMapLinks.Target(BOOKMARK,A,4);
    var track=new MarkdownMapLinks.Target(TRACK,A,5);
    var route=new MarkdownMapLinks.Target(ROUTE,A,0);
    assertEquals(point,MarkdownMapLinks.resolve(ref,List.of(point,route)));
    assertNull(MarkdownMapLinks.resolve(ref,List.of(track)));
    assertNull(MarkdownMapLinks.resolve(ref,List.of(point,track)));
    assertNull(MarkdownMapLinks.resolve(ref,List.of(point,
        new MarkdownMapLinks.Target(BOOKMARK,A,6))));
    assertNull(MarkdownMapLinks.resolve(new MarkdownMapLinks.Ref(ROUTE,A,"a".repeat(64)),List.of(point,route)));
  }

  @Test public void actualMarkdownLinksAreInteractiveButCodeAndExternalSchemesAreNot()
      throws Exception
  {
    var parser=Parser.builder().build();
    var ref=new MarkdownMapLinks.Ref(TRACK,A);
    String link=MarkdownMapLinks.link(ref,"Track [north] | *literal*");
    String source=link+"\n\n\u0060"+link+"\u0060\n\n[external](https://example.com/)\n"+
        "[bad](es-map:track:1)";
    var plan=MarkdownNoteLinks.prepare(source,parser.parse(source),parser::parse);
    assertEquals(1,plan.links.size());
    assertEquals(ref,MarkdownMapLinks.parse(plan.references().get(0).target));
    var note=new WorkspaceNote(A,"","Note","");
    assertEquals(MarkdownNoteLinks.Status.MISSING,
        new MarkdownNoteLinks.Index(List.of(note)).resolve("",plan.references().get(0)).status);
  }
  @Test public void routeFingerprintRejectsSameUuidWithDifferentWaypointsOrModes()
  {
    double[] coords={0,1,2,3,4,5};
    String[] modes={"PEDESTRIAN","RULER"};
    String fingerprint=MarkdownMapLinks.routeFingerprint(coords,modes);
    var ref=new MarkdownMapLinks.Ref(ROUTE,A,fingerprint);
    assertTrue(MarkdownMapLinks.matchesRoute(ref,A,fingerprint));
    assertFalse(MarkdownMapLinks.matchesRoute(ref,B,fingerprint));
    assertEquals(fingerprint,MarkdownMapLinks.routeFingerprint(
        new double[]{-0.0,1,2,3,4,5},modes));
    assertFalse(MarkdownMapLinks.matchesRoute(ref,A,MarkdownMapLinks.routeFingerprint(
        new double[]{0,1,2,3,4,6},modes)));
    assertFalse(MarkdownMapLinks.matchesRoute(ref,A,MarkdownMapLinks.routeFingerprint(
        coords,new String[]{"RULER","PEDESTRIAN"})));
    assertEquals(ref,MarkdownMapLinks.parse(MarkdownMapLinks.destination(ref)));
    try { new MarkdownMapLinks.Ref(ROUTE,A); fail(); }
    catch(IllegalArgumentException expected) {}
    try { MarkdownMapLinks.routeFingerprint(new double[]{0,1,Double.NaN,3},new String[]{"RULER"}); fail(); }
    catch(IllegalArgumentException expected) {}
  }

  @Test public void conflictIdentityIsStableAndSeparatesOriginalsAndContent()
  {
    String hash=MarkdownMapLinks.routeFingerprint(new double[]{60,24,61,24},new String[]{"RULER"});
    UUID id=MarkdownMapLinks.routeConflictId(A,hash,"Маршрут","Заметка");
    assertEquals(id,MarkdownMapLinks.routeConflictId(A,hash,"Маршрут","Заметка"));
    assertEquals(8,id.version());
    assertEquals(2,id.variant());
    assertNotEquals(id,MarkdownMapLinks.routeConflictId(B,hash,"Маршрут","Заметка"));
    assertNotEquals(id,MarkdownMapLinks.routeConflictId(A,hash,"Другой","Заметка"));
    assertNotEquals(id,MarkdownMapLinks.routeConflictId(A,hash,"Маршрут","Другая"));
    assertNotEquals(id,MarkdownMapLinks.routeConflictId(A,"a".repeat(64),"Маршрут","Заметка"));
    assertNotEquals(MarkdownMapLinks.routeConflictId(A,hash,"a:b","c"),
        MarkdownMapLinks.routeConflictId(A,hash,"a","b:c"));
  }

  @Test public void rejectsDuplicateReorderedAndTrimActivatedMetadata()
  {
    for(String invalid:List.of(OBJECT+"\n"+OBJECT,NOTE+"\n"+NOTE,
        NOTE+"\n"+OBJECT,OBJECT+"\n"+NOTE+"\n"+NOTE,OBJECT+"  ",
        NOTE+"\r\n"))
      assertTrue(invalid,MarkdownMapLinks.ambiguousMetadata(invalid));
    for(String valid:List.of("",OBJECT,NOTE,OBJECT+"\n"+NOTE,"Text\n"+OBJECT+"\n"+NOTE,
        "Text "+OBJECT,OBJECT+"\nordinary text"))
      assertFalse(valid,MarkdownMapLinks.ambiguousMetadata(valid));
  }

  @Test public void editingNeverSilentlyStripsOrIntroducesReservedMarkers()
  {
    for(String text:List.of(OBJECT,NOTE,"Text\n"+NOTE+"  ",OBJECT+"\n"+NOTE))
      try { MarkdownMapLinks.withEditedDescription("",text); fail(text); }
      catch(IllegalArgumentException expected) {}
    try { MarkdownMapLinks.withEditedDescription(OBJECT+"\n"+OBJECT,"Text"); fail(); }
    catch(IllegalArgumentException expected) {}
    String ordinary="Example "+OBJECT+"\nordinary text";
    assertEquals(ordinary,MarkdownMapLinks.withEditedDescription("",ordinary));
    assertEquals(ordinary+"\n"+OBJECT+"\n"+NOTE,
        MarkdownMapLinks.withEditedDescription(OBJECT+"\n"+NOTE,ordinary));
  }

}
