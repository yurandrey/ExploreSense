package app.organicmaps.sdk.util;

import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Application network policy, independent of the existing mobile-data and roaming policy. */
public final class ExploreNetworkPolicy
{
  public static final String PREFERENCE_KEY = "ExploreSenseNetworkMode";
  public static final String MAP_METADATA_HEADER = "X-ExploreSense-Local-Purpose";
  public static final String MAP_METADATA_VALUE = "map-metadata";

  public enum Mode
  {
    OFFLINE("offline"), DOWNLOADS("downloads"), FULL("full");

    public final String value;

    Mode(String value)
    {
      this.value = value;
    }

    public static Mode fromValue(String value)
    {
      for (Mode mode : values())
        if (mode.value.equals(value))
          return mode;
      return DOWNLOADS;
    }
  }

  public enum Purpose { DOWNLOAD, ONLINE_FEATURE }

  private static volatile Mode sMode = Mode.OFFLINE;
  private static SharedPreferences sPreferences;
  private static final Map<HttpURLConnection, Purpose> ACTIVE = new IdentityHashMap<>();
  private static final Executor DISCONNECT = Executors.newSingleThreadExecutor();

  private ExploreNetworkPolicy() {}

  public static synchronized void initialize(@NonNull SharedPreferences preferences)
  {
    sPreferences = preferences;
    sMode = Mode.fromValue(preferences.getString(PREFERENCE_KEY, Mode.DOWNLOADS.value));
  }

  public static Mode getMode()
  {
    return sMode;
  }

  public static boolean allows(Mode mode, Purpose purpose)
  {
    return mode == Mode.FULL || (mode == Mode.DOWNLOADS && purpose == Purpose.DOWNLOAD);
  }

  public static boolean allows(Purpose purpose)
  {
    return allows(sMode, purpose);
  }

  public static boolean allowsDownloads()
  {
    return allows(Purpose.DOWNLOAD);
  }

  public static boolean allowsOnlineFeatures()
  {
    return allows(Purpose.ONLINE_FEATURE);
  }

  /** System positioning is distinct from app HTTP requests. Strict offline never
   * requests a fused/network provider; downloads-only requires separate consent. */
  public static boolean allowsCombinedLocation(Mode mode, boolean consent)
  {
    return mode == Mode.FULL || (mode == Mode.DOWNLOADS && consent);
  }

  public static boolean allowsCombinedLocation()
  {
    return allowsCombinedLocation(sMode, Config.isCombinedLocationEnabled());
  }

  public static void setMode(@NonNull Mode mode)
  {
    ArrayList<HttpURLConnection> revoked = new ArrayList<>();
    synchronized (ExploreNetworkPolicy.class)
    {
      if (sPreferences == null)
        throw new IllegalStateException("Network policy not initialized");
      sMode = mode;
      sPreferences.edit().putString(PREFERENCE_KEY, mode.value).apply();
      for (Map.Entry<HttpURLConnection, Purpose> entry : ACTIVE.entrySet())
        if (!allows(mode, entry.getValue()))
          revoked.add(entry.getKey());
    }
    // Never block the UI thread on a socket that is currently reading.
    DISCONNECT.execute(() -> {
      for (HttpURLConnection connection : revoked)
        try { connection.disconnect(); }
        catch (RuntimeException ignored) {}
    });
  }

  public static synchronized void register(HttpURLConnection connection, Purpose purpose) throws IOException
  {
    requireAllowed(purpose);
    ACTIVE.put(connection, purpose);
  }

  public static synchronized void unregister(HttpURLConnection connection)
  {
    ACTIVE.remove(connection);
  }

  public static void requireAllowed(Purpose purpose) throws IOException
  {
    if (!allows(purpose))
      throw new IOException("Blocked by ExploreSense network policy");
  }

  /** Existing CoMaps map downloader URL forms; unknown request paths require full mode. */
  public static boolean isMapDownload(URL url)
  {
    String protocol = url.getProtocol();
    if (!"https".equalsIgnoreCase(protocol) && !"http".equalsIgnoreCase(protocol))
      return false;
    String path = url.getPath().toLowerCase(Locale.ROOT);
    return path.endsWith(".mwm") || path.endsWith(".mwmdiff") ||
           path.endsWith("/maps.json") || path.endsWith("/countries.txt") ||
           path.endsWith("/countries.txt.sig");
  }

  public static Purpose classifyChunk(URL url, boolean hasBody)
  {
    return !hasBody && isMapDownload(url) ? Purpose.DOWNLOAD : Purpose.ONLINE_FEATURE;
  }

  public static Purpose classifyHttp(boolean mapMetadata, String method, boolean hasBody, boolean credentials)
  {
    return mapMetadata && !hasBody && !credentials && ("GET".equals(method) || "HEAD".equals(method))
        ? Purpose.DOWNLOAD : Purpose.ONLINE_FEATURE;
  }
}
