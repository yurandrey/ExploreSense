package app.organicmaps.sdk.external;

/**
 * Joins sentences for one explicitly selected receiver. Use one instance per
 * transport session. Calls must be serialized on that session's worker.
 * No inferred accuracy, wall-clock time, or position is substituted.
 */
public final class NmeaEpochAssembler
{
  public static final long MAX_ASSEMBLY_NS = 750_000_000L;
  private static final long DAY_MS = 86_400_000L;
  private final String sourceId;
  private final Listener listener;
  private long epochMs = -1;
  private long firstReceiptNs = -1;
  private long lastReceiptNs = -1;
  private long lastEmittedEpochMs = -1;
  private long lastEmissionNs = -1;
  private Nmea0183.Sentence gga, rmc, gst;
  private boolean invalidPositionSeen;

  public interface Listener { void onFix(Fix fix); }

  public static final class Fix
  {
    public final String sourceId;
    public final long receivedMonotonicNs;
    public final double utcSeconds;
    public final String utcDateDdMmYy;
    public final double latitude, longitude;
    public final double mslAltitudeM, ellipsoidAltitudeM;
    public final double speedMps, courseDegrees;
    public final double latitudeSigmaM, longitudeSigmaM, altitudeSigmaM;
    public final double hdop;
    public final int fixQuality, satellitesUsed;

    private Fix(String sourceId, long receivedNs, long epochMs,
                Nmea0183.Sentence gga, Nmea0183.Sentence rmc, Nmea0183.Sentence gst)
    {
      this.sourceId = sourceId;
      this.receivedMonotonicNs = receivedNs;
      utcSeconds = epochMs / 1000.0;
      Nmea0183.Sentence position = gga != null ? gga : rmc;
      latitude = position.latitude;
      longitude = position.longitude;
      utcDateDdMmYy = rmc == null ? "" : rmc.utcDateDdMmYy;
      mslAltitudeM = gga == null ? Double.NaN : gga.mslAltitudeM;
      ellipsoidAltitudeM = gga == null ? Double.NaN : gga.ellipsoidAltitudeM();
      speedMps = rmc == null ? Double.NaN : rmc.speedMps;
      courseDegrees = rmc == null ? Double.NaN : rmc.courseDegrees;
      latitudeSigmaM = gst == null ? Double.NaN : gst.latitudeSigmaM;
      longitudeSigmaM = gst == null ? Double.NaN : gst.longitudeSigmaM;
      altitudeSigmaM = gst == null ? Double.NaN : gst.altitudeSigmaM;
      hdop = gga == null ? Double.NaN : gga.hdop;
      fixQuality = gga == null ? -1 : gga.fixQuality;
      satellitesUsed = gga == null ? -1 : gga.satellitesUsed;
    }
  }

  public NmeaEpochAssembler(String sourceId, Listener listener)
  {
    if (sourceId == null || sourceId.isEmpty() || listener == null)
      throw new IllegalArgumentException("Source and listener required");
    this.sourceId = sourceId;
    this.listener = listener;
  }

  /** Discard pending data on disconnect, never deliver a last partial fix. */
  public void reset()
  {
    clearPending();
    lastEmittedEpochMs = -1;
    lastEmissionNs = -1;
  }

  private void clearPending()
  {
    epochMs = firstReceiptNs = lastReceiptNs = -1;
    gga = rmc = gst = null;
    invalidPositionSeen = false;
  }

  private static long forwardDelta(long next, long previous)
  {
    // At midnight the receiver's time wraps. Reject older epochs on either side.
    long delta = next - previous;
    if (delta < -DAY_MS / 2) delta += DAY_MS;
    if (delta > DAY_MS / 2) delta -= DAY_MS;
    return delta;
  }

  public void accept(Nmea0183.Sentence sentence, long receivedNs)
  {
    if (sentence == null || receivedNs < 0 || Double.isNaN(sentence.utcSeconds) ||
        Double.isInfinite(sentence.utcSeconds) ||
        sentence.utcSeconds < 0 || sentence.utcSeconds >= 86400.0)
      return; // Leap-second epochs deliberately withheld until normal UTC resumes.

    if (lastReceiptNs >= 0 && receivedNs < lastReceiptNs)
      return;
    if (lastEmissionNs >= 0 && receivedNs < lastEmissionNs)
      return;
    long nextEpoch = (long) Math.floor(sentence.utcSeconds * 1000.0 + 0.00001);
    if (epochMs >= 0 && nextEpoch != epochMs)
    {
      if (forwardDelta(nextEpoch, epochMs) <= 0) return;
      finish();
    }
    else if (epochMs >= 0 && receivedNs - firstReceiptNs >= MAX_ASSEMBLY_NS)
      finish();

    if (lastEmittedEpochMs >= 0 && forwardDelta(nextEpoch, lastEmittedEpochMs) <= 0)
      return;
    if (epochMs < 0)
    {
      epochMs = nextEpoch;
      firstReceiptNs = receivedNs;
    }
    lastReceiptNs = receivedNs;
    if (sentence.kind != Nmea0183.Kind.GST && !sentence.positionValid)
      invalidPositionSeen = true;
    switch (sentence.kind)
    {
      case GGA -> gga = sentence;
      case RMC -> rmc = sentence;
      case GST -> gst = sentence;
    }
    if (gga != null && rmc != null && gst != null)
      finish();
  }

  /** Call on transport read timeout or timer, not from a concurrent thread. */
  public void tick(long nowNs)
  {
    if (epochMs >= 0 && nowNs >= lastReceiptNs &&
        nowNs - firstReceiptNs >= MAX_ASSEMBLY_NS)
      finish();
  }

  private void finish()
  {
    long time = epochMs;
    long receipt = firstReceiptNs;
    long lastReceipt = lastReceiptNs;
    Fix fix = null;
    // Do not turn contradictory validity flags into a positive fix.
    if (!invalidPositionSeen && (gga != null || rmc != null) &&
        (gga == null || gga.positionValid) && (rmc == null || rmc.positionValid))
    {
      // GGA/RMC should represent the same solution. A 15 m mismatch is
      // conservatively rejected instead of merging unrelated measurements.
      if (gga == null || rmc == null || separationM(gga, rmc) <= 15.0)
        fix = new Fix(sourceId, receipt, time, gga, rmc, gst);
    }
    clearPending();
    // Mark invalid epochs too, preventing later fragments from reviving them.
    lastEmittedEpochMs = time;
    lastEmissionNs = lastReceipt;
    if (fix != null) listener.onFix(fix);
  }

  private static double separationM(Nmea0183.Sentence a, Nmea0183.Sentence b)
  {
    double lat1 = Math.toRadians(a.latitude);
    double lat2 = Math.toRadians(b.latitude);
    double dLat = lat2 - lat1;
    double dLon = Math.toRadians(b.longitude - a.longitude);
    double h = Math.pow(Math.sin(dLat / 2), 2) +
        Math.cos(lat1) * Math.cos(lat2) * Math.pow(Math.sin(dLon / 2), 2);
    return 12_742_000.0 * Math.asin(Math.sqrt(Math.max(0, Math.min(1, h))));
  }
}
