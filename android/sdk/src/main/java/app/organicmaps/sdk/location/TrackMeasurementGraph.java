package app.organicmaps.sdk.location;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Selected scalar series from the validated native geometry, independent of Android UI. */
public final class TrackMeasurementGraph
{
  private static final int STRIDE = 9;
  public static final class Point
  {
    public final int segment, index, source;
    public final long utcMs;
    public final double distance, lat, lon, value;
    public final boolean derived;
    private Point(double[] data, int i, boolean geometry)
    {
      segment = integer(data[i]); index = integer(data[i+1]);
      double utc = data[i+2];
      if (geometry ? utc != 0 : !(utc > 0 && utc < 253402300800000.0 && utc == Math.floor(utc)))
        throw new IllegalArgumentException("Invalid graph time");
      utcMs = (long)utc;
      distance = data[i+3]; lat = data[i+4]; lon = data[i+5]; value = data[i+6];
      source = integer(data[i+7]);
      if (!(distance >= 0 && Double.isFinite(distance) && lat >= -90 && lat <= 90 &&
            lon >= -180 && lon <= 180 && Math.abs(value) <= 1e30 &&
            (geometry ? source == 0 && data[i+8] == 0 : source >= 1 && source <= 5) &&
            (data[i+8] == 0 || data[i+8] == 1)))
        throw new IllegalArgumentException("Invalid graph point");
      derived = data[i+8] == 1;
    }
  }

  public static final int DATUM_UNKNOWN=0, DATUM_WGS84_ELLIPSOID=1,
      DATUM_EGM2008=2, DATUM_EGM96=3;

  // Null only for original geometry; its vertical datum may be unknown.
  public final TrackMeasurements.Field field;
  public final int heightDatum;
  public final boolean geometry;
  public final boolean distanceAxis;
  public final List<List<Point>> runs;
  public final long startUtcMs;
  public final double minimum, maximum;

  private static int integer(double n)
  {
    if (!(n >= 0 && n <= Integer.MAX_VALUE && n == Math.floor(n)))
      throw new IllegalArgumentException("Invalid graph index");
    return (int)n;
  }

  public TrackMeasurementGraph(TrackMeasurements.Field field, double[] data)
  {
    this(field, data, false, false);
  }

  public static TrackMeasurementGraph originalElevation(double[] data)
  { return originalElevation(data,DATUM_UNKNOWN); }

  public static TrackMeasurementGraph originalElevation(double[] data,int datum)
  {
    if(datum<DATUM_UNKNOWN || datum>DATUM_EGM96)
      throw new IllegalArgumentException("Invalid height datum");
    return new TrackMeasurementGraph(null,data,true,true,datum);
  }

  public static boolean isAltitude(TrackMeasurements.Field field)
  {
    return field == TrackMeasurements.Field.PRESSURE_ALTITUDE ||
        field == TrackMeasurements.Field.CALIBRATED_ALTITUDE ||
        field == TrackMeasurements.Field.AUTO_ALTITUDE ||
        field == TrackMeasurements.Field.ELLIPSOID_ALTITUDE ||
        field == TrackMeasurements.Field.GNSS_EGM2008_ALTITUDE ||
        field == TrackMeasurements.Field.BAROMETER_EGM2008_ALTITUDE;
  }

  public static TrackMeasurementGraph altitudeProfile(TrackMeasurements.Field field, double[] data)
  {
    if (!isAltitude(field)) throw new IllegalArgumentException("Not an altitude field");
    return new TrackMeasurementGraph(field, data, false, true);
  }

  @FunctionalInterface
  public interface GraphLoader { double[] load(int fieldId); }

  /** Select one independently measured EGM2008 profile. Never merge channels. */
  public static TrackMeasurementGraph preferredAltitude(double[] summary,GraphLoader loader)
  {
    if(summary==null || summary.length!=TrackMeasurements.Field.values().length*7 || loader==null)
      return null;
    for(var field:new TrackMeasurements.Field[]{TrackMeasurements.Field.GNSS_EGM2008_ALTITUDE,
        TrackMeasurements.Field.BAROMETER_EGM2008_ALTITUDE})
    {
      double count=summary[(field.id-1)*7];
      if(!Double.isFinite(count) || count<2) continue;
      try
      {
        var candidate=altitudeProfile(field,loader.load(field.id));
        if(candidate.heightStatistics().knownIntervals()>0) return candidate;
      }
      catch(IllegalArgumentException ignored) {}
    }
    return null;
  }

  private TrackMeasurementGraph(TrackMeasurements.Field field, double[] data, boolean geometry, boolean distanceAxis)
  { this(field,data,geometry,distanceAxis,DATUM_UNKNOWN); }

