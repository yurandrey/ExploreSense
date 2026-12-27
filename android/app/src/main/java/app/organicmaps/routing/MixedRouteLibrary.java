package app.organicmaps.routing;

import android.content.Context;
import android.util.AtomicFile;
import app.organicmaps.sdk.routing.MixedRouteDraft;
import app.organicmaps.sdk.routing.MixedRoutePlan;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Named local itinerary library. Only explicitly saved coordinates and modes; no calculated
 * geometry, GNSS history, background service or network requests. All I/O on storage worker. */
public final class MixedRouteLibrary
{
  public static final int MAX_BYTES = 2 * 1024 * 1024;
  public static final int MAX_ROUTES = 100;
  public static final int MAX_NAME = 80;
  private static final String FORMAT = "ExploreSense-mixed-routes";
  private MixedRouteLibrary() {}

  public static final class Entry
  {
    public final String id, name, note;
    private final double[] coordinates;
    private final String[] modes;

    private Entry(String id, String name, double[] coordinates, String[] modes, String note)
    {
      this.id = id;
      this.name = name;
      this.note = note;
      this.coordinates = coordinates.clone();
      this.modes = modes.clone();
    }

    public MixedRouteDraft draft()
    {
      MixedRouteDraft draft = new MixedRouteDraft();
      long[] ids = new long[coordinates.length/2];
      for (int i = 0; i < ids.length; i++) ids[i] = i+1;
      draft.restore(0, ids.length+1, ids, coordinates, modes);
      return draft;
    }

    public int legCount() { return modes.length; }
    public String linkFingerprint()
    { return app.organicmaps.workspace.MarkdownMapLinks.routeFingerprint(coordinates,modes); }
    private boolean sameContent(Entry other)
    {
      return name.equals(other.name) && note.equals(other.note) && java.util.Arrays.equals(coordinates, other.coordinates) &&
          java.util.Arrays.equals(modes, other.modes);
    }
  }

  private static String validName(String name)
  {
    if (name == null) throw new IllegalArgumentException("Invalid itinerary name");
    name = name.trim();
    if (name.isEmpty() || name.length() > MAX_NAME)
      throw new IllegalArgumentException("Invalid itinerary name");
    for (int i = 0; i < name.length(); i++)
      if (Character.isISOControl(name.charAt(i)))
        throw new IllegalArgumentException("Invalid itinerary name");
    return name;
  }

  private static AtomicFile file(Context context)
  {
    return new AtomicFile(new File(context.getFilesDir(), "exploresense-mixed-routes.json"));
  }

