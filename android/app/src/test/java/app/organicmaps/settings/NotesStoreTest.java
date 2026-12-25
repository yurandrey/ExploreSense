package app.organicmaps.settings;

import java.io.File;
import java.io.IOException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, application = android.app.Application.class, sdk = 28)
public class NotesStoreTest
{
  @Rule public TemporaryFolder folder = new TemporaryFolder();

  @Test public void independentUnicodeNotesSurviveNewStore() throws Exception
  {
    File directory = folder.newFolder();
    NotesStore first = new NotesStore(directory);
    String a = NotesStore.newId(), b = NotesStore.newId();
    first.write(a,"Заметка\n☀");
    first.write(b,"Second");
    NotesStore restored = new NotesStore(directory);
    assertEquals(2,restored.list().size());
    assertEquals("Заметка\n☀",restored.read(a));
    restored.write(a,"Изменено");
    assertEquals("Second",restored.read(b));
    restored.delete(a);
    assertNull(restored.read(a));
    assertEquals(1,restored.list().size());
  }

  @Test public void rejectsInvalidIdAndOverlongEditWithoutOverwrite() throws Exception
  {
    NotesStore store = new NotesStore(folder.newFolder());
    String id = NotesStore.newId();
    store.write(id,"original");
    try { store.write(id,"x".repeat(NotesStore.MAX_CHARS+1)); fail(); }
    catch (IllegalArgumentException expected) {}
    assertEquals("original",store.read(id));
    try { store.write("../outside","bad"); fail(); }
    catch (IllegalArgumentException expected) {}
    assertEquals(1,store.list().size());
  }
}
