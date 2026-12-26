package app.organicmaps.workspace;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class AvailabilityReportTest
{
  private static final UUID W = new UUID(0, 1), D = new UUID(0, 2), R = new UUID(0, 3);
  private static final long NOW = 1700000000000L;

  @Test public void roundTripAndWrongIdentity() throws Exception
  {
    var report = new AvailabilityReport(W, D, NOW, Map.of(R, AvailabilityReport.State.AVAILABLE));
    var decoded = AvailabilityReport.decode(report.encode(), W, D);
    assertEquals(report.entries, decoded.entries);
    assertEquals(NOW, decoded.observedAt);
    assertEquals(D, decoded.device);
    try { AvailabilityReport.decode(report.encode(), D, W); fail(); }
    catch (IOException expected) {}
    byte[] damaged = report.encode();
    damaged[48] ^= 1;
    try { AvailabilityReport.decode(damaged, W, D); fail(); }
    catch (IOException expected) {}
  }

  @Test public void unchangedHeartbeatAndObservationTime() throws Exception
  {
    var first = new AvailabilityReport(W, D, NOW, Map.of());
    assertFalse(new AvailabilityReport(W, D, NOW + 1000, Map.of()).shouldPublish(first));
    assertTrue(new AvailabilityReport(W, D, NOW + AvailabilityReport.HEARTBEAT_MS, Map.of()).shouldPublish(first));
    assertTrue(new AvailabilityReport(W, D, NOW + 1, Map.of(R, AvailabilityReport.State.PENDING)).shouldPublish(first));
    assertEquals(NOW, AvailabilityReport.decode(first.encode(), W, D).observedAt);
    assertTrue(new AvailabilityReport(W, D, NOW + 100L * 24 * 3600000, Map.of()).shouldPublish(first));
    assertTrue(new AvailabilityReport(W, D, NOW - 1, Map.of()).shouldPublish(first));
    assertTrue(AvailabilityReport.decode(first.encode(), W, D).entries.isEmpty());
  }
}
