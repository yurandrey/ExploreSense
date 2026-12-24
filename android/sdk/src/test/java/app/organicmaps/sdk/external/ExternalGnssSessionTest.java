package app.organicmaps.sdk.external;

import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

public class ExternalGnssSessionTest
{
  @Test public void diagnosticSnapshotAndDisconnect()
  {
    byte[] nmea = "$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47\r\n"
        .getBytes(StandardCharsets.US_ASCII);
    ExternalGnssSession session = new ExternalGnssSession("test_receiver");
    session.accept(nmea, nmea.length, 100);
    ExternalGnssSession.Snapshot before = session.snapshot();
    assertEquals(nmea.length, before.bytes);
    assertEquals(1L, before.sentences);
    assertEquals(0L, before.validFixes);
    assertNull(before.lastFix);
    session.tick(1_000_000_000L);
    ExternalGnssSession.Snapshot after = session.snapshot();
    assertEquals(1L, after.validFixes);
    assertNotNull(after.lastFix);
    assertEquals(48.1173, after.lastFix.latitude, 0.000001);
    session.close();
    session.accept(nmea, nmea.length, 2_000_000_000L);
    session.tick(3_000_000_000L);
    assertNull(session.snapshot().lastFix);
    assertEquals(1L, session.snapshot().validFixes);
    assertEquals(nmea.length, session.snapshot().bytes);
  }
}
