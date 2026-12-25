package app.organicmaps.sdk.measurements;

/** WGS84 Vincenty inverse/direct; explicit spherical fallback for nonconvergent inverse.
 * All angles in degrees, lengths in metres. Bearings clockwise from true north. */
public final class Geodesy
{
  private static final double A = 6378137.0;
  private static final double F = 1.0 / 298.257223563;
  private static final double B = A * (1 - F);
  private static final double R = 6371008.8;
  private Geodesy() {}

  public static final class Inverse
  {
    public final double distanceM, initialDeg, finalDeg;
    public final boolean approximate;
    private Inverse(double distanceM, double initialDeg, double finalDeg, boolean approximate)
    {
      this.distanceM = distanceM;
      this.initialDeg = initialDeg;
      this.finalDeg = finalDeg;
      this.approximate = approximate;
    }
  }

  public static final class Point
  {
    public final double lat, lon;
    private Point(double lat, double lon) { this.lat = lat; this.lon = lon; }
  }

  public static boolean valid(double lat, double lon)
  {
    return lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180;
  }

  private static double rad(double value) { return Math.toRadians(value); }
  private static double deg(double value) { return Math.toDegrees(value); }
  private static double signed(double value)
  {
    double d = value % 360;
    return d >= 180 ? d - 360 : d < -180 ? d + 360 : d;
  }
  private static double bearing(double angle)
  {
    double d = deg(angle) % 360;
    return d < 0 ? d + 360 : d;
  }
  private static void validate(double lat, double lon)
  {
    if (!valid(lat, lon)) throw new IllegalArgumentException("Invalid coordinates");
  }

  /** Approximate inverse on mean-radius sphere; undefined azimuth at coincidence/antipodes/poles. */
  private static Inverse spherical(double lat1, double lon1, double lat2, double lon2)
  {
    double p = rad(lat1), q = rad(lat2), l = rad(signed(lon2 - lon1));
    double east = Math.cos(q) * Math.sin(l);
    double north = Math.cos(p) * Math.sin(q) - Math.sin(p) * Math.cos(q) * Math.cos(l);
    double cross = Math.hypot(east, north);
    double dot = Math.sin(p) * Math.sin(q) + Math.cos(p) * Math.cos(q) * Math.cos(l);
    double central = Math.atan2(cross, dot);
    if (cross < 1e-12)
      return new Inverse(central * R, Double.NaN, Double.NaN, true);
    double initial = Math.abs(lat1) == 90 ? Double.NaN : bearing(Math.atan2(east, north));
    double end = Math.abs(lat2) == 90 ? Double.NaN :
        bearing(Math.atan2(Math.cos(p) * Math.sin(l),
            -Math.sin(p) * Math.cos(q) + Math.cos(p) * Math.sin(q) * Math.cos(l)));
    return new Inverse(central * R, initial, end, true);
  }

