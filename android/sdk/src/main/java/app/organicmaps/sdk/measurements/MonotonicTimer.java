package app.organicmaps.sdk.measurements;

/** Local stopwatch or countdown measured against a monotonic millisecond clock.
 * Does not schedule alarms, wake a device, persist or consult calendar time. */
public final class MonotonicTimer
{
  public static final long MAX_DURATION_MS = (99 * 3600L + 59 * 60L + 59) * 1000;
  private final boolean countdown;
  private long duration;
  private long base;
  private long started = -1;

  public MonotonicTimer(boolean countdown, long durationMs)
  {
    this.countdown = countdown;
    if (countdown) setDuration(durationMs);
    else if (durationMs != 0) throw new IllegalArgumentException("Stopwatch duration");
  }

  public long duration() { return duration; }

  public long value(long now)
  {
    long elapsed = started < 0 || now < started ? 0 : now - started;
    if (countdown) return Math.max(0, base - elapsed);
    return Long.MAX_VALUE - base < elapsed ? Long.MAX_VALUE : base + elapsed;
  }

  public boolean running(long now)
  {
    return started >= 0 && (!countdown || value(now) > 0);
  }

  public boolean finished(long now) { return countdown && value(now) == 0; }

  public boolean start(long now)
  {
    if (now < 0 || running(now) || finished(now)) return false;
    started = now;
    return true;
  }

  public void pause(long now)
  {
    base = value(now);
    started = -1;
  }

  public void reset()
  {
    started = -1;
    base = countdown ? duration : 0;
  }

  public void setDuration(long durationMs)
  {
    if (!countdown || durationMs < 1000 || durationMs > MAX_DURATION_MS ||
        durationMs % 1000 != 0) throw new IllegalArgumentException("Invalid countdown duration");
    duration = durationMs;
    reset();
  }
}
