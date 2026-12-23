package app.organicmaps.sdk.location;

/** Requested location cadence, not a guarantee of GNSS hardware throughput. */
public final class LocationUpdateInterval
{
  public static final int DEFAULT_MS = 1000;
  private static final int[] OPTIONS_MS = {500, 1000, 2000, 5000, 10000};

  private LocationUpdateInterval() {}

  public static int[] optionsMillis() { return OPTIONS_MS.clone(); }

  public static int normalize(int intervalMs)
  {
    for (int option : OPTIONS_MS)
      if (intervalMs == option)
        return intervalMs;
    return DEFAULT_MS;
  }

  public static long providerDecisionTimeoutNanos(long intervalMs)
  {
    return Math.max(5_000_000_000L, 2 * normalize((int) intervalMs) * 1_000_000L);
  }
}
