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
}
