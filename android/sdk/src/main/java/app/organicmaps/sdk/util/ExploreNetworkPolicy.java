package app.organicmaps.sdk.util;

import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/** Fixed application capability policy. Positioning is independent of HTTP. */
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

  private ExploreNetworkPolicy() {}

  public static void initialize(@NonNull SharedPreferences preferences)
  {
    // Migrate old installations. Network access is capability-based, never a broad mode.
    preferences.edit().remove(PREFERENCE_KEY).apply();
  }

  /** Compatibility only: no user-selectable HTTP mode remains. */
  public static Mode getMode() { return Mode.DOWNLOADS; }
  public static void setMode(@NonNull Mode ignored) {}

  public static boolean allows(Mode ignored, Purpose purpose)
  {
    return purpose == Purpose.DOWNLOAD;
  }

  public static boolean allows(Purpose purpose) { return purpose == Purpose.DOWNLOAD; }
  public static boolean allowsDownloads() { return true; }
  public static boolean allowsOnlineFeatures() { return false; }

  // Android system positioning is permitted independently of the HTTP gate.
  public static boolean allowsCombinedLocation(Mode ignored, boolean consent) { return true; }
  public static boolean allowsCombinedLocation() { return true; }

  public static void register(HttpURLConnection connection, Purpose purpose) throws IOException
  {
    requireAllowed(purpose);
  }

  public static void unregister(HttpURLConnection connection) {}

  public static void requireAllowed(Purpose purpose) throws IOException
  {
    if (!allows(purpose))
      throw new IOException("Blocked by ExploreSense network policy");
  }

  /** Existing CoMaps map downloader URL forms; unknown operations are denied. */
  public static boolean isMapDownload(URL url)
  {
    String protocol = url.getProtocol();
    if (!"https".equalsIgnoreCase(protocol) && !"http".equalsIgnoreCase(protocol))
      return false;
    // No query parameters or fragments: map requests must be plain resource URLs.
    if (url.getUserInfo() != null || url.getHost().isEmpty() ||
        url.getQuery() != null || url.getRef() != null)
      return false;
    String path = url.getPath().toLowerCase(Locale.ROOT);
    return path.endsWith(".mwm") || path.endsWith(".mwmdiff") ||
           path.endsWith("/maps.json") || path.endsWith("/countries.txt") ||
           path.endsWith("/countries.txt.sig");
  }

  /** Official metadata endpoint; custom map servers bypass metadata discovery. */
  public static boolean isMapMetadata(URL url)
  {
    return "https".equalsIgnoreCase(url.getProtocol()) &&
           "cdn-us-1.comaps.app".equalsIgnoreCase(url.getHost()) &&
           (url.getPort() == -1 || url.getPort() == 443) &&
           "/servers".equals(url.getPath()) && url.getUserInfo() == null &&
           url.getQuery() == null && url.getRef() == null;
  }

  /** A download redirect must still be a map resource and must not downgrade HTTPS. */
  public static boolean allowsMapRedirect(URL previous, URL target)
  {
    return isMapDownload(target) &&
        (!"https".equalsIgnoreCase(previous.getProtocol()) || "https".equalsIgnoreCase(target.getProtocol()));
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