  public static List<Entry> decode(byte[] bytes) throws JSONException, IOException
  {
    if (bytes == null || bytes.length == 0 || bytes.length > MAX_BYTES)
      throw new IOException("Invalid itinerary archive size");
    JSONTokener tokener = new JSONTokener(new String(bytes, StandardCharsets.UTF_8));
    Object root = tokener.nextValue();
    if (!(root instanceof JSONObject) || tokener.nextClean() != 0)
      throw new JSONException("Invalid itinerary document");
    JSONObject doc = (JSONObject) root;
    Object version = doc.get("version");
    boolean withNotes = Integer.valueOf(2).equals(version);
    if (doc.length() != 3 || !FORMAT.equals(doc.get("format")) ||
        !(Integer.valueOf(1).equals(version) || withNotes))
      throw new JSONException("Unknown itinerary format");
    JSONArray items = doc.getJSONArray("routes");
    if (items.length() > MAX_ROUTES) throw new JSONException("Too many itineraries");
    List<Entry> result = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    try
    {
      for (int i = 0; i < items.length(); i++)
      {
        JSONObject item = items.getJSONObject(i);
        if (item.length() != (withNotes ? 5 : 4) || !(item.get("id") instanceof String) || !(item.get("name") instanceof String))
          throw new JSONException("Invalid itinerary");
        String id = item.getString("id"), name = validName(item.getString("name"));
        if (!UUID.fromString(id).toString().equals(id) || !ids.add(id))
          throw new JSONException("Duplicate or invalid ID");
        JSONArray points = item.getJSONArray("points"), legs = item.getJSONArray("modes");
        if (points.length() < 2 || points.length()-1 > MixedRoutePlan.MAX_LEGS || legs.length() != points.length()-1)
          throw new JSONException("Invalid waypoint count");
        double[] xy = new double[points.length()*2];
        String[] modes = new String[legs.length()];
        for (int j = 0; j < points.length(); j++)
        {
          JSONArray point = points.getJSONArray(j);
          if (point.length() != 2 || !(point.get(0) instanceof Number) || !(point.get(1) instanceof Number))
            throw new JSONException("Invalid coordinates");
          double lat = point.getDouble(0), lon = point.getDouble(1);
          if (!(lat >= -85.0511287798066 && lat <= 85.0511287798066 && lon >= -180 && lon <= 180))
            throw new JSONException("Coordinates outside map");
          xy[2*j] = lat == 0 ? 0 : lat;
          xy[2*j+1] = lon == 180 ? -180 : lon == 0 ? 0 : lon;
        }
        for (int j = 0; j < modes.length; j++)
        {
          if (!(legs.get(j) instanceof String)) throw new JSONException("Invalid mode");
          modes[j] = MixedRoutePlan.Mode.valueOf(legs.getString(j)).name();
        }
        String note = "";
        if (withNotes)
        {
          if (!(item.get("note") instanceof String value) || value.length() > app.organicmaps.settings.NotesStore.MAX_CHARS ||
              !StandardCharsets.UTF_8.newEncoder().canEncode(value))
            throw new JSONException("Invalid route note");
          note = value;
        }
        Entry entry = new Entry(id, name, xy, modes, note);
        entry.draft(); // validates duplicate coordinates and all mode/point invariants
        result.add(entry);
      }
    }
    catch (IllegalArgumentException ex) { throw new JSONException("Invalid itinerary values"); }
    return result;
  }

  public static byte[] encode(List<Entry> entries) throws JSONException, IOException
  {
    JSONObject doc = new JSONObject();
    doc.put("format", FORMAT);
    boolean withNotes = false;
    for (Entry entry : entries) if (!entry.note.isEmpty()) { withNotes = true; break; }
    doc.put("version", withNotes ? 2 : 1);
    JSONArray routes = new JSONArray();
    for (Entry entry : entries)
    {
      JSONObject item = new JSONObject();
      item.put("id", entry.id);
      item.put("name", entry.name);
      if (withNotes) item.put("note",entry.note);
      JSONArray points = new JSONArray(), modes = new JSONArray();
      for (int i = 0; i < entry.coordinates.length; i += 2)
        points.put(new JSONArray().put(entry.coordinates[i]).put(entry.coordinates[i+1]));
      for (String mode : entry.modes) modes.put(mode);
      item.put("points", points);
      item.put("modes", modes);
      routes.put(item);
    }
    doc.put("routes", routes);
    byte[] bytes = doc.toString().getBytes(StandardCharsets.UTF_8);
    decode(bytes);
    return bytes;
  }

  private static byte[] readRaw(Context context) throws IOException
  {
    try (InputStream input = file(context).openRead())
    {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int n;
      while ((n = input.read(buffer)) != -1)
      {
        if (n > MAX_BYTES-out.size()) throw new IOException("Itinerary library too large");
        out.write(buffer,0,n);
      }
      return out.toByteArray();
    }
    catch (FileNotFoundException ex)
    {
      if (file(context).getBaseFile().exists() ||
          new File(file(context).getBaseFile().getPath() + ".bak").exists()) throw ex;
      return null;
    }
  }

  public static synchronized List<Entry> list(Context context) throws IOException, JSONException
  {
    byte[] bytes = readRaw(context);
    return bytes == null ? new ArrayList<>() : decode(bytes);
  }

  private static void write(Context context, List<Entry> entries) throws IOException, JSONException
  {
    byte[] bytes = encode(entries);
    AtomicFile target = file(context);
    FileOutputStream out = target.startWrite();
    try { out.write(bytes); target.finishWrite(out); }
    catch (IOException | RuntimeException ex) { target.failWrite(out); throw ex; }
    // AtomicFile.finishWrite may log some filesystem errors rather than throwing.
    if (!java.util.Arrays.equals(bytes, readRaw(context)))
      throw new IOException("Itinerary write could not be verified");
  }

