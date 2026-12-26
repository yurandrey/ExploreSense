package app.organicmaps.workspace;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import java.io.File;
import java.io.FileOutputStream;
import java.io.DataOutputStream;
import java.util.UUID;
import java.io.IOException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, application = android.app.Application.class, sdk = 28)
public class ActiveWorkspaceTest
{
  @Test public void disconnectedSelectionIsExplicitAndSurvivesRead() throws Exception
  {
    Context context = ApplicationProvider.getApplicationContext();
    assertNull(ActiveWorkspace.read(context));
    ActiveWorkspace.disconnect(context, null);
    assertNull(ActiveWorkspace.read(context));
    assertTrue(new File(context.getNoBackupFilesDir(), "exploresense-active-workspace").isFile());
  }

  @Test public void corruptSelectionIsNotTreatedAsDisconnected() throws Exception
  {
    Context context = ApplicationProvider.getApplicationContext();
    File file = new File(context.getNoBackupFilesDir(), "exploresense-active-workspace");
    try (FileOutputStream out = new FileOutputStream(file)) { out.write(new byte[] {1, 2, 3}); }
    try { ActiveWorkspace.read(context); fail(); } catch (IOException expected) {}
    try { ActiveWorkspace.disconnect(context, null); fail(); } catch (IOException expected) {}
    assertEquals(3L, file.length());
  }

  @Test public void legacySelectionMigratesToStableEpochAndOldBindingIsRejected() throws Exception
  {
    Context context = ApplicationProvider.getApplicationContext();
    UUID id = new UUID(0, 42);
    String tree = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FExploreSense";
    File file = new File(context.getNoBackupFilesDir(), "exploresense-active-workspace");
    try (DataOutputStream out = new DataOutputStream(new FileOutputStream(file)))
    {
      out.writeInt(0x45534131);
      out.writeBoolean(true);
      out.writeLong(id.getMostSignificantBits());
      out.writeLong(id.getLeastSignificantBits());
      out.writeUTF(tree);
    }
    ActiveWorkspace first = ActiveWorkspace.read(context);
    assertNotNull(first);
    assertEquals(id, first.id);
    assertEquals(tree, first.tree.toString());
    assertEquals(first, ActiveWorkspace.read(context));
    assertEquals(first.epoch, ActiveWorkspace.ownershipEpoch(context, first));
    assertTrue(ActiveWorkspace.withOwnershipEpoch(context, first, first.epoch, () -> true));
    assertFalse(ActiveWorkspace.withOwnershipEpoch(context, first, UUID.randomUUID(), () -> true));
    ActiveWorkspace.disconnect(context, first);
    assertNull(ActiveWorkspace.read(context));
    try { ActiveWorkspace.requireCurrent(context, first); fail(); }
    catch (IOException expected) {}
  }

}
