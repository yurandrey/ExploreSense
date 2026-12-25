package app.organicmaps.sdk.routing;

import org.junit.Test;
import static org.junit.Assert.*;

public class MixedJourneyStateTest
{
  @Test public void decodesLongTokensWithoutPrecisionLoss()
  {
    long id = 9007199254740993L;
    var state = MixedJourneyState.decode(new long[]{id,4,512,513,256,1,4,3,0});
    assertNotNull(state);
    assertEquals(id,state.id);
    assertEquals(512,state.index);
    assertEquals(256,state.sourceLeg);
    assertTrue(state.connection);
    assertEquals(MixedJourneyState.Phase.DIRECT,state.phase);
  }

  @Test public void rejectsMalformedStateAndUnsupportedMode()
  {
    assertNull(MixedJourneyState.decode(null));
    assertNull(MixedJourneyState.decode(new long[8]));
    long[] raw = {1,1,0,1,0,0,2,0,10};
    assertNotNull(MixedJourneyState.decode(raw));
    raw[5] = 3;
    assertNull(MixedJourneyState.decode(raw));
    raw[5] = 0; raw[8] = 0;
    assertNull(MixedJourneyState.decode(raw));
    raw[8] = 10; raw[7] = 3;
    assertNull(MixedJourneyState.decode(raw));
  }
}
