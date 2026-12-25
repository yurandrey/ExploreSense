package app.organicmaps.sdk.measurements;

/** Foreground step-counting session; never treats the lifetime counter as session steps. */
public final class StepSession
{
  private long count;
  private long baseline = -1;
  private boolean active;

  public StepSession(long initialCount)
  {
    if (initialCount < 0) throw new IllegalArgumentException("Negative step count");
    count = initialCount;
  }

  public long count() { return count; }
  public boolean active() { return active; }
  public boolean hasBaseline() { return baseline >= 0; }

  public void start()
  {
    if (!active)
    {
      active = true;
      baseline = -1;
    }
  }

  public void pause()
  {
    active = false;
    baseline = -1;
  }

  public void reset()
  {
    pause();
    count = 0;
  }

  /** Zero the displayed count without changing listener/session state or the last hardware baseline. */
  public void resetCount() { count = 0; }

  public boolean acceptCounter(double cumulative)
  {
    if (!active || !(cumulative >= 0 && cumulative <= 9_007_199_254_740_991L) ||
        cumulative != Math.floor(cumulative)) return false;
    long next = (long) cumulative;
    if (baseline >= 0 && next >= baseline) add(next - baseline);
    // A decreasing hardware count is a new epoch, never a negative step delta.
    baseline = next;
    return true;
  }

  public boolean acceptStep()
  {
    if (!active) return false;
    add(1);
    return true;
  }

  private void add(long delta)
  {
    count = Long.MAX_VALUE - count < delta ? Long.MAX_VALUE : count + delta;
  }
}
