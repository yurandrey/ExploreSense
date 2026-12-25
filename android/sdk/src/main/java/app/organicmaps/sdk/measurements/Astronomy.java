package app.organicmaps.sdk.measurements;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Approximate offline ephemeris for the 20th and 21st centuries.
 * Azimuth clockwise from true north; altitude geometric, not refracted.
 * Low-precision solar/lunar orbital elements and lunar perturbations:
 * https://www.stjarnhimlen.se/comp/ppcomp.html (Schlyter, after van Flandern/Pulkkinen).
 * Standard horizon definitions: https://aa.usno.navy.mil/faq/RST_defs.
 * Polaris ICRS J2000 coordinates: SIMBAD, van Leeuwen 2007; IAU 1976 precession.
 * Not a survey-grade or safety-critical navigation ephemeris. */
public final class Astronomy
{
  public static final double SUN_HORIZON = -0.833;
  public static final double MOON_HORIZON = -0.833;
  private static final long MIN_MS = -2209161600000L; // includes local-zone boundary
  private static final long MAX_MS = 4134758400000L; // includes seven-day calendar boundary
  private static final long STEP_MS = 300_000;
  public enum Body { SUN, MOON, POLARIS }

  public static final class Horizontal
  {
    public final double azimuthDeg, altitudeDeg;
    private Horizontal(double azimuthDeg, double altitudeDeg)
    {
      this.azimuthDeg = azimuthDeg;
      this.altitudeDeg = altitudeDeg;
    }
  }

  public static final class LunarPhase
  {
    /** 0=new, 1=waxing crescent, 2=first quarter, 3=waxing gibbous,
     * 4=full, 5=waning gibbous, 6=last quarter, 7=waning crescent.
     * Nearest phase sector, not the instant of an exact principal phase. */
    public final int sector;
    public final double illuminated;
    private LunarPhase(int sector, double illuminated)
    {
      this.sector = sector;
      this.illuminated = illuminated;
    }
  }

  public static final class DayEvents
  {
    public final List<Long> rises, sets;
    public final long aboveMs;
    private DayEvents(List<Long> rises, List<Long> sets, long aboveMs)
    {
      this.rises = Collections.unmodifiableList(rises);
      this.sets = Collections.unmodifiableList(sets);
      this.aboveMs = aboveMs;
    }
  }

  public static final class Shadow
  {
    public final double lengthM, azimuthDeg, northRelativeDeg;
    private Shadow(double lengthM, double azimuthDeg)
    {
      this.lengthM = lengthM;
      this.azimuthDeg = azimuthDeg;
      northRelativeDeg = normalize(-azimuthDeg);
    }
  }

  private static final class Ecliptic
  {
    final double lon, lat, radius;
    Ecliptic(double lon, double lat, double radius)
    {
      this.lon = lon;
      this.lat = lat;
      this.radius = radius;
    }
  }

  private Astronomy() {}

  private static double rad(double degrees) { return Math.toRadians(degrees); }
  private static double deg(double radians) { return Math.toDegrees(radians); }
  private static double sin(double degrees) { return Math.sin(rad(degrees)); }
  private static double cos(double degrees) { return Math.cos(rad(degrees)); }

  private static double normalize(double degrees)
  {
    double value = degrees % 360;
    return value < 0 ? value + 360 : value == 0 ? 0 : value;
  }

  private static double julian(long utcMs)
  {
    if (utcMs < MIN_MS || utcMs > MAX_MS) throw new IllegalArgumentException("Date outside ephemeris range");
    return utcMs / 86400000.0 + 2440587.5;
  }

  private static void validateLocation(double latitude, double longitude)
  {
    if (!(latitude >= -90 && latitude <= 90 && longitude >= -180 && longitude <= 180))
      throw new IllegalArgumentException("Invalid coordinates");
  }

  private static double kepler(double meanDeg, double eccentricity)
  {
    double m = rad(normalize(meanDeg)), e = m;
    for (int i = 0; i < 6; i++)
      e -= (e - eccentricity * Math.sin(e) - m) / (1 - eccentricity * Math.cos(e));
    return e;
  }

