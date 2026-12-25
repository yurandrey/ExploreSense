package app.organicmaps.sdk.measurements;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;

/**
 * Experimental, local reference estimator. Inputs must be independent, fresh MSL
 * heights (not ellipsoidal, unverified network or barometer-derived heights).
 * No Android, persistence, network, automatic activation or external-device API.
 * The reported spread is an observed consistency metric, NOT an accuracy bound.
 */
public final class AltitudeReferenceFilter
{
  private static final long WINDOW_NS = 120_000_000_000L;
  private static final long MIN_SPAN_NS = 10_000_000_000L;
  private static final long MAX_PAIR_AGE_NS = 5_000_000_000L;
  private static final int MAX_SAMPLES = 32;
  private static final int MIN_SAMPLES = 3;
  private final ArrayDeque<Sample> samples = new ArrayDeque<>();
  private long lastFixNs = -1;

  private static final class Sample
  {
    final long timeNs;
    final double referencePa;
    final double accuracyM;
    Sample(long timeNs, double referencePa, double accuracyM)
    {
      this.timeNs = timeNs;
      this.referencePa = referencePa;
      this.accuracyM = accuracyM;
    }
  }

  public static final class Estimate
  {
    public final double referencePa;
    public final double medianAbsoluteDeviationPa;
    public final long newestFixNs;
    public final int samples;
    public final double medianInputAccuracyM;
    public final boolean provisional;
    private Estimate(double referencePa, double spread, long newestFixNs, int samples, double accuracyM)
    {
      this.referencePa = referencePa;
      medianAbsoluteDeviationPa = spread;
      this.newestFixNs = newestFixNs;
      this.samples = samples;
      medianInputAccuracyM = accuracyM;
      provisional = accuracyM > 15 || samples < 5 || spread > 80;
    }
  }

  public void clear()
  {
    samples.clear();
    lastFixNs = -1;
  }

  /** Accuracy is the source's estimated MSL vertical uncertainty, in metres. */
  public boolean offer(double pressurePa, long pressureNs, double mslAltitudeM,
                       double verticalAccuracyM, long fixNs, long nowNs)
  {
    if (!(verticalAccuracyM > 0 && verticalAccuracyM <= 30) ||
        pressureNs <= 0 || fixNs <= 0 || fixNs <= lastFixNs ||
        fixNs > nowNs || pressureNs > nowNs ||
        nowNs - fixNs > 20_000_000_000L ||
        nowNs - pressureNs > 20_000_000_000L ||
        Math.abs(pressureNs - fixNs) > MAX_PAIR_AGE_NS)
      return false;
    double reference = InstrumentMath.referencePressure(pressurePa, mslAltitudeM);
    if (!InstrumentMath.validReferencePressure(reference)) return false;
    trim(nowNs);
    samples.addLast(new Sample(fixNs, reference, verticalAccuracyM));
    lastFixNs = fixNs;
    while (samples.size() > MAX_SAMPLES) samples.removeFirst();
    return true;
  }

  private void trim(long nowNs)
  {
    while (!samples.isEmpty() &&
        (nowNs < samples.peekFirst().timeNs || nowNs - samples.peekFirst().timeNs > WINDOW_NS))
      samples.removeFirst();
  }

  private static double median(ArrayList<Double> values)
  {
    Collections.sort(values);
    int middle = values.size() / 2;
    return values.size() % 2 == 0 ? (values.get(middle - 1) + values.get(middle)) / 2 : values.get(middle);
  }

  public Estimate estimate(long nowNs)
  {
    trim(nowNs);
    if (samples.size() < MIN_SAMPLES ||
        samples.peekLast().timeNs - samples.peekFirst().timeNs < MIN_SPAN_NS ||
        nowNs - samples.peekLast().timeNs > 30_000_000_000L)
      return null;
    ArrayList<Double> values = new ArrayList<>();
    for (Sample sample : samples) values.add(sample.referencePa);
    double center = median(values);
    ArrayList<Double> deviations = new ArrayList<>();
    for (double value : values) deviations.add(Math.abs(value - center));
    double spread = median(deviations);
    // Inconsistent estimates are not suitable for automatic calibration.
    if (spread > 180.0) return null;
    ArrayList<Double> accuracies = new ArrayList<>();
    for (Sample sample : samples) accuracies.add(sample.accuracyM);
    return new Estimate(center, spread, samples.peekLast().timeNs, samples.size(), median(accuracies));
  }
}
