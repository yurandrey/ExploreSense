package app.organicmaps.sdk.measurements;

/** Static surface inclination from the upward gravity/accelerometer vector.
 * Display rotation is Android Surface rotation (0, 1, 2, 3).
 * Positive axes mean the right/top edge is higher. Not a magnetic heading. */
public final class TiltReading
{
  public final double rightDeg, topDeg, normalDeg, slopeDeg;
  public final double rightComponent, topComponent;

  private TiltReading(double x, double y, double z)
  {
    rightComponent = x;
    topComponent = y;
    rightDeg = Math.toDegrees(Math.atan2(x, Math.hypot(y, z)));
    topDeg = Math.toDegrees(Math.atan2(y, Math.hypot(x, z)));
    normalDeg = Math.toDegrees(Math.atan2(z, Math.hypot(x, y)));
    slopeDeg = Math.toDegrees(Math.atan2(Math.hypot(x, y), Math.abs(z)));
  }

  /** Return null for invalid magnitude/rotation. A plausible magnitude does not prove rest. */
  public static TiltReading fromGravity(double x, double y, double z, int rotation)
  {
    double norm = Math.hypot(Math.hypot(x, y), z);
    if (!(norm >= 7.8 && norm <= 11.8) || rotation < 0 || rotation > 3) return null;
    x /= norm;
    y /= norm;
    z /= norm;
    return switch (rotation)
    {
      case 0 -> new TiltReading(x, y, z);
      case 1 -> new TiltReading(y, -x, z);
      case 2 -> new TiltReading(-x, -y, z);
      default -> new TiltReading(-y, x, z);
    };
  }
}