  private TrackMeasurementGraph(TrackMeasurements.Field field,double[] data,boolean geometry,
      boolean distanceAxis,int heightDatum)
  {
    if ((!geometry && field == null) || (!geometry && heightDatum!=DATUM_UNKNOWN) ||
        heightDatum<DATUM_UNKNOWN || heightDatum>DATUM_EGM96 ||
        data == null || data.length == 0 || data.length % STRIDE != 0)
      throw new IllegalArgumentException("Missing graph");
    this.field = field;
    this.heightDatum=heightDatum;
    this.geometry = geometry;
    this.distanceAxis = distanceAxis;
    boolean heading = field == TrackMeasurements.Field.MAGNETIC_HEADING ||
        field == TrackMeasurements.Field.TRUE_HEADING;
    List<List<Point>> groups = new ArrayList<>();
    List<Point> run = new ArrayList<>();
    Point previous = null;
    double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
    for (int i = 0; i < data.length; i += STRIDE)
    {
      Point p = new Point(data, i, geometry);
      if (field==TrackMeasurements.Field.GNSS_EGM2008_ALTITUDE &&
          (p.source!=2 || !p.derived || p.value< -32767 || p.value>32767) ||
          field==TrackMeasurements.Field.BAROMETER_EGM2008_ALTITUDE &&
          (p.source!=1 || !p.derived || p.value< -500 || p.value>11000))
        throw new IllegalArgumentException("Invalid EGM2008 height provenance");
      if (previous != null)
      {
        if (p.segment < previous.segment || (p.segment == previous.segment && p.index <= previous.index) ||
            (!geometry && p.utcMs <= previous.utcMs) || p.distance < previous.distance)
          throw new IllegalArgumentException("Unordered graph");
        // Missing scalar at an accepted point, pause/rest, provider/derivation change,
        // or crossing north: never fabricate a connecting line.
        if (p.segment != previous.segment || p.index - previous.index != 1 ||
            p.source != previous.source || p.derived != previous.derived ||
            (heading && Math.abs(p.value - previous.value) > 180))
        {
          groups.add(Collections.unmodifiableList(run));
          run = new ArrayList<>();
        }
      }
      run.add(p);
      previous = p;
      min = Math.min(min, p.value); max = Math.max(max, p.value);
    }
    groups.add(Collections.unmodifiableList(run));
    runs = Collections.unmodifiableList(groups);
    startUtcMs = runs.get(0).get(0).utcMs;
    minimum = min; maximum = max;
  }

  public record HeightStatistics(double ascentMeters,double descentMeters,int knownIntervals,
      double knownDistanceMeters) {}

  /** Only deltas inside contiguous runs of one recorded altitude channel.
   * Neither zero-length pauses nor missing points/provider changes are bridged.
   * No measured interval means unknown ascent/descent, not zero. */
  public HeightStatistics heightStatistics()
  {
    if(!geometry && !isAltitude(field)) throw new IllegalStateException("Not an altitude graph");
    double ascent=0,descent=0,distance=0;
    int intervals=0;
    for(var run:runs)
      for(int i=1;i<run.size();i++)
      {
        Point previous=run.get(i-1),current=run.get(i);
        double delta=current.value-previous.value;
        ascent+=Math.max(0,delta);
        descent+=Math.max(0,-delta);
        distance+=current.distance-previous.distance;
        intervals++;
      }
    return new HeightStatistics(intervals==0?Double.NaN:ascent,intervals==0?Double.NaN:descent,
        intervals,distance);
  }

  public double seconds(Point p) { return (p.utcMs - startUtcMs) / 1000.0; }
  public double x(Point p) { return distanceAxis ? p.distance : seconds(p); }

  /** A distance-only position has no unique segment at a discontinuity.
   * For the live marker, select only if exactly one continuous run contains it. */
  public Point atUnambiguousDistance(double distance)
  {
    if (!Double.isFinite(distance) || distance < 0) return null;
    Point best = null;
    for (List<Point> run : runs)
    {
      int n = run.size();
      if (distance < run.get(0).distance || distance > run.get(n-1).distance) continue;
      if (best != null) return null;
      int low = 0, high = n;
      while (low < high)
      {
        int mid = (low + high) >>> 1;
        if (run.get(mid).distance < distance) low = mid + 1;
        else high = mid;
      }
      int i = Math.min(low,n-1);
      if (i > 0 && distance-run.get(i-1).distance < run.get(i).distance-distance) --i;
      if ((i > 0 && run.get(i-1).distance == run.get(i).distance) ||
          (i+1 < n && run.get(i+1).distance == run.get(i).distance)) return null;
      best = run.get(i);
    }
    return best;
  }

  /** Map-to-chart: exact recorded coordinate or closest endpoint of a continuous
   * measured interval. Never select through an unmeasured gap. Ties at repeated
   * coordinates are inherently ambiguous: retain the first matching point. */
  public Point nearest(double distance, double lat, double lon)
  {
    if (!Double.isFinite(distance) || !Double.isFinite(lat) || !Double.isFinite(lon))
      return null;
    Point best = null;
    double bestScore = Double.POSITIVE_INFINITY;
    for (List<Point> run : runs)
    {
      int n = run.size();
      if (distance < run.get(0).distance - 0.02 || distance > run.get(n-1).distance + 0.02)
        continue;
      int low = 0, high = n;
      while (low < high)
      {
        int mid = (low + high) >>> 1;
        if (run.get(mid).distance < distance) low = mid + 1;
        else high = mid;
      }
      // At a measured distance, require matching coordinates. In particular,
      // a disjoint segment can start at exactly the previous segment's distance.
      int exactStart = low;
      while (exactStart > 0 && distance - run.get(exactStart-1).distance <= 0.02)
        --exactStart;
      int exactEnd = low;
      while (exactEnd < n && run.get(exactEnd).distance - distance <= 0.02)
        ++exactEnd;
      if (exactStart < exactEnd)
      {
        for (int i = exactStart; i < exactEnd; ++i)
        {
          Point p = run.get(i);
          double spatial = TrackSamplingPolicy.displacement(lat, lon, p.lat, p.lon);
          double score = Math.abs(distance - p.distance) + spatial;
          if (spatial <= 2.0 && score < bestScore) { best = p; bestScore = score; }
        }
        continue;
      }
      // Between two contiguous measured points, choose an endpoint; never
      // extend a run beyond its boundaries.
      if (low == 0 || low == n) continue;
      for (int i = low-1; i <= low; ++i)
      {
        Point p = run.get(i);
        double spatial = TrackSamplingPolicy.displacement(lat, lon, p.lat, p.lon);
        double score = Math.abs(distance - p.distance) + spatial;
        if (score < bestScore) { best = p; bestScore = score; }
      }
    }
    return best;
  }
}
