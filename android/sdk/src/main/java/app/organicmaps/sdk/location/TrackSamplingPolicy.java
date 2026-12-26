package app.organicmaps.sdk.location;

/** One session's recording policy, independent of Android and storage. Distances are
 * displacement from the last recorded fix; elapsed time is monotonic, UTC is for export. */
public final class TrackSamplingPolicy
{
  public enum Mode { TIME, DISTANCE, EITHER, BOTH }
  public static final long MAX_AGE_NS = 15_000_000_000L;
  public static final int DEFAULT_SECONDS = 5, DEFAULT_METERS = 10, DEFAULT_ACCURACY = 30;
  public final Mode mode;
  public final int seconds, meters, accuracy;
  private final long startedNs;
  private long lastSeenNs, lastAcceptedNs, lastUtcMs;
  private double lastLat, lastLon;

  public TrackSamplingPolicy(Mode mode,int seconds,int meters,int accuracy,long startedNs)
  { this(mode,seconds,meters,accuracy,startedNs,0); }

  public TrackSamplingPolicy(Mode mode,int seconds,int meters,int accuracy,long startedNs,long minimumUtcMs)
  {
    if (mode == null || seconds < 1 || seconds > 3600 || meters < 1 || meters > 10000 ||
        accuracy < 1 || accuracy > 250 || startedNs < 0 || minimumUtcMs < 0)
      throw new IllegalArgumentException("Invalid recording policy");
    this.mode=mode; this.seconds=seconds; this.meters=meters; this.accuracy=accuracy;
    this.startedNs=startedNs;
    lastUtcMs=minimumUtcMs;
  }

  public static final String DEFAULT_SETTINGS = "TIME,5,10,30";

  public static TrackSamplingPolicy parse(String settings,long startedNs,long minimumUtcMs)
  {
    String[] parts=settings.split(",",-1);
    if (parts.length != 4) throw new IllegalArgumentException("Invalid recording settings");
    return new TrackSamplingPolicy(Mode.valueOf(parts[0]),Integer.parseInt(parts[1]),
        Integer.parseInt(parts[2]),Integer.parseInt(parts[3]),startedNs,minimumUtcMs);
  }

  public String encode() { return mode.name()+","+seconds+","+meters+","+accuracy; }

  public boolean accept(long fixNs,long utcMs,long nowNs,double lat,double lon,double horizontalAccuracy,boolean mock)
  {
    if (mock || fixNs <= 0 || fixNs < startedNs || fixNs <= lastSeenNs || nowNs < fixNs ||
        nowNs-fixNs > MAX_AGE_NS || utcMs <= 0 ||
        !(lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180) ||
        !(horizontalAccuracy > 0 && horizontalAccuracy <= accuracy))
      return false;
    lastSeenNs=fixNs;
    // The existing native track and KML store require ordered UTC timestamps.
    if (utcMs <= lastUtcMs) return false;
    if (lastAcceptedNs != 0)
    {
      boolean time = fixNs-lastAcceptedNs >= seconds*1_000_000_000L;
      boolean distance = displacement(lastLat,lastLon,lat,lon) >= meters;
      boolean due = switch (mode)
      {
        case TIME -> time;
        case DISTANCE -> distance;
        case EITHER -> time || distance;
        case BOTH -> time && distance;
      };
      if (!due) return false;
    }
    lastAcceptedNs=fixNs; lastUtcMs=utcMs; lastLat=lat; lastLon=lon;
    return true;
  }

  static double displacement(double aLat,double aLon,double bLat,double bLon)
  {
    double dLat=Math.toRadians(bLat-aLat), dLon=Math.toRadians(bLon-aLon);
    double s=Math.sin(dLat/2), t=Math.sin(dLon/2);
    double h=s*s+Math.cos(Math.toRadians(aLat))*Math.cos(Math.toRadians(bLat))*t*t;
    return 2*6371008.8*Math.asin(Math.sqrt(Math.max(0,Math.min(1,h))));
  }
}
