package app.organicmaps.sdk.measurements;

/** Session-only pressure reference. No persistence or external sensor contract.
 * Hold the last reference briefly during loss of fixes, explicitly marked as held.
 * Quality flags are heuristic; neither input accuracy nor spread is an error bound. */
public final class AutomaticAltitudeReference
{
  private static final long HOLD_NS = 600_000_000_000L;
  private static final long FRESH_NS = 30_000_000_000L;
  private static final double MAX_CHANGE_PA_PER_SECOND = 5.0;
  private final AltitudeReferenceFilter filter = new AltitudeReferenceFilter();
  private AltitudeReferenceFilter.Estimate target;
  private double referencePa = Double.NaN;
  private long lastUpdateNs = -1;

  public void clear()
  {
    filter.clear();
    target = null;
    referencePa = Double.NaN;
    lastUpdateNs = -1;
  }

  public boolean offer(double pressurePa, long pressureNs, double altitudeM,
                       double verticalAccuracyM, long fixNs, long nowNs)
  {
    if (target != null && (nowNs < target.newestFixNs || nowNs - target.newestFixNs > HOLD_NS))
      clear();
    if (!filter.offer(pressurePa, pressureNs, altitudeM, verticalAccuracyM, fixNs, nowNs))
      return false;
    AltitudeReferenceFilter.Estimate candidate = filter.estimate(nowNs);
    if (candidate == null)
    {
      // Do not bank correction time during an inconsistent estimation window.
      // Otherwise the next valid estimate causes a catch-up step.
      lastUpdateNs = nowNs;
      return true;
    }
    if (Double.isNaN(referencePa)) referencePa = candidate.referencePa;
    else
    {
      double limit = MAX_CHANGE_PA_PER_SECOND * Math.max(0, Math.min(20.0, (nowNs - lastUpdateNs) / 1e9));
      referencePa += Math.max(-limit, Math.min(limit, candidate.referencePa - referencePa));
    }
    target = candidate;
    lastUpdateNs = nowNs;
    return true;
  }

  public enum Quality { UNAVAILABLE, PROVISIONAL, TRACKING, HELD }

  public Quality quality(long nowNs)
  {
    if (target == null || nowNs < target.newestFixNs || nowNs - target.newestFixNs > HOLD_NS)
      return Quality.UNAVAILABLE;
    if (nowNs - target.newestFixNs > FRESH_NS) return Quality.HELD;
    if (target.provisional || Math.abs(target.referencePa - referencePa) > 80.0)
      return Quality.PROVISIONAL;
    return Quality.TRACKING;
  }

  public double referencePa(long nowNs)
  {
    return quality(nowNs) == Quality.UNAVAILABLE ? Double.NaN : referencePa;
  }

  public long referenceAgeNs(long nowNs)
  {
    return quality(nowNs) == Quality.UNAVAILABLE ? -1 : nowNs - target.newestFixNs;
  }

  public int sampleCount(long nowNs)
  {
    return quality(nowNs) == Quality.UNAVAILABLE ? 0 : target.samples;
  }

  public double inputAccuracyM(long nowNs)
  {
    return quality(nowNs) == Quality.UNAVAILABLE ? Double.NaN : target.medianInputAccuracyM;
  }
}
