package app.organicmaps.maplayer;

import org.junit.Test;
import static org.junit.Assert.*;

public class QrPointPayloadTest
{
  @Test public void acceptsPointsOnly()
  {
    assertEquals("geo:56.949600,24.105200", QrPointPayload.normalize("geo:56.9496,24.1052"));
    assertEquals("geo:-90.000000,180.000000", QrPointPayload.normalize("GEO:-90,+180"));
    for (String invalid : new String[] {"https://example.test", "geo:91,0", "geo:0,181",
        "geo:NaN,0", "geo:0,0?q=test", "geo:0,0;u=10", "geo:0,0\nhttps://example.test",
        "intent://scan", "geo:0,Infinity", ""})
      assertNull(invalid, QrPointPayload.normalize(invalid));
  }
}
