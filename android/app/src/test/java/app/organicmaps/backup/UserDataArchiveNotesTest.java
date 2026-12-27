package app.organicmaps.backup;

import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import app.organicmaps.settings.NotesStore;
import java.io.File;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.json.JSONObject;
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
public class UserDataArchiveNotesTest
{
  @Rule public TemporaryFolder folder = new TemporaryFolder();

  private Context localContext() throws IOException
  {
    File files = folder.newFolder(), cache = folder.newFolder(), privateFiles = folder.newFolder();
    return new ContextWrapper(RuntimeEnvironment.getApplication()) {
      @Override public File getFilesDir() { return files; }
      @Override public File getCacheDir() { return cache; }
      @Override public File getNoBackupFilesDir() { return privateFiles; }
    };
  }

  private static byte[] settings()
  {
    return ("{\"format\":\"ExploreSense-settings\",\"version\":2,\"theme\":\"default\"," +
        "\"interfaceScale\":100,\"volumeZoomStep\":200,\"gpsIntervalMs\":1000,\"coordinatesFormat\":1," +
        "\"zoomButtons\":true,\"volumeZoom\":false,\"crosshair\":false,\"coverage\":false,\"coverageMaxZoom\":9," +
        "\"keepScreenOn\":false,\"mapPanel\":false,\"autoDownload\":false,\"panelFields\":[]}")
        .getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] notes()
  {
    return ("{\"format\":\"ExploreSense-notes\",\"version\":1,\"folders\":[\"Поход\",\"Поход/Пустая\"]," +
        "\"notes\":[{\"id\":\"d9e12ef0-03b3-4f34-a5b1-d5cfc680bf84\",\"folder\":\"Поход\"," +
        "\"text\":\"Текст заметки\",\"modified\":1}]}").getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] read(ZipFile zip,String name) throws Exception
  {
    try (var in = zip.getInputStream(zip.getEntry(name)); var out = new ByteArrayOutputStream())
    {
      byte[] buffer = new byte[4096];
      int n;
      while ((n = in.read(buffer)) != -1) out.write(buffer,0,n);
      return out.toByteArray();
    }
  }

  @Test public void trackSamplingSettingsArchiveV3AndLegacyV2() throws Exception
  {
    SettingsArchive.validateBytes(settings());
    JSONObject json=new JSONObject(new String(settings(),StandardCharsets.UTF_8));
    json.put("version",3);
    json.put("trackSampling","EITHER,15,20,25");
    byte[] valid=json.toString().getBytes(StandardCharsets.UTF_8);
    Context origin=localContext(), target=localContext();
    File zip=UserDataArchive.prepareExport(origin,valid,null);
    try (ZipFile archive=new ZipFile(zip))
    {
      JSONObject restored=new JSONObject(new String(read(archive,"settings.json"),StandardCharsets.UTF_8));
      assertEquals("EITHER,15,20,25",restored.getString("trackSampling"));
    }
    UserDataArchive.restoreStaged(target,zip);
    assertTrue(SettingsArchive.isPending(target));
    json.put("trackSampling","TIME,0,10,30");
    try { SettingsArchive.validateBytes(json.toString().getBytes(StandardCharsets.UTF_8)); fail(); }
    catch (org.json.JSONException expected) {}
    json.remove("trackSampling");
    try { SettingsArchive.validateBytes(json.toString().getBytes(StandardCharsets.UTF_8)); fail(); }
    catch (org.json.JSONException expected) {}
  }

  @Test public void notesOnlyExportAndRestorePreservesFolderTree() throws Exception
  {
    Context origin = localContext(), target = localContext();
    NotesStore.merge(origin,notes());
    File zip = UserDataArchive.prepareExport(origin,settings(),null);
    try (ZipFile archive = new ZipFile(zip))
    {
      assertEquals("ExploreSense-user-data-v3\n",new String(read(archive,"format.txt"),StandardCharsets.UTF_8));
      assertNull(archive.getEntry("bookmarks.kmz"));
      assertNotNull(archive.getEntry("notes.json"));
    }
    var restored = UserDataArchive.restoreStaged(target,zip);
    assertTrue(restored.notesIncluded);
    assertFalse(restored.routesIncluded);
    assertNull(restored.kmz);
    assertArrayEquals(NotesStore.snapshot(origin),NotesStore.snapshot(target));
    UserDataArchive.restoreStaged(target,zip);
    assertArrayEquals(NotesStore.snapshot(origin),NotesStore.snapshot(target));
    assertTrue(SettingsArchive.isPending(target));
  }

  @Test public void routeReferenceAndNoteSurviveFullArchive() throws Exception
  {
    Context origin = localContext(), target = localContext();
    String id = "d9e12ef0-03b3-4f34-a5b1-d5cfc680bf84";
    NotesStore.merge(origin,notes());
    var draft = new app.organicmaps.sdk.routing.MixedRouteDraft();
    var plan = draft.reconcile(new double[]{60,24,61,24},app.organicmaps.sdk.routing.MixedRoutePlan.Mode.PEDESTRIAN);
    app.organicmaps.routing.MixedRouteLibrary.save(origin,"Trip",plan);
    var entry = app.organicmaps.routing.MixedRouteLibrary.list(origin).get(0);
    app.organicmaps.routing.MixedRouteLibrary.setNote(origin,entry,app.organicmaps.settings.NoteLinks.withLink("",id));
    File zip = UserDataArchive.prepareExport(origin,settings(),null);
    var restored = UserDataArchive.restoreStaged(target,zip);
    assertTrue(restored.notesIncluded);
    assertTrue(restored.routesIncluded);
    var route = app.organicmaps.routing.MixedRouteLibrary.list(target).get(0);
    assertEquals(id,app.organicmaps.settings.NoteLinks.id(route.note));
    assertEquals("Текст заметки",NotesStore.open(target).read(id));
    assertFalse(route.note.contains("Текст заметки"));
    UserDataArchive.restoreStaged(target,zip);
    assertEquals(1,app.organicmaps.routing.MixedRouteLibrary.list(target).size());
  }

