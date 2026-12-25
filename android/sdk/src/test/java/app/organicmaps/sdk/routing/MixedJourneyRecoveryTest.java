package app.organicmaps.sdk.routing;

import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;

public class MixedJourneyRecoveryTest
{
  private static final double[] ROUTE = {60,24,4,60.1,24.1,2,60.2,24.2};

  @Test public void roundTripAndCurrentStartPreserveModes()
      throws Exception
  {
    var snapshot = MixedJourneyRecovery.fromValues(ROUTE);
    var restored = MixedJourneyRecovery.decode(MixedJourneyRecovery.encode(snapshot));
    assertEquals(2,restored.legCount());
    var draft = restored.draftWithStart(60.05,24.05);
    assertEquals(60.05,draft.plan().points().get(0).lat,0);
    assertEquals(60.1,draft.plan().points().get(1).lat,0);
    assertEquals(MixedRoutePlan.Mode.RULER,draft.plan().modes().get(0));
    assertEquals(MixedRoutePlan.Mode.BICYCLE,draft.plan().modes().get(1));
    assertEquals(60,restored.draft().plan().points().get(0).lat,0);
  }

  @Test public void corruptedOrTruncatedBytesRejected() throws Exception
  {
    byte[] valid = MixedJourneyRecovery.encode(MixedJourneyRecovery.fromValues(ROUTE));
    for (int i = 0; i < valid.length; i++)
    {
      byte[] bad = valid.clone();
      bad[i] ^= 1;
      try { MixedJourneyRecovery.decode(bad); fail("Corrupt byte accepted: "+i); }
      catch (IOException expected) {}
      try { MixedJourneyRecovery.decode(java.util.Arrays.copyOf(valid,i)); fail("Truncated file accepted"); }
      catch (IOException expected) {}
    }
  }

  @Test public void rejectsUnsupportedModesAndDuplicatePoints()
  {
    for (double[] invalid : new double[][]{{60,24,3,61,24},{60,24,1,60,24},
        {Double.NaN,24,1,61,24},{60,24,1,90,24}})
      try { MixedJourneyRecovery.fromValues(invalid); fail(); }
      catch (IllegalArgumentException expected) {}
    try { MixedJourneyRecovery.fromValues(ROUTE).draftWithStart(60.1,24.1); fail(); }
    catch (IllegalArgumentException expected) {}
  }

  @Test public void roundTripBeyondFormerLimit() throws Exception
  {
    double[] raw = new double[2+257*3];
    for (int i = 0; i < 257; i++)
    {
      raw[2+3*i] = i%2 == 0 ? 0 : 1;
      raw[3+3*i] = (i+1)*0.01;
      raw[4+3*i] = 24;
    }
    var snapshot = MixedJourneyRecovery.decode(MixedJourneyRecovery.encode(MixedJourneyRecovery.fromValues(raw)));
    assertEquals(257,snapshot.legCount());
    assertEquals(258,snapshot.draft().plan().points().size());
  }
}
