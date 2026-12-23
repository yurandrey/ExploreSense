package app.organicmaps.car.util;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.annotation.UiThread;
import androidx.car.app.CarContext;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.MapAppearance;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.Config;

public final class ThemeUtils
{
  public enum ThemeMode
  {
    LIGHT(R.string.es_theme_light, Config.UiTheme.DEFAULT),
    NIGHT(R.string.es_theme_dark, Config.UiTheme.NIGHT);

    ThemeMode(@StringRes int titleId, @NonNull String config)
    {
      mTitleId = titleId;
      mConfig = config;
    }

    @StringRes
    public int getTitleId()
    {
      return mTitleId;
    }

    @NonNull
    public String getConfig()
    {
      return mConfig;
    }

    @StringRes
    private final int mTitleId;
    @NonNull
    private final String mConfig;
  }

  private static final String ANDROID_AUTO_PREFERENCES_FILE_KEY = "ANDROID_AUTO_PREFERENCES_FILE_KEY";
  private static final String THEME_KEY = "ANDROID_AUTO_THEME_MODE";
  private static final long SUN_CHECK_INTERVAL_MS = 5 * 60 * 1000;

  @Nullable
  private static Runnable sSunCheck;

  @UiThread
  public static void update(@NonNull CarContext context)
  {
    final ThemeMode oldThemeMode = getThemeMode(context);
    update(context, oldThemeMode);
  }

  @UiThread
  public static void update(@NonNull CarContext context, @NonNull ThemeMode oldThemeMode)
  {
    MapAppearance.setDisplayColorMode(MapAppearance.DisplayColorMode.NORMAL);
    final MapAppearance newMapAppearance = isNight(context, oldThemeMode) ? MapAppearance.Dark : MapAppearance.Light;

    if (MapAppearance.get() != newMapAppearance)
      MapAppearance.set(newMapAppearance);
    
    // Switch to car navigation style when using the car router (AA or car navigation on the phone).
    final boolean useVehicleStyle = RoutingController.get().isVehicleNavigation()
                                    || MwmApplication.from(context).getDisplayManager().isCarDisplayUsed();
    Framework.nativeSwitchToUsingVehicleStyle(useVehicleStyle);

    cancelSunCheck();
  }

  public static boolean isNightMode(@NonNull CarContext context)
  {
    return isNight(context, getThemeMode(context));
  }

  @UiThread
  public static void cancelSunCheck()
  {
    if (sSunCheck == null)
      return;

    app.organicmaps.sdk.util.concurrency.UiThread.cancelDelayedTasks(sSunCheck);
    sSunCheck = null;
  }

  private static boolean isNight(@NonNull CarContext context, @NonNull ThemeMode themeMode)
  {
    return themeMode == ThemeMode.NIGHT;
  }

  @SuppressLint("ApplySharedPref")
  @UiThread
  public static void setThemeMode(@NonNull CarContext context, @NonNull ThemeMode themeMode)
  {
    getSharedPreferences(context).edit().putString(THEME_KEY, themeMode.getConfig()).commit();
    update(context, themeMode);
  }

  @NonNull
  public static ThemeMode getThemeMode(@NonNull CarContext context)
  {
    final String themeMode = getSharedPreferences(context).getString(THEME_KEY, ThemeMode.LIGHT.getConfig());

    for (final ThemeMode mode : ThemeMode.values())
    {
      if (themeMode.equals(mode.getConfig()))
        return mode;
    }
    // Migrate old automatic car themes to the current fixed appearance.
    final ThemeMode fixed = context.isDarkMode() ? ThemeMode.NIGHT : ThemeMode.LIGHT;
    getSharedPreferences(context).edit().putString(THEME_KEY, fixed.getConfig()).apply();
    return fixed;
  }

  @NonNull
  private static SharedPreferences getSharedPreferences(@NonNull CarContext context)
  {
    return context.getSharedPreferences(ANDROID_AUTO_PREFERENCES_FILE_KEY, Context.MODE_PRIVATE);
  }

  private ThemeUtils() {}
}
