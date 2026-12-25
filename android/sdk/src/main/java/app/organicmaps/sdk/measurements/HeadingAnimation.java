package app.organicmaps.sdk.measurements;

/** Visual interpolation only. Times are monotonic milliseconds supplied by the caller. */
public final class HeadingAnimation
{
  public static final long DURATION_MS = 250;
  private double start = Double.NaN, target = Double.NaN;
  private long started;

  public void clear() { start = target = Double.NaN; }

  public void retarget(double heading, long now)
  {
    double normalized = InstrumentMath.normalizeHeading(heading);
    if (!Double.isFinite(normalized)) { clear(); return; }
    if (!Double.isFinite(target))
    {
      start = target = normalized;
      started = now;
      return;
    }
    if (normalized == target) return;
    start = value(now);
    target = normalized;
    started = now;
  }

  private double delta()
  {
    return (target - start + 540.0) % 360.0 - 180.0;
  }

  public double value(long now)
  {
    if (!Double.isFinite(target)) return Double.NaN;
    double f = Math.max(0.0, Math.min(1.0, (now - started) / (double) DURATION_MS));
    // Ease in/out without overshoot, including across north.
    f = f * f * (3.0 - 2.0 * f);
    return InstrumentMath.normalizeHeading(start + delta() * f);
  }

  public boolean running(long now)
  {
    return Double.isFinite(target) && start != target && now - started < DURATION_MS;
  }
}
