package app.organicmaps.routing;

import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import app.organicmaps.sdk.routing.MixedRouteDraft;
import app.organicmaps.sdk.routing.MixedRoutePlan;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, application = Application.class, sdk = 28)
public class MixedRouteLibraryTest
{
  @Rule public TemporaryFolder folder = new TemporaryFolder();

  private Context localContext() throws IOException
  {
    File directory = folder.newFolder();
    return new ContextWrapper(RuntimeEnvironment.getApplication()) {
      @Override public File getFilesDir() { return directory; }
    };
  }

  private MixedRoutePlan plan()
  {
    MixedRouteDraft draft = new MixedRouteDraft();
    draft.reconcile(new double[]{60,24,61,24,62,24}, MixedRoutePlan.Mode.PEDESTRIAN);
    return draft.assign(1, MixedRoutePlan.Mode.RULER);
  }

  @Test public void saveReadDeleteAndRoundTrip() throws Exception
  {
    Context context = localContext();
    assertNull(MixedRouteLibrary.snapshot(context));
    MixedRouteLibrary.save(context, "Маршрут", plan());
    var entries = MixedRouteLibrary.list(context);
    assertEquals(1, entries.size());
    var entry = entries.get(0);
    assertEquals("Маршрут", entry.name);
    assertEquals(2, entry.legCount());
    assertEquals(plan().modes(), entry.draft().plan().modes());
    assertEquals(61.0, entry.draft().plan().points().get(1).lat, 0);
    var restored = MixedRouteLibrary.decode(MixedRouteLibrary.snapshot(context)).get(0);
    assertEquals(entry.id, restored.id);
    assertEquals(entry.draft().plan().modes(), restored.draft().plan().modes());
    assertTrue(MixedRouteLibrary.delete(context, entry.id));
    assertFalse(MixedRouteLibrary.delete(context, entry.id));
    assertNull(MixedRouteLibrary.snapshot(context));
  }

  @Test public void attachedNotesSurviveBackupAndConflictingEdit() throws Exception
  {
    Context origin = localContext(), target = localContext();
    MixedRouteLibrary.save(origin,"Поход",plan());
    var old = MixedRouteLibrary.list(origin).get(0);
    assertEquals("",old.note);
    var attached = MixedRouteLibrary.setNote(origin,old,"Заметка\nТекст");
    byte[] archive = MixedRouteLibrary.snapshot(origin);
    assertEquals(2,new org.json.JSONObject(new String(archive,StandardCharsets.UTF_8)).getInt("version"));
    assertEquals("Заметка\nТекст",MixedRouteLibrary.decode(archive).get(0).note);
    MixedRouteLibrary.merge(target,archive);
    MixedRouteLibrary.merge(target,archive);
    assertEquals(1,MixedRouteLibrary.list(target).size());
    var local = MixedRouteLibrary.list(target).get(0);
    MixedRouteLibrary.setNote(target,local,"Local edit");
    MixedRouteLibrary.merge(target,archive);
    MixedRouteLibrary.merge(target,archive);
    assertEquals(2,MixedRouteLibrary.list(target).size());
    assertEquals("Local edit",MixedRouteLibrary.list(target).get(0).note);
    assertEquals(attached.note,MixedRouteLibrary.list(target).get(1).note);
    try { MixedRouteLibrary.setNote(origin,old,"stale"); fail(); }
    catch (IOException expected) {}
    var cleared = MixedRouteLibrary.setNote(origin,attached,"");
    assertEquals("",cleared.note);
    assertEquals(1,new org.json.JSONObject(new String(MixedRouteLibrary.snapshot(origin),StandardCharsets.UTF_8)).getInt("version"));
  }

  @Test public void unlinkAllPreservesNamedRoutesAndOtherReferences() throws Exception
  {
    Context context=localContext();
    String id="d9e12ef0-03b3-4f34-a5b1-d5cfc680bf84", other="d9e12ef0-03b3-4f34-a5b1-d5cfc680bf85";
    MixedRouteLibrary.save(context,"One",plan());
    MixedRouteLibrary.save(context,"Two",plan());
    MixedRouteLibrary.save(context,"Other",plan());
    var entries=MixedRouteLibrary.list(context);
    for (int i=0;i<entries.size();i++)
      MixedRouteLibrary.setNote(context,entries.get(i),app.organicmaps.settings.NoteLinks.withLink("",i<2?id:other));
    MixedRouteLibrary.detachNoteReferences(context,id);
    MixedRouteLibrary.detachNoteReferences(context,id);
    var restored=MixedRouteLibrary.list(context);
    assertEquals(3,restored.size());
    assertEquals("",restored.get(0).note);
    assertEquals("",restored.get(1).note);
    assertEquals(other,app.organicmaps.settings.NoteLinks.id(restored.get(2).note));
    for (int i=0;i<entries.size();i++)
    {
      assertEquals(entries.get(i).id,restored.get(i).id);
      assertEquals(entries.get(i).name,restored.get(i).name);
      assertEquals(entries.get(i).legCount(),restored.get(i).legCount());
    }
  }

