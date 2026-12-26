package app.organicmaps.sdk.location;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Versioned native/KML rest metadata; wall time labels, monotonic duration where available. */
public final class TrackRestStops
{
  private static final long MAX_TIME=253402300800000L;
  public static final class Stop
  {
    public final long startUtcMs,endUtcMs,durationMs,anchorUtcMs;
    public final boolean estimated;
    public final double lat,lon;
    private Stop(long start,long end,long duration,boolean estimated,long anchor,double lat,double lon)
    {
      this.startUtcMs=start; this.endUtcMs=end; this.durationMs=duration;
      this.estimated=estimated; this.anchorUtcMs=anchor; this.lat=lat; this.lon=lon;
    }
    public boolean isOpen() { return endUtcMs==0; }
    public boolean hasPosition() { return anchorUtcMs>0; }
  }

  public static List<Stop> parse(String value)
  {
    if (value==null || value.isEmpty()) return Collections.emptyList();
    String[] rows=value.split(";",-1);
    if (!rows[0].equals("1") || rows.length<2) throw new IllegalArgumentException("Rest metadata version");
    ArrayList<Stop> stops=new ArrayList<>();
    for (int i=1;i<rows.length;i++)
    {
      String[] fields=rows[i].split(",",-1);
      if (fields.length!=7) throw new IllegalArgumentException("Rest metadata fields");
      long start=Long.parseLong(fields[0]),end=Long.parseLong(fields[1]),duration=Long.parseLong(fields[2]);
      long anchor=Long.parseLong(fields[4]);
      double lat=Double.parseDouble(fields[5]),lon=Double.parseDouble(fields[6]);
      boolean estimated=fields[3].equals("1");
      if (start<=0 || start>=MAX_TIME || end<0 || end>=MAX_TIME || duration< -1 || duration>=MAX_TIME ||
          !(estimated || fields[3].equals("0")) || anchor<0 || anchor>=MAX_TIME ||
          !(lat>=-90 && lat<=90 && lon>=-180 && lon<=180) ||
          (end==0 && (i!=rows.length-1 || duration!=-1)))
        throw new IllegalArgumentException("Invalid rest metadata");
      stops.add(new Stop(start,end,duration,estimated,anchor,lat,lon));
    }
    return Collections.unmodifiableList(stops);
  }

  public static long recoveredDuration(long startUtcMs,long nowUtcMs)
  {
    if (startUtcMs<=0 || nowUtcMs<startUtcMs || nowUtcMs>=MAX_TIME) return -1;
    return nowUtcMs-startUtcMs;
  }

  public static long totalKnownDuration(List<Stop> stops)
  {
    long total=0;
    for (Stop stop:stops)
      if (stop.durationMs>=0)
        total=Long.MAX_VALUE-total<stop.durationMs ? Long.MAX_VALUE : total+stop.durationMs;
    return total;
  }
  private TrackRestStops() {}
}
