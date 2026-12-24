package app.organicmaps.sdk.location;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Per-provider health counters, containing no coordinates. All times are monotonic. */
public final class ProviderDiagnostics
{
  private final Map<String, Stats> providers = new LinkedHashMap<>();

  public static final class Stats
  {
    public final String provider;
    public long received;
    public long accepted;
    public long lastFixNs = -1;
    public long intervalNs = -1;
    public float accuracyM = Float.NaN;

    private Stats(String provider) { this.provider = provider; }
    private Stats(Stats source)
    {
      this(source.provider);
      received = source.received;
      accepted = source.accepted;
      lastFixNs = source.lastFixNs;
      intervalNs = source.intervalNs;
      accuracyM = source.accuracyM;
    }
  }

  private Stats get(String provider)
  {
    String key = provider == null || provider.isEmpty() ? "unknown" : provider;
    Stats stats = providers.get(key);
    if (stats == null)
    {
      if (providers.size() >= 15)
        key = "other";
      stats = providers.get(key);
      if (stats == null)
      {
        stats = new Stats(key);
        providers.put(key, stats);
      }
    }
    return stats;
  }

  public synchronized void received(String provider, long fixNs, float accuracyM)
  {
    Stats stats = get(provider);
    ++stats.received;
    if (fixNs > 0 && fixNs > stats.lastFixNs)
    {
      if (stats.lastFixNs > 0)
        stats.intervalNs = fixNs - stats.lastFixNs;
      stats.lastFixNs = fixNs;
      stats.accuracyM = accuracyM >= 0 && !Float.isInfinite(accuracyM) ? accuracyM : Float.NaN;
    }
  }

  public synchronized void accepted(String provider) { ++get(provider).accepted; }

  public synchronized List<Stats> snapshot()
  {
    List<Stats> copy = new ArrayList<>();
    for (Stats stats : providers.values())
      copy.add(new Stats(stats));
    return copy;
  }

  public synchronized void reset() { providers.clear(); }
}
