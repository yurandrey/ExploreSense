package app.organicmaps.sdk.widget.placepage;

import java.util.Locale;

/** Offline geographic formats. SK-42 uses the inverse of EPSG operation 15865. */
public final class ExploreCoordinates
{
  private static final double WGS_A = 6378137.0;
  private static final double WGS_F = 1.0 / 298.257223563;
  private static final double SK_A = 6378245.0;
  private static final double SK_F = 1.0 / 298.3;
  private static final double SK_E2 = SK_F * (2 - SK_F);
  private static final double ARCSECOND = Math.PI / (180 * 3600);

  private ExploreCoordinates() {}

  public static boolean valid(double lat, double lon)
  {
    return Double.isFinite(lat) && Double.isFinite(lon) && Math.abs(lat) <= 90 && Math.abs(lon) <= 180;
  }

  public static String decimal(double lat, double lon)
  {
    return valid(lat, lon) ? String.format(Locale.ROOT, "%.6f, %.6f", lat, lon) : null;
  }

  public static String decimalMinutes(double lat, double lon)
  {
    return valid(lat, lon) ? ddmPart(lat, true) + ", " + ddmPart(lon, false) : null;
  }

  private static String ddmPart(double value, boolean latitude)
  {
    long thousandths = Math.round(Math.abs(value) * 60000.0);
    long degrees = thousandths / 60000;
    long minutes = thousandths % 60000;
    char hemisphere = value < 0 ? (latitude ? 'S' : 'W') : (latitude ? 'N' : 'E');
    return String.format(Locale.ROOT, "%d° %02d.%03d′ %c", degrees, minutes / 1000, minutes % 1000, hemisphere);
  }

  public static String geoUri(double lat, double lon)
  {
    return valid(lat, lon) ? String.format(Locale.ROOT, "geo:%.6f,%.6f", lat, lon) : null;
  }

  /** A broad screening envelope only, not a country-boundary validity test. */
  public static boolean inSk42Envelope(double lat, double lon)
  {
    return valid(lat, lon) && lat >= 35 && lat <= 83 && (lon >= 18 || lon <= -169);
  }

  /** Approximate 2D conversion; input ellipsoidal height is zero, not measured elevation. */
  public static double[] wgs84ToSk42(double lat, double lon)
  {
    if (!inSk42Envelope(lat, lon))
      return null;
    double b = Math.toRadians(lat), l = Math.toRadians(lon);
    double e2 = WGS_F * (2 - WGS_F), sinB = Math.sin(b), cosB = Math.cos(b);
    double n = WGS_A / Math.sqrt(1 - e2 * sinB * sinB);
    double x = n * cosB * Math.cos(l) - 25.0;
    double y = n * cosB * Math.sin(l) + 141.0;
    double z = n * (1 - e2) * sinB + 78.5;
    // EPSG:15865 forward coordinate-frame rotations: (0, -0.35, -0.736) arcsec.
    // Invert the small-angle rotation; the second-order residual is below 0.1 mm.
    double ry = -0.35 * ARCSECOND, rz = -0.736 * ARCSECOND;
    double sx = x - rz * y + ry * z;
    double sy = y + rz * x;
    double sz = z - ry * x;
    double p = Math.hypot(sx, sy);
    double phi = Math.atan2(sz, p * (1 - SK_E2));
    for (int i = 0; i < 10; i++)
    {
      double sinPhi = Math.sin(phi);
      double nn = SK_A / Math.sqrt(1 - SK_E2 * sinPhi * sinPhi);
      phi = Math.atan2(sz + SK_E2 * nn * sinPhi, p);
    }
    return new double[] {Math.toDegrees(phi), Math.toDegrees(Math.atan2(sy, sx))};
  }

  public static String sk42Decimal(double lat, double lon)
  {
    double[] point = wgs84ToSk42(lat, lon);
    return point == null ? null : String.format(Locale.ROOT, "≈ %.5f, %.5f", point[0], point[1]);
  }

  /** Six-degree zones, X = northing, Y = zone-prefixed easting, metres. */
  public static double[] gaussKruger(double lat, double lon)
  {
    double[] point = wgs84ToSk42(lat, lon);
    if (point == null)
      return null;
    double longitude = (point[1] + 360) % 360;
    int zone = Math.min(60, (int) (longitude / 6) + 1);
    double phi = Math.toRadians(point[0]);
    double delta = Math.toRadians(longitude - (zone * 6 - 3));
    double sin = Math.sin(phi), cos = Math.cos(phi), tan = Math.tan(phi);
    double t = tan * tan, ep2 = SK_E2 / (1 - SK_E2), c = ep2 * cos * cos;
    double a = cos * delta, a2 = a * a, a3 = a2 * a, a4 = a2 * a2, a5 = a4 * a, a6 = a3 * a3;
    double e4 = SK_E2 * SK_E2, e6 = e4 * SK_E2;
    double m = SK_A * ((1 - SK_E2 / 4 - 3 * e4 / 64 - 5 * e6 / 256) * phi
        - (3 * SK_E2 / 8 + 3 * e4 / 32 + 45 * e6 / 1024) * Math.sin(2 * phi)
        + (15 * e4 / 256 + 45 * e6 / 1024) * Math.sin(4 * phi)
        - 35 * e6 / 3072 * Math.sin(6 * phi));
    double n = SK_A / Math.sqrt(1 - SK_E2 * sin * sin);
    double northing = m + n * tan * (a2 / 2 + (5 - t + 9 * c + 4 * c * c) * a4 / 24
        + (61 - 58 * t + t * t + 600 * c - 330 * ep2) * a6 / 720);
    double easting = zone * 1000000.0 + 500000 + n * (a + (1 - t + c) * a3 / 6
        + (5 - 18 * t + t * t + 72 * c - 58 * ep2) * a5 / 120);
    return new double[] {zone, northing, easting};
  }

  public static String gaussKrugerText(double lat, double lon)
  {
    double[] point = gaussKruger(lat, lon);
    return point == null ? null : String.format(Locale.ROOT, "≈ %d · X %.0f · Y %.0f m", (int) point[0], point[1], point[2]);
  }
}