  @Test public void olderArchiveDoesNotEraseLocalNotes() throws Exception
  {
    Context origin = localContext(), target = localContext();
    NotesStore.merge(target,notes());
    byte[] before = NotesStore.snapshot(target);
    File zip = UserDataArchive.prepareExport(origin,settings(),null);
    try (ZipFile archive = new ZipFile(zip))
    {
      assertEquals("ExploreSense-user-data-v1\n",new String(read(archive,"format.txt"),StandardCharsets.UTF_8));
      assertNull(archive.getEntry("notes.json"));
    }
    assertFalse(UserDataArchive.restoreStaged(target,zip).notesIncluded);
    assertArrayEquals(before,NotesStore.snapshot(target));
  }

  @Test public void invalidNotesRejectedBeforeStagingSettings() throws Exception
  {
    Context target = localContext();
    File zip = folder.newFile();
    try (ZipOutputStream out = new ZipOutputStream(new java.io.FileOutputStream(zip)))
    {
      for (String name : new String[]{"format.txt","settings.json","notes.json"})
      {
        out.putNextEntry(new ZipEntry(name));
        out.write(name.equals("format.txt") ? "ExploreSense-user-data-v3\n".getBytes(StandardCharsets.US_ASCII) :
            name.equals("settings.json") ? settings() : new byte[]{1,2,3});
        out.closeEntry();
      }
    }
    try { UserDataArchive.restoreStaged(target,zip); fail(); }
    catch (IOException expected) {}
    assertFalse(SettingsArchive.isPending(target));
    assertNull(NotesStore.snapshot(target));
  }
  private static final byte[] PNG={(byte)137,80,78,71,13,10,26,10,1,2,3};

  private static app.organicmaps.workspace.MarkdownImageStore images(Context context) throws IOException
  {
    return new app.organicmaps.workspace.MarkdownImageStore(
        new File(context.getNoBackupFilesDir(),"exploresense-notes"));
  }

  private static byte[] notesWithImage(String reference) throws Exception
  {
    JSONObject json=new JSONObject(new String(notes(),StandardCharsets.UTF_8));
    json.getJSONArray("notes").getJSONObject(0).put("text","Фото\n![]("+reference+")");
    return json.toString().getBytes(StandardCharsets.UTF_8);
  }

  @Test public void v4ArchiveRestoresReferencedImagesAndSkipsOrphans() throws Exception
  {
    Context origin=localContext(),target=localContext();
    String ref=images(origin).put(PNG);
    byte[] other=PNG.clone(); other[8]=42;
    String orphan=images(origin).put(other);
    NotesStore.merge(origin,notesWithImage(ref));
    File zip=UserDataArchive.prepareExport(origin,settings(),null);
    try(ZipFile archive=new ZipFile(zip))
    {
      assertEquals("ExploreSense-user-data-v4\n",new String(read(archive,"format.txt"),StandardCharsets.UTF_8));
      assertArrayEquals(PNG,read(archive,ref));
      assertNull(archive.getEntry(orphan));
    }
    assertTrue(UserDataArchive.restoreStaged(target,zip).notesIncluded);
    assertArrayEquals(PNG,images(target).read(ref));
    assertArrayEquals(NotesStore.snapshot(origin),NotesStore.snapshot(target));
    UserDataArchive.restoreStaged(target,zip);
    assertArrayEquals(PNG,images(target).read(ref));
  }

  @Test public void incompleteLocalImageBackupIsRejected() throws Exception
  {
    Context origin=localContext();
    String ref=app.organicmaps.workspace.MarkdownImageStore.reference(PNG);
    NotesStore.merge(origin,notesWithImage(ref));
    try { UserDataArchive.prepareExport(origin,settings(),null); fail(); }
    catch(IOException expected) {}
  }

  @Test public void corruptImageMemberRejectsBeforeStagingSettingsOrNotes() throws Exception
  {
    Context target=localContext();
    String ref=app.organicmaps.workspace.MarkdownImageStore.reference(PNG);
    File zip=folder.newFile();
    byte[] changed=PNG.clone(); changed[8]=42;
    try(ZipOutputStream out=new ZipOutputStream(new java.io.FileOutputStream(zip)))
    {
      for(String name:new String[]{"format.txt","settings.json","notes.json",ref})
      {
        out.putNextEntry(new ZipEntry(name));
        out.write(name.equals("format.txt")?"ExploreSense-user-data-v4\n".getBytes(StandardCharsets.US_ASCII):
            name.equals("settings.json")?settings():name.equals("notes.json")?notesWithImage(ref):changed);
        out.closeEntry();
      }
    }
    try { UserDataArchive.restoreStaged(target,zip); fail(); }
    catch(IOException expected) {}
    assertFalse(SettingsArchive.isPending(target));
    assertNull(NotesStore.snapshot(target));
  }

}