  private static Ecliptic sun(double day)
  {
    double m = 356.0470 + 0.9856002585 * day;
    double w = 282.9404 + 0.0000470935 * day;
    double eccentricity = 0.016709 - 1.151e-9 * day;
    double e = kepler(m, eccentricity);
    double x = Math.cos(e) - eccentricity;
    double y = Math.sqrt(1 - eccentricity * eccentricity) * Math.sin(e);
    return new Ecliptic(normalize(deg(Math.atan2(y, x)) + w), 0, Math.hypot(x, y));
  }

  private static Ecliptic moon(double day)
  {
    double node = normalize(125.1228 - 0.0529538083 * day);
    double w = normalize(318.0634 + 0.1643573223 * day);
    double m = normalize(115.3654 + 13.0649929509 * day);
    double ms = normalize(356.0470 + 0.9856002585 * day);
    double ls = ms + 282.9404 + 0.0000470935 * day;
    double lm = m + w + node;
    double d = normalize(lm - ls), f = normalize(lm - node);
    double eccentricity = 0.054900;
    double e = kepler(m, eccentricity);
    double xv = 60.2666 * (Math.cos(e) - eccentricity);
    double yv = 60.2666 * Math.sqrt(1 - eccentricity * eccentricity) * Math.sin(e);
    double radius = Math.hypot(xv, yv);
    double argument = deg(Math.atan2(yv, xv)) + w;
    double x = cos(node) * cos(argument) - sin(node) * sin(argument) * cos(5.1454);
    double y = sin(node) * cos(argument) + cos(node) * sin(argument) * cos(5.1454);
    double z = sin(argument) * sin(5.1454);
    double lon = deg(Math.atan2(y, x));
    double lat = deg(Math.atan2(z, Math.hypot(x, y)));
    lon += -1.274 * sin(m - 2*d) + 0.658 * sin(2*d) - 0.186 * sin(ms)
        - 0.059 * sin(2*m - 2*d) - 0.057 * sin(m - 2*d + ms) + 0.053 * sin(m + 2*d)
        + 0.046 * sin(2*d - ms) + 0.041 * sin(m - ms) - 0.035 * sin(d)
        - 0.031 * sin(m + ms) - 0.015 * sin(2*f - 2*d) + 0.011 * sin(m - 4*d);
    lat += -0.173 * sin(f - 2*d) - 0.055 * sin(m - f - 2*d)
        - 0.046 * sin(m + f - 2*d) + 0.033 * sin(f + 2*d) + 0.017 * sin(2*m + f);
    radius += -0.58 * cos(m - 2*d) - 0.46 * cos(2*d);
    return new Ecliptic(normalize(lon), lat, radius);
  }

  private static double sidereal(double jd, double longitude)
  {
    double d = jd - 2451545.0, t = d / 36525.0;
    return normalize(280.46061837 + 360.98564736629 * d + 0.000387933 * t*t -
        t*t*t / 38710000.0 + longitude);
  }

  private static Horizontal horizontal(double x, double y, double z, double latitude, double lst)
  {
    double meridian = x * cos(lst) + y * sin(lst);
    double east = -x * sin(lst) + y * cos(lst);
    double north = z * cos(latitude) - meridian * sin(latitude);
    double up = z * sin(latitude) + meridian * cos(latitude);
    double horizon = Math.hypot(east, north);
    double azimuth = horizon <= 1e-10 * Math.hypot(horizon, up) ?
        Double.NaN : normalize(deg(Math.atan2(east, north)));
    return new Horizontal(azimuth, deg(Math.atan2(up, horizon)));
  }

