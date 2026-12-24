package app.organicmaps.sdk.external;

/** Transport-independent NMEA 0183 decoder. No Android or network dependency.
 * Missing values remain NaN; checksum-invalid sentences are never delivered.
 */
public final class Nmea0183
{
  public static final int MAX_SENTENCE_LENGTH = 256;
  public enum Kind { GGA, RMC, GST }

  public static final class Sentence
  {
    public final Kind kind;
    public final String talker;
    public final double utcSeconds;
    public final boolean positionValid;
    public final double latitude;
    public final double longitude;
    public final int fixQuality;
    public final int satellitesUsed;
    public final double hdop;
    public final double mslAltitudeM;
    public final double geoidSeparationM;
    public final double speedMps;
    public final double courseDegrees;
    public final String utcDateDdMmYy;
    public final double latitudeSigmaM;
    public final double longitudeSigmaM;
    public final double altitudeSigmaM;

    private Sentence(Builder b)
    {
      kind = b.kind;
      talker = b.talker;
      utcSeconds = b.utcSeconds;
      positionValid = b.positionValid;
      latitude = b.latitude;
      longitude = b.longitude;
      fixQuality = b.fixQuality;
      satellitesUsed = b.satellitesUsed;
      hdop = b.hdop;
      mslAltitudeM = b.mslAltitudeM;
      geoidSeparationM = b.geoidSeparationM;
      speedMps = b.speedMps;
      courseDegrees = b.courseDegrees;
      utcDateDdMmYy = b.utcDateDdMmYy;
      latitudeSigmaM = b.latitudeSigmaM;
      longitudeSigmaM = b.longitudeSigmaM;
      altitudeSigmaM = b.altitudeSigmaM;
    }

    /** NMEA GGA standard ellipsoid height, if both terms were supplied. */
    public double ellipsoidAltitudeM()
    {
      return mslAltitudeM + geoidSeparationM;
    }
  }

  private static final class Builder
  {
    final Kind kind;
    final String talker;
    final double utcSeconds;
    boolean positionValid;
    double latitude = Double.NaN, longitude = Double.NaN;
    int fixQuality = -1, satellitesUsed = -1;
    double hdop = Double.NaN, mslAltitudeM = Double.NaN, geoidSeparationM = Double.NaN;
    double speedMps = Double.NaN, courseDegrees = Double.NaN;
    String utcDateDdMmYy = "";
    double latitudeSigmaM = Double.NaN, longitudeSigmaM = Double.NaN, altitudeSigmaM = Double.NaN;

    Builder(Kind kind, String talker, double utcSeconds)
    {
      this.kind = kind;
      this.talker = talker;
      this.utcSeconds = utcSeconds;
    }

    void position(String lat, String ns, String lon, String ew)
    {
      latitude = coordinate(lat, ns, true);
      longitude = coordinate(lon, ew, false);
      positionValid = finite(latitude) && finite(longitude);
      if (!positionValid)
      {
        latitude = Double.NaN;
        longitude = Double.NaN;
      }
    }
  }

  private Nmea0183() {}

