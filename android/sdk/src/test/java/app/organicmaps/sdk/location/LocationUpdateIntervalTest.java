package app.organicmaps.sdk.location;

import org.junit.Test;
import static org.junit.Assert.*;

public class LocationUpdateIntervalTest
{
  @Test public void choicesAndFallback()
  {
    assertEquals(1000, LocationUpdateInterval.DEFAULT_MS);
    for (int interval : LocationUpdateInterval.optionsMillis())
      assertEquals(interval, LocationUpdateInterval.normalize(interval));
    assertEquals(1000, LocationUpdateInterval.normalize(-1));
    assertEquals(1000, LocationUpdateInterval.normalize(0));
    assertEquals(1000, LocationUpdateInterval.normalize(30000));
    int[] options = LocationUpdateInterval.optionsMillis();
    options[0] = 123;
    assertEquals(500, LocationUpdateInterval.optionsMillis()[0]);
  }

  @Test public void slowerUpdatesDoNotResetProviderSelectionPrematurely()
  {
    assertEquals(5_000_000_000L, LocationUpdateInterval.providerDecisionTimeoutNanos(500));
    assertEquals(10_000_000_000L, LocationUpdateInterval.providerDecisionTimeoutNanos(5000));
    assertEquals(20_000_000_000L, LocationUpdateInterval.providerDecisionTimeoutNanos(10000));
  }
}
