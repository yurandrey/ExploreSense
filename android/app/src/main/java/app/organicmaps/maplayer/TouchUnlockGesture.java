package app.organicmaps.maplayer;

/** Monotonic, single-finger hold. A cancelled gesture must start with a new down. */
public final class TouchUnlockGesture
{
  public static final long HOLD_MS = 2000L;
  private long startedMs = -1;

  public void begin(long nowMs, boolean insideButton)
  {
    startedMs = insideButton && nowMs >= 0 ? nowMs : -1;
  }

  public void cancel() { startedMs = -1; }

  public boolean isHolding() { return startedMs >= 0; }

  public void update(boolean singleFingerInsideButton)
  {
    if (!singleFingerInsideButton) cancel();
  }

  public boolean ready(long nowMs)
  {
    return isHolding() && nowMs >= startedMs && nowMs - startedMs >= HOLD_MS;
  }
}