  /** Accepts a single ASCII sentence, without CR/LF terminator. */
  public static Sentence parse(String line)
  {
    if (line == null || line.length() < 10 || line.length() > MAX_SENTENCE_LENGTH ||
        line.charAt(0) != '$')
      return null;
    int star = line.lastIndexOf('*');
    if (star != line.length() - 3 || !line.substring(star + 1).matches("[0-9A-Fa-f]{2}"))
      return null;
    int checksum = 0;
    for (int i = 1; i < star; ++i)
    {
      char c = line.charAt(i);
      if (c < 32 || c > 126 || c == '$' || c == '*') return null;
      checksum ^= c;
    }
    if (checksum != Integer.parseInt(line.substring(star + 1), 16))
      return null;

    String[] f = line.substring(1, star).split(",", -1);
    if (f.length < 2 || !f[0].matches("[A-Z0-9]{2}(GGA|RMC|GST)"))
      return null;
    Kind kind = Kind.valueOf(f[0].substring(2));
    Builder b = new Builder(kind, f[0].substring(0, 2), utcSeconds(f[1]));
    switch (kind)
    {
    case GGA:
      if (f.length < 13) return null;
      b.fixQuality = integer(f[6]);
      b.satellitesUsed = integer(f[7]);
      b.hdop = nonnegative(f[8]);
      // 6/7/8 are estimated, manual, or simulated; never label them a GNSS fix.
      if (b.fixQuality >= 1 && b.fixQuality <= 5 && finite(b.utcSeconds))
      {
        b.position(f[2], f[3], f[4], f[5]);
        if (b.positionValid)
        {
          b.mslAltitudeM = "M".equals(f[10]) ? number(f[9]) : Double.NaN;
          b.geoidSeparationM = "M".equals(f[12]) ? number(f[11]) : Double.NaN;
        }
      }
      break;
    case RMC:
      if (f.length < 10) return null;
      if (f[9].matches("[0-9]{6}"))
        b.utcDateDdMmYy = f[9]; // Preserve receiver date; epoch conversion is a later step.
      String mode = f.length > 12 ? f[12] : "";
      if ("A".equals(f[2]) && finite(b.utcSeconds) &&
          (mode.isEmpty() || "A".equals(mode) || "D".equals(mode) ||
           "P".equals(mode) || "R".equals(mode) || "F".equals(mode)))
      {
        b.position(f[3], f[4], f[5], f[6]);
        if (b.positionValid)
        {
          b.speedMps = nonnegative(f[7]) * (1852.0 / 3600.0);
          double course = nonnegative(f[8]);
          b.courseDegrees = course < 360.0 ? course : Double.NaN;
        }
      }
      break;
    case GST:
      if (f.length < 9 || !finite(b.utcSeconds)) return null;
      // Standard deviations in metres, not HDOP and not a fabricated accuracy radius.
      b.latitudeSigmaM = nonnegative(f[6]);
      b.longitudeSigmaM = nonnegative(f[7]);
      b.altitudeSigmaM = nonnegative(f[8]);
      break;
    }
    return new Sentence(b);
  }

  private static boolean finite(double value)
  {
    return !Double.isNaN(value) && !Double.isInfinite(value);
  }

  private static double number(String text)
  {
    if (!text.matches("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)")) return Double.NaN;
    try
    {
      double value = Double.parseDouble(text);
      return finite(value) ? value : Double.NaN;
    }
    catch (NumberFormatException ignored) { return Double.NaN; }
  }

  private static double nonnegative(String text)
  {
    double value = number(text);
    return value >= 0 ? value : Double.NaN;
  }

  private static int integer(String text)
  {
    if (!text.matches("[0-9]{1,3}")) return -1;
    return Integer.parseInt(text);
  }

  private static double utcSeconds(String text)
  {
    if (!text.matches("[0-9]{6}(?:\\.[0-9]+)?")) return Double.NaN;
    int h = Integer.parseInt(text.substring(0, 2));
    int m = Integer.parseInt(text.substring(2, 4));
    double s = number(text.substring(4));
    if (h >= 24 || m >= 60 || s >= 61 || (s >= 60 && (h != 23 || m != 59)))
      return Double.NaN;
    return h * 3600.0 + m * 60.0 + s;
  }

  private static double coordinate(String text, String hemisphere, boolean lat)
  {
    int degreesDigits = lat ? 2 : 3;
    if (!text.matches("[0-9]{" + (degreesDigits + 2) + "}(?:\\.[0-9]+)?"))
      return Double.NaN;
    int degrees = Integer.parseInt(text.substring(0, degreesDigits));
    double minutes = number(text.substring(degreesDigits));
    int limit = lat ? 90 : 180;
    if (minutes >= 60 || degrees > limit || (degrees == limit && minutes > 0))
      return Double.NaN;
    boolean negative = lat ? "S".equals(hemisphere) : "W".equals(hemisphere);
    if (!negative && !(lat ? "N".equals(hemisphere) : "E".equals(hemisphere)))
      return Double.NaN;
    double value = degrees + minutes / 60.0;
    return negative ? -value : value;
  }
}