  public static synchronized void save(Context context, String name, MixedRoutePlan plan)
      throws IOException, JSONException
  {
    if (plan == null || !plan.ready()) throw new IllegalArgumentException("Unassigned route");
    name = validName(name);
    double[] xy = new double[plan.points().size()*2];
    String[] modes = new String[plan.legCount()];
    for (int i = 0; i < plan.points().size(); i++)
    {
      MixedRoutePlan.Waypoint point = plan.points().get(i);
      xy[2*i] = point.lat;
      xy[2*i+1] = point.lon;
    }
    for (int i = 0; i < modes.length; i++) modes[i] = plan.modes().get(i).name();
    List<Entry> entries = list(context);
    entries.add(new Entry(UUID.randomUUID().toString(), name, xy, modes, ""));
    write(context, entries);
  }

  /** Replace the attached snapshot only if the expected entry is still current. */
  public static synchronized Entry setNote(Context context,Entry expected,String note) throws IOException,JSONException
  {
    if (note == null || note.length() > app.organicmaps.settings.NotesStore.MAX_CHARS ||
        !StandardCharsets.UTF_8.newEncoder().canEncode(note)) throw new IllegalArgumentException("Invalid route note");
    List<Entry> entries = list(context);
    for (int i = 0; i < entries.size(); i++)
    {
      Entry old = entries.get(i);
      if (!old.id.equals(expected.id)) continue;
      if (!old.sameContent(expected)) throw new IOException("Route changed");
      Entry updated = new Entry(old.id,old.name,old.coordinates,old.modes,note);
      entries.set(i,updated);
      write(context,entries);
      return updated;
    }
    throw new IOException("Route not found");
  }

  /** Atomically clear all matching route references without changing itinerary or name. */
  public static synchronized void detachNoteReferences(Context context,String noteId) throws IOException,JSONException
  {
    List<Entry> entries=list(context);
    boolean changed=false;
    for (int i=0;i<entries.size();i++)
    {
      Entry old=entries.get(i);
      if (!noteId.equals(app.organicmaps.settings.NoteLinks.id(old.note))) continue;
      entries.set(i,new Entry(old.id,old.name,old.coordinates,old.modes,
          app.organicmaps.settings.NoteLinks.description(old.note)));
      changed=true;
    }
    if (changed) write(context,entries);
  }

  public static synchronized boolean delete(Context context, String id) throws IOException, JSONException
  {
    List<Entry> entries = list(context);
    for (int i = 0; i < entries.size(); i++)
      if (entries.get(i).id.equals(id))
      {
        entries.remove(i);
        write(context, entries);
        return true;
      }
    return false;
  }

  public static synchronized byte[] snapshot(Context context) throws IOException, JSONException
  {
    List<Entry> entries = list(context);
    return entries.isEmpty() ? null : encode(entries);
  }

  private static Entry findId(List<Entry> entries,String id)
  {
    for (Entry entry : entries) if (entry.id.equals(id)) return entry;
    return null;
  }

  /** Additive import, idempotent by identity and content. Conflicting IDs get stable copy IDs.
   * Validation/size limits are checked before the atomic file replacement. */
  public static synchronized void merge(Context context, byte[] bytes) throws IOException, JSONException
  {
    List<Entry> incoming = decode(bytes), entries = list(context);
    int originalSize = entries.size();
    Set<String> incomingIds = new HashSet<>();
    for (Entry item : incoming) incomingIds.add(item.id);
    for (Entry item : incoming)
    {
      Entry existing = findId(entries, item.id);
      if (existing == null)
      {
        entries.add(item);
        continue;
      }
      if (existing.sameContent(item)) continue;
      String conflictId = app.organicmaps.workspace.MarkdownMapLinks.routeConflictId(
          UUID.fromString(item.id), item.linkFingerprint(), item.name, item.note).toString();
      if (incomingIds.contains(conflictId))
        throw new IOException("Conflicting route identity reserved by import");
      Entry conflict = findId(entries, conflictId);
      if (conflict == null)
        entries.add(new Entry(conflictId, item.name, item.coordinates, item.modes,item.note));
      else if (!conflict.sameContent(item))
        throw new IOException("Conflicting route copy changed");
    }
    if (entries.size() != originalSize)
      write(context, entries);
  }
}
