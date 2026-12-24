package app.organicmaps.sdk.location;

import org.junit.Test;
import static org.junit.Assert.*;

public class ProviderDiagnosticsTest
{
  @Test public void independentSourcesAndMonotonicIntervals()
  {
    ProviderDiagnostics diagnostics = new ProviderDiagnostics();
    diagnostics.received("network", 1_000_000_000L, 50f);
    diagnostics.accepted("network");
    diagnostics.received("gps", 2_000_000_000L, 5f);
    diagnostics.received("gps", 3_000_000_000L, 4f);
    diagnostics.received("gps", 2_000_000_000L, 7f);
    diagnostics.accepted("gps");
    ProviderDiagnostics.Stats gps = diagnostics.snapshot().get(1);
    assertEquals("gps", gps.provider);
    assertEquals(3L, gps.received);
    assertEquals(1L, gps.accepted);
    assertEquals(1_000_000_000L, gps.intervalNs);
    assertEquals(4f, gps.accuracyM, 0.001f);
    diagnostics.reset();
    assertTrue(diagnostics.snapshot().isEmpty());
  }
}
