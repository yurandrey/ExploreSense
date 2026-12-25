package app.organicmaps.sdk.measurements;

import java.util.ArrayDeque;

/** Short-window barometric climb-rate estimate using actual monotonic sample times.
 * The slope uses standard-pressure altitude, independent of calibration changes. */
public final class VerticalSpeedEstimator
{
  private static final long WINDOW_NS = 8_000_000_000L;
  private static final long MIN_SPAN_NS = 2_000_000_000L;
  private static final long MIN_INTERVAL_NS = 100_000_000L;
  private static final int CAPACITY = 96;
  private static final class Sample
  {
    final long timeNs;
    final double heightM;
    Sample(long timeNs, double heightM) { this.timeNs = timeNs; this.heightM = heightM; }
  }

  private final ArrayDeque<Sample> samples = new ArrayDeque<>();

  public void clear() { samples.clear(); }

  public void offer(double pressurePa, long timeNs)
  {
    double height = InstrumentMath.pressureAltitude(pressurePa, InstrumentMath.STANDARD_PRESSURE_PA);
    if (timeNs <= 0 || Double.isNaN(height) || Double.isInfinite(height) ||
        height < -500 || height > 11000) return;
    if (!samples.isEmpty())
    {
      long dt = timeNs - samples.peekLast().timeNs;
      if (dt < MIN_INTERVAL_NS) return;
      if (dt > 3_000_000_000L) clear();
    }
    samples.addLast(new Sample(timeNs, height));
    while (samples.size() > CAPACITY ||
        timeNs - samples.peekFirst().timeNs > WINDOW_NS) samples.removeFirst();
  }

  public Measurement latest(long nowNs)
  {
    if (samples.size() < 3) return null;
    long first = samples.peekFirst().timeNs, last = samples.peekLast().timeNs;
    if (nowNs < last || nowNs - last > 3_000_000_000L || last - first < MIN_SPAN_NS)
      return null;
    // Least squares with relative times avoids loss of precision from absolute clock values.
    double sumT = 0, sumH = 0, sumTT = 0, sumTH = 0;
    double initialHeight = samples.peekFirst().heightM;
    for (Sample sample : samples)
    {
      double t = (sample.timeNs - first) / 1e9;
      double height = sample.heightM - initialHeight;
      sumT += t; sumH += height; sumTT += t * t; sumTH += t * height;
    }
    int n = samples.size();
    double denominator = n * sumTT - sumT * sumT;
    if (!(denominator > 0)) return null;
    double speed = (n * sumTH - sumT * sumH) / denominator;
    return new Measurement("phone", Measurement.Quantity.VERTICAL_SPEED_MPS,
        speed, Double.NaN, last, true);
  }
}
