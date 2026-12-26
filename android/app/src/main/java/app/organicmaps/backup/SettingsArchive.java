package app.organicmaps.backup;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.AtomicFile;
import androidx.preference.PreferenceManager;
import app.organicmaps.MwmApplication;
import app.organicmaps.maplayer.MapDataPanel;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.sdk.widget.placepage.CoordinatesFormat;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Explicit, portable settings snapshot. Never copies native settings files,
 * shared preferences wholesale, account data, locations, logs, or permissions. */
public final class SettingsArchive
{
  private static final int MAX_BYTES = 64 * 1024;
  private static final String RESULT = "es_settings_restore_result";
  private static final String[] BOOL_KEYS = {"zoomButtons", "volumeZoom", "crosshair",
      "coverage", "keepScreenOn", "mapPanel", "autoDownload"};
  private SettingsArchive() {}

  public static boolean isLocalDocument(Uri uri)
  {
    return LocalBackupDocuments.isLocal(uri);
  }

  public static byte[] snapshot(Context context) throws JSONException
  {
    JSONObject json = new JSONObject();
    json.put("format", "ExploreSense-settings");
    json.put("version", 4);
    json.put("trackMeasurements",Config.getTrackMeasurementMask());
    json.put("trackSampling", app.organicmaps.sdk.location.TrackRecorder.settings().encode());
    json.put("theme", Config.UiTheme.getUiThemeSettings());
    // Legacy archive field retained for older versions; user scaling was removed.
    json.put("interfaceScale", 100);
    json.put("volumeZoomStep", Config.getVolumeZoomStep());
    json.put("gpsIntervalMs", Config.getLocationUpdateIntervalMs());
    json.put("coordinatesFormat", CoordinatesFormat.displayFromId(MwmApplication.prefs(context)
        .getInt(CoordinatesFormat.PREFERENCE_KEY, 1)).getId());
    json.put("zoomButtons", Config.showZoomButtons());
    json.put("volumeZoom", Config.isVolumeZoomEnabled());
    json.put("crosshair", Config.isMapCrosshairEnabled());
    json.put("coverage", Config.isDownloadedAreasEnabled());
    json.put("coverageMaxZoom", Config.getDownloadedAreasMaxZoom());
    json.put("keepScreenOn", Config.isKeepScreenOnEnabled());
    json.put("mapPanel", MapDataPanel.isEnabled(context));
    // Retained for v1-v4 archive compatibility; location autodownload was removed.
    json.put("autoDownload", false);
    JSONArray fields = new JSONArray();
    Set<String> selected = MapDataPanel.fields(context);
    for (MapDataPanel.Field field : MapDataPanel.Field.values())
      if (selected.contains(field.key)) fields.put(field.key);
    json.put("panelFields", fields);
    return validate(json).toString(2).getBytes(StandardCharsets.UTF_8);
  }

  private static int integer(JSONObject json, String key) throws JSONException
  {
    Object value = json.get(key);
    if (!(value instanceof Integer))
      throw new JSONException("Invalid integer: " + key);
    return (Integer) value;
  }

  private static boolean oneOf(int value, int... options)
  {
    for (int option : options)
      if (option == value) return true;
    return false;
  }

  private static JSONObject validate(JSONObject json) throws JSONException
  {
    int version = integer(json, "version");
    if (!"ExploreSense-settings".equals(json.get("format")) ||
        !((version == 1 && json.length() == 15) || (version == 2 && json.length() == 16) ||
          (version == 3 && json.length() == 17) || (version == 4 && json.length() == 18)))
      throw new JSONException("Unknown archive format");
    if (version==4 && !app.organicmaps.sdk.location.TrackMeasurements.validMask(integer(json,"trackMeasurements")))
      throw new JSONException("Invalid measurement mask");
    if (version >= 3)
    {
      Object raw=json.get("trackSampling");
      if (!(raw instanceof String settings)) throw new JSONException("Invalid recording settings");
      try { app.organicmaps.sdk.location.TrackSamplingPolicy.parse(settings,0,0); }
      catch (IllegalArgumentException ex) { throw new JSONException("Invalid recording settings"); }
    }
    if (version >= 2)
    {
      int maxZoom = integer(json, "coverageMaxZoom");
      if (maxZoom < Config.COVERAGE_MIN_ZOOM || maxZoom > Config.COVERAGE_MAX_ZOOM)
        throw new JSONException("Invalid coverage zoom");
    }
    Object theme = json.get("theme");
    if (!(theme instanceof String) || !Arrays.asList("default", "night", "red_night",
        "high_contrast", "high_contrast_dark").contains(theme))
      throw new JSONException("Invalid theme");
    int scale = integer(json, "interfaceScale");
    if (scale < 100 || scale > 150)
      throw new JSONException("Invalid interface scale");
    int zoom = integer(json, "volumeZoomStep");
    if (zoom < 110 || zoom > 300)
      throw new JSONException("Invalid zoom step");
    if (!oneOf(integer(json, "gpsIntervalMs"), 500, 1000, 2000, 5000, 10000) ||
        !oneOf(integer(json, "coordinatesFormat"), 0, 1, 2, 4, 5, 7, 8, 9))
      throw new JSONException("Invalid interval or coordinate format");
    for (String key : BOOL_KEYS)
      if (!(json.get(key) instanceof Boolean))
        throw new JSONException("Invalid boolean: " + key);
    panelFields(json);
    return json;
  }

