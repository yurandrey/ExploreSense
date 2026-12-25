package app.organicmaps.sdk.routing;

import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Local editable draft; exact-coordinate identity matching against the current ordered route marks.
 * Changed/new points receive new IDs. IDs are not reused within the draft.
 * No disk or Android dependencies. Owner decides persistence and lifetime.
 */
public final class MixedRouteDraft
{
  private static String key(MixedRoutePlan.Waypoint p)
  {
    return Long.toHexString(Double.doubleToLongBits(p.lat)) + ":" +
        Long.toHexString(Double.doubleToLongBits(p.lon));
  }

  private MixedRoutePlan plan;
  private long nextId = 1;

  public MixedRoutePlan plan() { return plan; }
  public long nextId() { return nextId; }

  public void clear()
  {
    plan = null;
    nextId = 1;
  }

  public MixedRoutePlan reconcile(double[] latLon, MixedRoutePlan.Mode initial)
  {
    if (latLon == null || latLon.length < 4 || latLon.length / 2 - 1 > MixedRoutePlan.MAX_LEGS ||
        latLon.length % 2 != 0 || initial == null)
      throw new IllegalArgumentException("Invalid route points");

    List<MixedRoutePlan.Waypoint> points = new ArrayList<>();
    Map<String, MixedRoutePlan.Waypoint> previous = new HashMap<>();
    if (plan != null) for (MixedRoutePlan.Waypoint old : plan.points()) previous.put(key(old), old);
    Set<String> seen = new HashSet<>();
    long candidateId = nextId;
    for (int i = 0; i < latLon.length; i += 2)
    {
      MixedRoutePlan.Waypoint coordinates = new MixedRoutePlan.Waypoint(1, latLon[i], latLon[i+1]);
      String coordinateKey = key(coordinates);
      if (!seen.add(coordinateKey)) throw new IllegalArgumentException("Duplicate coordinates");
      MixedRoutePlan.Waypoint existing = previous.get(coordinateKey);
      if (existing == null)
      {
        if (candidateId == Long.MAX_VALUE) throw new IllegalArgumentException("Point ID limit");
        existing = new MixedRoutePlan.Waypoint(candidateId++, coordinates.lat, coordinates.lon);
      }
      points.add(existing);
    }

    MixedRoutePlan next = plan == null ? MixedRoutePlan.uniform(points, initial) : plan.withWaypoints(points);
    // Transactional: failed validation never changes the current draft or ID sequence.
    plan = next;
    nextId = candidateId;
    return plan;
  }

  public MixedRoutePlan assign(int leg, MixedRoutePlan.Mode mode)
  {
    if (plan == null) throw new IllegalStateException("No draft");
    plan = plan.withMode(leg, mode);
    return plan;
  }

  /** Validated primitive-state restoration. Null mode names mean unassigned legs. */
  public void restore(long revision, long next, long[] ids, double[] latLon, String[] modeNames)
  {
    if (ids == null || latLon == null || modeNames == null || ids.length < 2 || ids.length - 1 > MixedRoutePlan.MAX_LEGS ||
        latLon.length != ids.length*2 || modeNames.length != ids.length-1 || next <= 0 ||
        revision < 0 || revision == Long.MAX_VALUE)
      throw new IllegalArgumentException("Invalid saved draft");
    List<MixedRoutePlan.Waypoint> points = new ArrayList<>();
    List<MixedRoutePlan.Mode> modes = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < ids.length; i++)
    {
      MixedRoutePlan.Waypoint point = new MixedRoutePlan.Waypoint(ids[i], latLon[i*2], latLon[i*2+1]);
      if (point.id >= next) throw new IllegalArgumentException("Invalid next point ID");
      if (!seen.add(key(point))) throw new IllegalArgumentException("Duplicate coordinates");
      points.add(point);
    }
    for (String name : modeNames)
      modes.add(name == null ? null : MixedRoutePlan.Mode.valueOf(name));
    MixedRoutePlan restored = MixedRoutePlan.restore(revision, points, modes);
    plan = restored;
    nextId = next;
  }
}