  public static Inverse inverse(double lat1, double lon1, double lat2, double lon2)
  {
    validate(lat1, lon1);
    validate(lat2, lon2);
    if (lat1 == lat2 && (signed(lon2 - lon1) == 0 || Math.abs(lat1) == 90))
      return new Inverse(0, Double.NaN, Double.NaN, false);
    double u1 = Math.atan((1 - F) * Math.tan(rad(lat1)));
    double u2 = Math.atan((1 - F) * Math.tan(rad(lat2)));
    double s1 = Math.sin(u1), c1 = Math.cos(u1), s2 = Math.sin(u2), c2 = Math.cos(u2);
    double l = rad(signed(lon2 - lon1)), lambda = l;
    double sinSigma = 0, cosSigma = 0, sigma = 0, cosSqAlpha = 0, cos2M = 0;
    boolean converged = false;
    for (int i = 0; i < 200; i++)
    {
      double sl = Math.sin(lambda), cl = Math.cos(lambda);
      sinSigma = Math.hypot(c2 * sl, c1 * s2 - s1 * c2 * cl);
      cosSigma = s1 * s2 + c1 * c2 * cl;
      if (sinSigma < 1e-15) return spherical(lat1, lon1, lat2, lon2);
      sigma = Math.atan2(sinSigma, cosSigma);
      double sinAlpha = c1 * c2 * sl / sinSigma;
      cosSqAlpha = Math.max(0, 1 - sinAlpha * sinAlpha);
      cos2M = cosSqAlpha < 1e-15 ? 0 : cosSigma - 2 * s1 * s2 / cosSqAlpha;
      double correction = F / 16 * cosSqAlpha * (4 + F * (4 - 3 * cosSqAlpha));
      double next = l + (1 - correction) * F * sinAlpha *
          (sigma + correction * sinSigma * (cos2M + correction * cosSigma * (-1 + 2*cos2M*cos2M)));
      if (Math.abs(next - lambda) < 1e-12) { lambda = next; converged = true; break; }
      lambda = next;
    }
    if (!converged) return spherical(lat1, lon1, lat2, lon2);
    double usq = cosSqAlpha * (A*A - B*B) / (B*B);
    double aa = coefficientA(usq), bb = coefficientB(usq);
    double distance = B * aa * (sigma - deltaSigma(bb, sinSigma, cosSigma, cos2M));
    double sl = Math.sin(lambda), cl = Math.cos(lambda);
    double initial = Math.abs(lat1) == 90 ? Double.NaN : bearing(Math.atan2(c2*sl, c1*s2-s1*c2*cl));
    double end = Math.abs(lat2) == 90 ? Double.NaN : bearing(Math.atan2(c1*sl, -s1*c2+c1*s2*cl));
    return new Inverse(distance, initial, end, false);
  }

  private static double coefficientA(double u)
  {
    return 1 + u / 16384 * (4096 + u * (-768 + u * (320 - 175*u)));
  }

  private static double coefficientB(double u)
  {
    return u / 1024 * (256 + u * (-128 + u * (74 - 47*u)));
  }

  private static double deltaSigma(double b, double ss, double cs, double c2)
  {
    return b * ss * (c2 + b/4 * (cs * (-1 + 2*c2*c2) -
        b/6 * c2 * (-3 + 4*ss*ss) * (-3 + 4*c2*c2)));
  }

  /** Destination on WGS84, for 0 to 20,000 km. At exact poles the input heading is ambiguous. */
  public static Point direct(double lat, double lon, double azimuth, double distanceM)
  {
    validate(lat, lon);
    if (!(azimuth >= 0 && azimuth <= 360 && distanceM >= 0 && distanceM <= 20_000_000))
      throw new IllegalArgumentException("Invalid bearing or distance");
    if (distanceM == 0) return new Point(lat, lon);
    if (Math.abs(lat) == 90) throw new IllegalArgumentException("Undefined bearing at pole");
    double alpha = rad(azimuth), u = Math.atan((1 - F) * Math.tan(rad(lat)));
    double su = Math.sin(u), cu = Math.cos(u), sa = Math.sin(alpha), ca = Math.cos(alpha);
    double sigma1 = Math.atan2(Math.tan(u), ca);
    double sinAlpha = cu * sa, cosSqAlpha = Math.max(0, 1 - sinAlpha*sinAlpha);
    double usq = cosSqAlpha * (A*A - B*B) / (B*B);
    double aa = coefficientA(usq), bb = coefficientB(usq), base = distanceM / (B*aa);
    double sigma = base;
    for (int i = 0; i < 100; i++)
    {
      double next = base + deltaSigma(bb, Math.sin(sigma), Math.cos(sigma), Math.cos(2*sigma1+sigma));
      if (Math.abs(next - sigma) < 1e-12) { sigma = next; break; }
      sigma = next;
    }
    double ss = Math.sin(sigma), cs = Math.cos(sigma), c2 = Math.cos(2*sigma1+sigma);
    double tmp = su*ss - cu*cs*ca;
    double phi2 = Math.atan2(su*cs+cu*ss*ca, (1-F)*Math.hypot(sinAlpha, tmp));
    double lambda = Math.atan2(ss*sa, cu*cs-su*ss*ca);
    double cc = F/16*cosSqAlpha*(4+F*(4-3*cosSqAlpha));
    double l = lambda - (1-cc)*F*sinAlpha*(sigma+cc*ss*(c2+cc*cs*(-1+2*c2*c2)));
    return new Point(deg(phi2), signed(lon + deg(l)));
  }
}
