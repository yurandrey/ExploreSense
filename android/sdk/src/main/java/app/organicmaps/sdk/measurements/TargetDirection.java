package app.organicmaps.sdk.measurements;

/** Spherical great-circle initial bearing and straight-line surface distance.
 * No map projection or route dependence. Undefined azimuth is NaN. */
public final class TargetDirection
{
  private static final double EARTH_RADIUS_M = 6371008.8;
  public final double distanceM;
  public final double bearingDeg;

  private TargetDirection(double distanceM, double bearingDeg)
  {
    this.distanceM = distanceM;
    this.bearingDeg = bearingDeg;
  }

  public static TargetDirection between(double latitude, double longitude,
                                        double targetLatitude, double targetLongitude)
  {
    if (!(latitude >= -90 && latitude <= 90 && targetLatitude >= -90 && targetLatitude <= 90 &&
          longitude >= -180 && longitude <= 180 && targetLongitude >= -180 && targetLongitude <= 180))
      throw new IllegalArgumentException("Invalid coordinates");

    double p1 = Math.toRadians(latitude), p2 = Math.toRadians(targetLatitude);
    double d = Math.toRadians(targetLongitude - longitude);
    double y = Math.sin(d) * Math.cos(p2);
    double x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(d);
    double dot = Math.sin(p1) * Math.sin(p2) + Math.cos(p1) * Math.cos(p2) * Math.cos(d);
    double cross = Math.hypot(x, y);
    double distance = EARTH_RADIUS_M * Math.atan2(cross, dot);
    // Coincident and antipodal points have no unique initial bearing.
    double bearing = cross < 1e-12 || Math.abs(latitude) == 90 ? Double.NaN :
        InstrumentMath.normalizeHeading(Math.toDegrees(Math.atan2(y, x)));
    return new TargetDirection(distance, bearing);
  }

  public double relativeHeading(double trueHeadingDeg)
  {
    return InstrumentMath.normalizeHeading(bearingDeg - trueHeadingDeg);
  }

  /** Don't claim an actionable direction inside the location uncertainty. */
  public boolean isDirectionUsable(double horizontalAccuracyM)
  {
    return !Double.isNaN(bearingDeg) && !Double.isInfinite(horizontalAccuracyM) &&
        horizontalAccuracyM >= 0 && distanceM > Math.max(1.0, horizontalAccuracyM);
  }
}