  public static Horizontal position(Body body, double latitude, double longitude, long utcMs)
  {
    validateLocation(latitude, longitude);
    double jd = julian(utcMs), day = jd - 2451543.5;
    double lst = sidereal(jd, longitude);
    if (body == Body.POLARIS)
    {
      double t = (jd - 2451545.0) / 36525.0;
      double zeta = (2306.2181*t + 0.30188*t*t + 0.017998*t*t*t) / 3600;
      double z = (2306.2181*t + 1.09468*t*t + 0.018203*t*t*t) / 3600;
      double theta = (2004.3109*t - 0.42665*t*t - 0.041833*t*t*t) / 3600;
      double ra = 37.95456067, dec = 89.26410897;
      double a = cos(dec) * sin(ra + zeta);
      double bb = cos(theta) * cos(dec) * cos(ra + zeta) - sin(theta) * sin(dec);
      double cc = sin(theta) * cos(dec) * cos(ra + zeta) + cos(theta) * sin(dec);
      double nextRa = deg(Math.atan2(a, bb)) + z;
      double nextDec = deg(Math.atan2(cc, Math.hypot(a, bb)));
      return horizontal(cos(nextDec)*cos(nextRa), cos(nextDec)*sin(nextRa),
          sin(nextDec), latitude, lst);
    }
    Ecliptic p = body == Body.SUN ? sun(day) : moon(day);
    double x = p.radius * cos(p.lat) * cos(p.lon);
    double y = p.radius * cos(p.lat) * sin(p.lon);
    double z = p.radius * sin(p.lat);
    double obliquity = 23.4393 - 3.563e-7 * day;
    double ye = y * cos(obliquity) - z * sin(obliquity);
    double ze = y * sin(obliquity) + z * cos(obliquity);
    if (body == Body.MOON)
    {
      // Moon radius is in equatorial Earth radii. Subtract the sea-level ellipsoid observer.
      double u = Math.atan(0.99664719 * Math.tan(rad(latitude)));
      double rhoCos = Math.cos(u), rhoSin = 0.99664719 * Math.sin(u);
      x -= rhoCos * cos(lst);
      ye -= rhoCos * sin(lst);
      ze -= rhoSin;
    }
    return horizontal(x, ye, ze, latitude, lst);
  }

  public static LunarPhase phase(long utcMs)
  {
    double day = julian(utcMs) - 2451543.5;
    Ecliptic s = sun(day), m = moon(day);
    double elongation = normalize(m.lon - s.lon);
    int sector = ((int) Math.floor((elongation + 22.5) / 45)) % 8;
    double fraction = (1 - cos(m.lat) * cos(elongation)) / 2;
    return new LunarPhase(sector, Math.max(0, Math.min(1, fraction)));
  }

  /** Approximate crossings in [start,end), including polar days and days of unusual duration.
   * Five-minute bracketing may miss very short grazing crossings. */
  public static DayEvents events(Body body, double latitude, double longitude, long start, long end,
                                 double horizonDeg)
  {
    validateLocation(latitude, longitude);
    julian(start);
    julian(end);
    if (end <= start || end - start > 27 * 3600000L || !(horizonDeg >= -90 && horizonDeg <= 90))
      throw new IllegalArgumentException("Invalid day or horizon");
    List<Long> rises = new ArrayList<>(), sets = new ArrayList<>();
    boolean above = position(body, latitude, longitude, start).altitudeDeg >= horizonDeg;
    long litSince = above ? start : 0, duration = 0, left = start;
    while (left < end)
    {
      long right = Math.min(end, left + STEP_MS);
      boolean next = position(body, latitude, longitude, right).altitudeDeg >= horizonDeg;
      if (above != next)
      {
        long lo = left, hi = right;
        while (hi - lo > 1000)
        {
          long mid = lo + (hi - lo) / 2;
          boolean midAbove = position(body, latitude, longitude, mid).altitudeDeg >= horizonDeg;
          if (midAbove == above) lo = mid;
          else hi = mid;
        }
        long crossing = hi;
        if (next)
        {
          if (crossing < end) rises.add(crossing);
          litSince = crossing;
        }
        else
        {
          if (crossing < end) sets.add(crossing);
          duration += crossing - litSince;
        }
        above = next;
      }
      left = right;
    }
    if (above) duration += end - litSince;
    return new DayEvents(rises, sets, duration);
  }

  /** Shadow on horizontal ground from a vertical rod, only with usable daylight geometry. */
  public static Shadow shadow(Horizontal sun, double heightM)
  {
    if (sun == null || !(heightM >= 0.001 && heightM <= 1000) ||
        !(sun.altitudeDeg > 1 && sun.altitudeDeg < 89.9) || Double.isNaN(sun.azimuthDeg))
      return null;
    return new Shadow(heightM / Math.tan(rad(sun.altitudeDeg)), normalize(sun.azimuthDeg + 180));
  }
}
