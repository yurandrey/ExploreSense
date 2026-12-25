package app.organicmaps.sdk.measurements;

/** Immutable countdown state. A positive deadline is an elapsed-realtime instant in the current boot. */
public final class DeadlineCountdown
{
  public final long durationMs, remainingMs, deadlineMs;

  public DeadlineCountdown(long durationMs, long remainingMs, long deadlineMs)
  {
    if (durationMs < 1000 || durationMs > MonotonicTimer.MAX_DURATION_MS ||
        durationMs % 1000 != 0 || remainingMs < 0 || remainingMs > durationMs ||
        deadlineMs < 0 || (deadlineMs > 0 && remainingMs == 0))
      throw new IllegalArgumentException("Invalid countdown");
    this.durationMs = durationMs;
    this.remainingMs = remainingMs;
    this.deadlineMs = deadlineMs;
  }

  public static DeadlineCountdown reset(long durationMs)
  {
    return new DeadlineCountdown(durationMs, durationMs, 0);
  }

  public long value(long now)
  {
    if (deadlineMs == 0) return remainingMs;
    return Math.max(0, Math.min(remainingMs, deadlineMs - Math.max(0, now)));
  }

  public boolean running(long now) { return deadlineMs > 0 && value(now) > 0; }
  public boolean due(long now) { return deadlineMs > 0 && now >= deadlineMs; }

  public DeadlineCountdown start(long now)
  {
    if (now < 0 || running(now)) return this;
    long remaining = value(now);
    if (remaining == 0) remaining = durationMs;
    if (now > Long.MAX_VALUE - remaining) throw new IllegalArgumentException("Clock overflow");
    return new DeadlineCountdown(durationMs, remaining, now + remaining);
  }

  public DeadlineCountdown pause(long now)
  {
    return new DeadlineCountdown(durationMs, value(now), 0);
  }
}
