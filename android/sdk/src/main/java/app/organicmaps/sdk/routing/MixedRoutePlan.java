package app.organicmaps.sdk.routing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;

/** Immutable per-leg planning request, not an active navigation route. */
public final class MixedRoutePlan
{
  // JNI transition arrays contain up to six elements per leg.
  public static final int MAX_LEGS = Integer.MAX_VALUE / 6;

  public enum Mode { VEHICLE, PEDESTRIAN, BICYCLE, TRANSIT, RULER }

  public static final class Waypoint
  {
    public final long id;
    public final double lat, lon;
    public Waypoint(long id, double lat, double lon)
    {
      if (id <= 0 || !(lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180))
        throw new IllegalArgumentException("Invalid waypoint");
      this.id = id;
      this.lat = lat == 0 ? 0 : lat;
      this.lon = lon == 180 ? -180 : lon == 0 ? 0 : lon;
    }

    private boolean same(Waypoint other)
    {
      return id == other.id && lat == other.lat && lon == other.lon;
    }
  }

  public final long revision;
  private final List<Waypoint> points;
  private final List<Mode> modes;

  private MixedRoutePlan(long revision, List<Waypoint> points, List<Mode> modes)
  {
    if (revision < 0 || points == null || modes == null || points.size() < 2 || points.size()-1 > MAX_LEGS ||
        modes.size() != points.size()-1)
      throw new IllegalArgumentException("Invalid leg count");
    Set<Long> ids = new HashSet<>();
    for (Waypoint point : points)
      if (point == null || !ids.add(point.id)) throw new IllegalArgumentException("Duplicate waypoint ID");
    this.revision = revision;
    this.points = Collections.unmodifiableList(new ArrayList<>(points));
    this.modes = Collections.unmodifiableList(new ArrayList<>(modes));
  }

  public static MixedRoutePlan uniform(List<Waypoint> points, Mode mode)
  {
    if (points == null || points.size() < 2 || mode == null)
      throw new IllegalArgumentException("Invalid initial plan");
    return new MixedRoutePlan(0, points, Collections.nCopies(points.size()-1, mode));
  }

  static MixedRoutePlan restore(long revision, List<Waypoint> points, List<Mode> modes)
  {
    return new MixedRoutePlan(revision, points, modes);
  }

  public List<Waypoint> points() { return points; }
  public List<Mode> modes() { return modes; }
  public int legCount() { return modes.size(); }

  public boolean ready()
  {
    for (Mode mode : modes) if (mode == null) return false;
    return true;
  }

  public boolean mixed()
  {
    if (!ready()) return false;
    for (Mode mode : modes) if (mode != modes.get(0)) return true;
    return false;
  }

  private long nextRevision()
  {
    if (revision == Long.MAX_VALUE) throw new ArithmeticException("Revision overflow");
    return revision + 1;
  }

  public MixedRoutePlan withMode(int leg, Mode mode)
  {
    if (leg < 0 || leg >= legCount() || mode == null)
      throw new IllegalArgumentException("Invalid leg or mode");
    if (modes.get(leg) == mode) return this;
    List<Mode> copy = new ArrayList<>(modes);
    copy.set(leg, mode);
    return new MixedRoutePlan(nextRevision(), points, copy);
  }

  /** Preserve modes only for unchanged directed endpoint IDs and coordinates.
   * New, split, merged or reversed legs require explicit mode selection.
   */
  public MixedRoutePlan withWaypoints(List<Waypoint> next)
  {
    if (next == null || next.size() < 2) throw new IllegalArgumentException("Invalid waypoints");
    for (Waypoint point : next) if (point == null) throw new IllegalArgumentException("Null waypoint");
    List<Mode> result = new ArrayList<>();
    boolean same = next.size() == points.size();
    for (int i = 0; i < next.size(); i++)
      same &= i < points.size() && next.get(i).same(points.get(i));
    if (same) return this;
    Map<Long, Integer> oldStarts = new HashMap<>();
    for (int j = 0; j < legCount(); j++) oldStarts.put(points.get(j).id, j);
    for (int i = 0; i + 1 < next.size(); i++)
    {
      Integer j = oldStarts.get(next.get(i).id);
      result.add(j != null && next.get(i).same(points.get(j)) &&
          next.get(i+1).same(points.get(j+1)) ? modes.get(j) : null);
    }
    return new MixedRoutePlan(nextRevision(), next, result);
  }
}
