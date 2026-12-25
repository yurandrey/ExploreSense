package app.organicmaps.sdk.measurements;

/** Snapshot of native route profile samples: cumulative metres, altitude metres. */
public final class RouteElevation
{
  public static final int MAX_POINTS = 200_000;
  private final double[] samples;
  public final double distanceM, minM, maxM, ascentM, descentM;

  public RouteElevation(double[] pairs)
  {
    if (pairs == null || pairs.length < 4 || pairs.length % 2 != 0 ||
        pairs.length / 2 > MAX_POINTS || pairs[0] != 0)
      throw new IllegalArgumentException("Invalid route profile");
    samples = pairs.clone();
    double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY, up = 0, down = 0;
    for (int i = 0; i < samples.length; i += 2)
    {
      double d = samples[i], z = samples[i+1];
      if (!(d >= 0 && d <= 100_000_000 && z > -32768 && z <= 32767) ||
          (i > 0 && d < samples[i-2])) throw new IllegalArgumentException("Invalid sample");
      min = Math.min(min, z);
      max = Math.max(max, z);
      if (i > 0)
      {
        double delta = z - samples[i-1];
        up += Math.max(0, delta);
        down += Math.max(0, -delta);
      }
    }
    distanceM = samples[samples.length-2];
    if (distanceM <= 0) throw new IllegalArgumentException("Empty distance");
    minM = min; maxM = max; ascentM = up; descentM = down;
  }

  public int size() { return samples.length / 2; }
  public double distance(int i) { return samples[2*i]; }
  public double altitude(int i) { return samples[2*i+1]; }

  /** First sample at or after x, or size() beyond the last point. */
  public int lowerBound(double x)
  {
    int lo = 0, hi = size();
    while (lo < hi)
    {
      int mid = lo + (hi-lo)/2;
      if (distance(mid) < x) lo = mid + 1;
      else hi = mid;
    }
    return lo;
  }

  public double altitudeAt(double x)
  {
    if (!(x >= 0 && x <= distanceM)) throw new IllegalArgumentException("Distance outside profile");
    int i = lowerBound(x);
    if (i == 0 || distance(i) == x) return altitude(i);
    double k = (x-distance(i-1))/(distance(i)-distance(i-1));
    return altitude(i-1) + k*(altitude(i)-altitude(i-1));
  }

  /** Pinch anchored at old and new finger focus; panning uses a scale factor of one. */
  public double[] gestureWindow(double zoom, double start, double factor, double oldFocus, double newFocus)
  {
    if (!(zoom >= 1 && zoom <= 64 && start >= 0 && start <= distanceM && factor > 0) ||
        !Double.isFinite(factor) || !Double.isFinite(oldFocus) || !Double.isFinite(newFocus))
      throw new IllegalArgumentException("Invalid profile gesture");
    double oldWidth = distanceM / zoom;
    double nextZoom = Math.max(1, Math.min(64, zoom * factor));
    double width = distanceM / nextZoom;
    double anchor = start + oldFocus * oldWidth;
    double left = Math.max(0, Math.min(distanceM-width, anchor-newFocus*width));
    return new double[]{left, Math.min(distanceM,left+width)};
  }

  /** Horizontal visible interval. Fraction 0/1 moves to start/end. */
  public double[] window(double zoom, double fraction)
  {
    if (!(zoom >= 1 && zoom <= 64 && fraction >= 0 && fraction <= 1))
      throw new IllegalArgumentException("Invalid viewport");
    double width = distanceM / zoom;
    double start = (distanceM-width)*fraction;
    return new double[]{start, Math.min(distanceM,start+width)};
  }
}
