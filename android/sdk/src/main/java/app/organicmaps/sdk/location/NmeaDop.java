package app.organicmaps.sdk.location;

/** GSA dilution of precision as reported by a receiver, not inferred from accuracy.
 * Require a valid checksum and a 2D/3D fix. Missing values remain NaN. */
public final class NmeaDop
{
  public final double pdop, hdop, vdop;
  private NmeaDop(double p, double h, double v) { pdop = p; hdop = h; vdop = v; }

  public static NmeaDop parse(String input)
  {
    if (input == null || input.length() > 1024) return null;
    String line = input.trim();
    int star = line.indexOf('*');
    if (!line.startsWith("$") || star < 6 || star != line.length() - 3) return null;
    int checksum = 0;
    for (int i = 1; i < star; ++i) checksum ^= line.charAt(i);
    try
    {
      if (checksum != Integer.parseInt(line.substring(star + 1), 16)) return null;
    }
    catch (NumberFormatException ignored) { return null; }
    String[] fields = line.substring(1, star).split(",", -1);
    if (fields.length < 18 || fields[0].length() != 5 || !fields[0].endsWith("GSA") ||
        !("2".equals(fields[2]) || "3".equals(fields[2]))) return null;
    return new NmeaDop(number(fields[15]), number(fields[16]), number(fields[17]));
  }

  private static double number(String value)
  {
    try
    {
      double result = Double.parseDouble(value);
      return result > 0 && result < 1000 ? result : Double.NaN;
    }
    catch (NumberFormatException ignored) { return Double.NaN; }
  }
}