  private static Set<String> panelFields(JSONObject json) throws JSONException
  {
    JSONArray array = json.getJSONArray("panelFields");
    Set<String> allowed = new HashSet<>();
    for (MapDataPanel.Field field : MapDataPanel.Field.values()) allowed.add(field.key);
    if (array.length() > allowed.size()) throw new JSONException("Too many fields");
    Set<String> fields = new HashSet<>();
    for (int i = 0; i < array.length(); ++i)
    {
      Object key = array.get(i);
      if (!(key instanceof String) || !allowed.contains(key) || !fields.add((String) key))
        throw new JSONException("Invalid panel field");
    }
    return fields;
  }

  private static JSONObject read(InputStream input) throws IOException, JSONException
  {
    if (input == null) throw new IOException("No input stream");
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buffer = new byte[4096];
    int count;
    while ((count = input.read(buffer)) != -1)
    {
      if (count > MAX_BYTES - out.size()) throw new IOException("Archive too large");
      out.write(buffer, 0, count);
    }
    return validate(new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8)));
  }

  private static AtomicFile pendingFile(Context context)
  {
    return new AtomicFile(new File(context.getFilesDir(), "exploresense-settings-pending.json"));
  }

  public static synchronized boolean isPending(Context context)
  {
    AtomicFile file = pendingFile(context);
    try (InputStream ignored = file.openRead()) { return true; }
    catch (IOException ignored) { return false; }
  }

  public static String lastResult(Context context)
  {
    return PreferenceManager.getDefaultSharedPreferences(context).getString(RESULT, "");
  }

  /** Validates every field before creating a private pending restore. */
  public static synchronized void stage(Context context, Uri uri) throws IOException, JSONException
  {
    if (!isLocalDocument(uri)) throw new IOException("Not a local document");
    JSONObject json;
    try (InputStream in = context.getContentResolver().openInputStream(uri)) { json = read(in); }
    stageValidated(context, json);
  }

  static void validateBytes(byte[] data) throws IOException, JSONException
  {
    read(new ByteArrayInputStream(data));
  }

  static synchronized void stageBytes(Context context, byte[] data) throws IOException, JSONException
  {
    stageValidated(context, read(new ByteArrayInputStream(data)));
  }

  private static void stageValidated(Context context, JSONObject json) throws IOException
  {
    byte[] data = json.toString().getBytes(StandardCharsets.UTF_8);
    AtomicFile file = pendingFile(context);
    FileOutputStream out = file.startWrite();
    try
    {
      out.write(data);
      file.finishWrite(out);
    }
    catch (IOException | RuntimeException e)
    {
      file.failWrite(out);
      throw e;
    }
    PreferenceManager.getDefaultSharedPreferences(context).edit().remove(RESULT).apply();
  }

  public static synchronized void cancel(Context context)
  {
    pendingFile(context).delete();
    PreferenceManager.getDefaultSharedPreferences(context).edit().remove(RESULT).apply();
  }

  /** Run once after native core initialization, before theme and map UI startup.
   * Validation is all-or-nothing. The native setters themselves are not one
   * atomic transaction; a failed write is reported rather than silently retried. */
  public static synchronized void applyPending(Context context)
  {
    AtomicFile file = pendingFile(context);
    if (!isPending(context)) return;
    boolean success = false;
    try
    {
      JSONObject json;
      try (InputStream in = file.openRead()) { json = read(in); }
      // Consume before applying: a failed startup must not repeat forever.
      file.delete();
      Set<String> fields = panelFields(json);
      Config.UiTheme.setUiThemeSettings(json.getString("theme"));
      // Ignore the retired interfaceScale setting in older archives.
      Config.setVolumeZoomStep(integer(json, "volumeZoomStep"));
      Config.setLocationUpdateIntervalMs(integer(json, "gpsIntervalMs"));
      Config.setShowZoomButtons(json.getBoolean("zoomButtons"));
      Config.setVolumeZoomEnabled(json.getBoolean("volumeZoom"));
      Config.setMapCrosshairEnabled(json.getBoolean("crosshair"));
      Config.setDownloadedAreasEnabled(json.getBoolean("coverage"));
      if (integer(json, "version") >= 2)
        app.organicmaps.sdk.Framework.nativeSetDownloadedAreasMaxZoom(integer(json, "coverageMaxZoom"));
      if (integer(json, "version") >= 3)
        Config.setTrackSampling(json.getString("trackSampling"));
      if (integer(json,"version")>=4)
        Config.setTrackMeasurementMask(integer(json,"trackMeasurements"));
      Config.setKeepScreenOnEnabled(json.getBoolean("keepScreenOn"));
      // Ignore legacy autoDownload, including true in old backups.
      SharedPreferences.Editor panel = PreferenceManager.getDefaultSharedPreferences(context).edit()
          .putBoolean(MapDataPanel.ENABLED_KEY, json.getBoolean("mapPanel"))
          .putStringSet(MapDataPanel.FIELDS_KEY, fields);
      boolean panelSaved = panel.commit();
      boolean coordinatesSaved = MwmApplication.prefs(context).edit()
          .putInt(CoordinatesFormat.PREFERENCE_KEY, integer(json, "coordinatesFormat")).commit();
      success = panelSaved && coordinatesSaved;
    }
    catch (IOException | JSONException | RuntimeException ignored) { file.delete(); }
    PreferenceManager.getDefaultSharedPreferences(context).edit()
        .putString(RESULT, success ? "ok" : "failed").apply();
  }
}
