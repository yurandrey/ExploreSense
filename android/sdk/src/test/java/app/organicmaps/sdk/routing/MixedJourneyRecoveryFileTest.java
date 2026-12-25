package app.organicmaps.sdk.routing;

import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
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
public class MixedJourneyRecoveryFileTest
{
  @Rule public TemporaryFolder folder = new TemporaryFolder();

  private Context localContext() throws IOException
  {
    File directory = folder.newFolder();
    return new ContextWrapper(RuntimeEnvironment.getApplication()) {
      @Override public File getFilesDir() { return directory; }
    };
  }

  @Test public void actualAtomicFileRoundTripAndStaleDiscard() throws Exception
  {
    Context context = localContext();
    var first = MixedJourneyRecovery.fromValues(new double[]{60,24,1,61,24,2,62,24});
    var second = MixedJourneyRecovery.fromValues(new double[]{61,24,2,62,24});
    assertNull(MixedJourneyRecovery.read(context));
    MixedJourneyRecovery.write(context,first);
    var restored = MixedJourneyRecovery.read(context);
    assertNotNull(restored);
    assertEquals(2,restored.legCount());
    MixedJourneyRecovery.write(context,second);
    assertFalse(MixedJourneyRecovery.clearIfUnchanged(context,restored));
    assertEquals(1,MixedJourneyRecovery.read(context).legCount());
    assertTrue(MixedJourneyRecovery.clearIfUnchanged(context,second));
    assertNull(MixedJourneyRecovery.read(context));
    MixedJourneyRecovery.clear(context);
  }

  @Test public void corruptAndOversizedFilesAreNotAccepted() throws Exception
  {
    Context context = localContext();
    File file = new File(context.getFilesDir(),"exploresense-unfinished-journey.bin");
    for (byte[] bytes : new byte[][]{new byte[16], new byte[MixedJourneyRecovery.MAX_BYTES + 1]})
    {
      try (FileOutputStream stream = new FileOutputStream(file)) { stream.write(bytes); }
      try { MixedJourneyRecovery.read(context); fail(); }
      catch (IOException expected) {}
      assertTrue(file.exists());
    }
    MixedJourneyRecovery.clear(context);
    assertNull(MixedJourneyRecovery.read(context));
  }
}