  @Test public void mergeDoesNotOverwriteOrDuplicate() throws Exception
  {
    Context destination = localContext(), source = localContext();
    MixedRouteLibrary.save(destination, "Existing", plan());
    MixedRouteLibrary.save(source, "Imported", plan());
    byte[] bytes = MixedRouteLibrary.snapshot(source);
    MixedRouteLibrary.merge(destination, bytes);
    MixedRouteLibrary.merge(destination, bytes);
    assertEquals(2, MixedRouteLibrary.list(destination).size());
    String importedId = MixedRouteLibrary.list(source).get(0).id;
    String conflict = new String(bytes, StandardCharsets.UTF_8).replace("Imported", "Changed");
    MixedRouteLibrary.merge(destination, conflict.getBytes(StandardCharsets.UTF_8));
    MixedRouteLibrary.merge(destination, conflict.getBytes(StandardCharsets.UTF_8));
    var all = MixedRouteLibrary.list(destination);
    assertEquals(3, all.size());
    assertEquals("Imported", all.get(1).name);
    assertEquals(importedId, all.get(1).id);
    assertEquals("Changed", all.get(2).name);
    assertNotEquals(importedId, all.get(2).id);
  }

  @Test public void invalidImportsNeverChangeLibrary() throws Exception
  {
    Context context = localContext();
    MixedRouteLibrary.save(context, "Original", plan());
    byte[] original = MixedRouteLibrary.snapshot(context);
    String doc = new String(original, StandardCharsets.UTF_8);
    var duplicate = new org.json.JSONObject(doc);
    var points = duplicate.getJSONArray("routes").getJSONObject(0).getJSONArray("points");
    points.put(1, points.getJSONArray(0));
    for (String invalid : new String[]{doc+"{}", doc.replace("RULER","FLYING"),
        doc.replace("PEDESTRIAN",""), doc.replace("Original",""), duplicate.toString()})
    {
      try
      {
        MixedRouteLibrary.merge(context, invalid.getBytes(StandardCharsets.UTF_8));
        fail("Invalid archive accepted");
      }
      catch (JSONException | IOException expected) {}
      assertArrayEquals(original, MixedRouteLibrary.snapshot(context));
    }
  }

  @Test public void rejectsUnassignedAndOverlongName() throws Exception
  {
    Context context = localContext();
    MixedRouteDraft draft = new MixedRouteDraft();
    draft.reconcile(new double[]{60,24,61,24}, MixedRoutePlan.Mode.RULER);
    var changed = draft.reconcile(new double[]{60,24,60.5,24,61,24}, MixedRoutePlan.Mode.RULER);
    assertFalse(changed.ready());
    try { MixedRouteLibrary.save(context, "Incomplete", changed); fail(); }
    catch (IllegalArgumentException expected) {}
    try { MixedRouteLibrary.save(context, "a".repeat(81), plan()); fail(); }
    catch (IllegalArgumentException expected) {}
    assertNull(MixedRouteLibrary.snapshot(context));
  }
  @Test public void importPreservesSeparateIdentitiesForIdenticalRoutes() throws Exception
  {
    Context origin=localContext(), target=localContext();
    MixedRouteLibrary.save(origin,"Same",plan());
    MixedRouteLibrary.save(origin,"Same",plan());
    var source=MixedRouteLibrary.list(origin);
    byte[] archive=MixedRouteLibrary.snapshot(origin);
    MixedRouteLibrary.merge(target,archive);
    MixedRouteLibrary.merge(target,archive);
    var result=MixedRouteLibrary.list(target);
    assertEquals(2,result.size());
    assertEquals(source.get(0).id,result.get(0).id);
    assertEquals(source.get(1).id,result.get(1).id);
    assertNotEquals(result.get(0).id,result.get(1).id);
    assertEquals(result.get(0).linkFingerprint(),result.get(1).linkFingerprint());
  }

  @Test public void conflictingRouteGetsSameCopyIdentityOnIndependentDevices() throws Exception
  {
    Context origin=localContext(), a=localContext(), b=localContext();
    MixedRouteLibrary.save(origin,"Original",plan());
    byte[] original=MixedRouteLibrary.snapshot(origin);
    MixedRouteLibrary.merge(a,original);
    MixedRouteLibrary.merge(b,original);
    byte[] conflict=new String(original,StandardCharsets.UTF_8)
        .replace("Original","Changed").getBytes(StandardCharsets.UTF_8);
    MixedRouteLibrary.merge(a,conflict);
    MixedRouteLibrary.merge(b,conflict);
    var copy=MixedRouteLibrary.list(a).get(1);
    assertEquals(copy.id,MixedRouteLibrary.list(b).get(1).id);
    MixedRouteLibrary.merge(a,conflict);
    assertEquals(2,MixedRouteLibrary.list(a).size());
    MixedRouteLibrary.setNote(a,copy,"Edited conflict");
    byte[] before=MixedRouteLibrary.snapshot(a);
    try { MixedRouteLibrary.merge(a,conflict); fail("Edited copy overwritten"); }
    catch(IOException expected) {}
    assertArrayEquals(before,MixedRouteLibrary.snapshot(a));
  }

}
