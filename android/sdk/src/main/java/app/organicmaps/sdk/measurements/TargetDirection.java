package app.organicmaps.sdk.measurements;

/** WGS84 ellipsoidal shortest-geodesic initial bearing and distance (Karney).
 * No map projection or route dependence. Undefined azimuth is NaN. */
public final class TargetDirection
{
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

    var inverse = net.sf.geographiclib.Geodesic.WGS84.Inverse(latitude,longitude,targetLatitude,targetLongitude);
    // Exact antipodes, coincident points and the origin pole do not specify a unique usable heading.
    double deltaLon = Math.abs(Math.IEEEremainder(targetLongitude-longitude,360));
    boolean ambiguous = inverse.s12 == 0 || Math.abs(latitude) == 90 ||
        (latitude == -targetLatitude && deltaLon == 180);
    return new TargetDirection(inverse.s12,ambiguous ? Double.NaN :
        InstrumentMath.normalizeHeading(inverse.azi1));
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
