package app.organicmaps.sdk.editor;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentManager;
import app.organicmaps.sdk.util.NetworkPolicy;
import app.organicmaps.sdk.util.StorageUtils;
import java.io.File;

/** Legacy compatibility surface. ExploreSense does not support OSM accounts.
 * No authentication, native network calls or credential persistence.
 */
public final class OsmOAuth
{
  private OsmOAuth() {}
  private static SharedPreferences mPrefs;
  private static Context mContext;
  public static final String URL_PARAM_VERIFIER = "oauth_verifier";

  public static void init(@NonNull Context context, @NonNull SharedPreferences prefs)
  {
    mContext = context.getApplicationContext();
    mPrefs = prefs;
    clearAuthorization();
  }

  public static void clearAuthorization()
  {
    if (mPrefs != null)
      mPrefs.edit().remove("OsmUsername").remove("OsmOAuth2Token")
          .remove("OsmChangesetsCount").remove("OsmProfilePictureUrl").apply();
    if (mContext != null)
      new File(StorageUtils.getTempPath(mContext), "osm_profile_picture.png").delete();
  }

  public static boolean isAuthorized() { return false; }
  public static String getAuthToken() { return ""; }
  public static String getUsername() { return ""; }
  @Nullable public static Bitmap getProfilePicture() { return null; }
  public static void setAuthorization(String ignoredToken, String ignoredName) { clearAuthorization(); }
  @NonNull public static String getHistoryUrl() { return ""; }
  @NonNull public static String getNotesUrl() { return ""; }
  @NonNull public static String nativeGetOAuth2Url() { return ""; }
  @Nullable public static String nativeAuthWithPassword(String login, String password) { return null; }
  @Nullable public static String nativeAuthWithOAuth2Code(String code) { return null; }
  @Nullable public static String nativeGetOsmUsername(String token) { return null; }
  @Nullable public static String nativeGetOsmProfilePictureUrl(String token) { return null; }
  @NonNull public static String nativeGetHistoryUrl(String user) { return ""; }
  @NonNull public static String nativeGetNotesUrl(String user) { return ""; }
  public static int getOsmChangesetsCount(@NonNull NetworkPolicy.DialogPresenter presenter,
                                         @NonNull FragmentManager fm) { return 0; }
  public static boolean isDev() { return false; }
}
