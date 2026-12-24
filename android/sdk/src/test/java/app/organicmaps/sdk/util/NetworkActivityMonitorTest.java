package app.organicmaps.sdk.util;

import java.net.URL;
import org.junit.Test;
import static org.junit.Assert.*;

public class NetworkActivityMonitorTest
{
  @Test public void countsWithoutStoringPathOrCredentials() throws Exception
  {
    NetworkActivityMonitor.reset();
    NetworkActivityMonitor.Record record = NetworkActivityMonitor.attempt(
        new URL("https://cdn.example/maps/private.mwm?private=1"),
        NetworkActivityMonitor.Kind.MAP_FILE, true);
    record.received(1024);
    record.response(206);
    NetworkActivityMonitor.attempt(new URL("https://user:token@cdn.example/other"),
        NetworkActivityMonitor.Kind.MAP_FILE, false);
    assertEquals(2, NetworkActivityMonitor.snapshot().size());
    assertEquals("cdn.example", NetworkActivityMonitor.snapshot().get(0).host);
    assertEquals(1024L, NetworkActivityMonitor.snapshot().get(0).receivedBytes());
    assertEquals(206, NetworkActivityMonitor.snapshot().get(0).lastStatus());
    assertEquals(1L, NetworkActivityMonitor.snapshot().get(1).blocked());
    NetworkActivityMonitor.reset();
    assertTrue(NetworkActivityMonitor.snapshot().isEmpty());
  }
}
