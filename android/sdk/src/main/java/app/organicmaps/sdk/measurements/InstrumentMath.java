package app.organicmaps.sdk.measurements;

/** Small, transport-independent instrument calculations. */
public final class InstrumentMath
{
  public static final double STANDARD_PRESSURE_PA = 101325.0;
  private static final double SCALE_M = 44330.769;
  private static final double EXPONENT = 0.190263;

  private InstrumentMath() {}

  public static double normalizeHeading(double degrees)
  {
    if (Double.isNaN(degrees) || Double.isInfinite(degrees)) return Double.NaN;
    double result = degrees % 360.0;
    return result < 0 ? result + 360.0 : result == 0 ? 0.0 : result;
  }

  public static double trueHeading(double magneticDegrees, double declinationDegrees)
  {
    return normalizeHeading(magneticDegrees + declinationDegrees);
  }

  /** ISA tropospheric pressure altitude. Not a GNSS or terrain altitude. */
  public static double pressureAltitude(double pressurePa, double referencePa)
  {
    if (!(pressurePa > 0) || !(referencePa > 0) ||
        Double.isInfinite(pressurePa) || Double.isInfinite(referencePa))
      return Double.NaN;
    return SCALE_M * (1.0 - Math.pow(pressurePa / referencePa, EXPONENT));
  }
}
