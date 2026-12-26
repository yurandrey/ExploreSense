package app.organicmaps.sdk.location;

import static org.junit.Assert.*;
import org.junit.Test;

public class TrackRestStopsTest
{
  @Test public void durationsAreIndependentOfClockChanges()
  {
    var stops=TrackRestStops.parse("1;10000,5000,25000,0,9000,0,0;60000,80000,20000,1,0,0,0;90000,0,-1,0,0,0,0");
    assertEquals(3,stops.size());
    assertEquals(45000,TrackRestStops.totalKnownDuration(stops));
    assertTrue(stops.get(0).hasPosition());
    assertFalse(stops.get(1).hasPosition());
    assertTrue(stops.get(1).estimated);
    assertTrue(stops.get(2).isOpen());
    assertEquals(25000,TrackRestStops.recoveredDuration(10000,35000));
    assertEquals(-1,TrackRestStops.recoveredDuration(10000,5000));
    assertEquals(0,TrackRestStops.parse("").size());
  }

  @Test public void invalidRecordsRejected()
  {
    for (String value:new String[]{"2;1,2,1,0,0,0,0","1;1,2,1,0,0,NaN,0",
        "1;1,0,5,0,0,0,0","1;1,0,-1,0,0,0,0;2,3,1,0,0,0,0","1;1,2,-2,0,0,0,0"})
    {
      try { TrackRestStops.parse(value); fail(value); }
      catch (IllegalArgumentException expected) {}
    }
  }
}
