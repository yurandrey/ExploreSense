package app.organicmaps;

import static app.organicmaps.sdk.location.LocationState.LOCATION_TAG;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ProcessLifecycleOwner;
import androidx.preference.PreferenceManager;
import androidx.work.WorkManager;
import app.organicmaps.crashhandler.CrashHandlerUtils;
import app.organicmaps.downloader.DownloaderNotifier;
import app.organicmaps.location.LocationProviderFactoryImpl;
import app.organicmaps.location.TrackRecordingService;
import app.organicmaps.routing.NavigationService;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.OrganicMaps;
import app.organicmaps.sdk.display.DisplayManager;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.LocationState;
import app.organicmaps.sdk.location.SensorHelper;
import app.organicmaps.sdk.location.TrackRecorder;
import app.organicmaps.sdk.maplayer.isolines.IsolinesManager;
import app.organicmaps.sdk.maplayer.subway.SubwayManager;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.sdk.util.ConnectionState;
import app.organicmaps.sdk.util.log.Logger;
import app.organicmaps.util.ThemeSwitcher;
import app.organicmaps.util.DisplayPalette;
import app.organicmaps.util.Utils;
import java.io.IOException;
import java.lang.ref.WeakReference;

public class MwmApplication extends Application implements Application.ActivityLifecycleCallbacks
{
  @NonNull
  private static final String TAG = MwmApplication.class.getSimpleName();

  @NonNull
  private final LocationProviderFactoryImpl mLocationProviderFactory = new LocationProviderFactoryImpl();

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private OrganicMaps mOrganicMaps;

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private DisplayManager mDisplayManager;

  @Nullable
  private WeakReference<Activity> mTopActivity;

  private boolean mIsCrashHandler;

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  public static MwmApplication sInstance;

  @UiThread
  @Nullable
  public Activity getTopActivity()
  {
    return mTopActivity != null ? mTopActivity.get() : null;
  }

  @NonNull
  public SubwayManager getSubwayManager()
  {
    return getOrganicMaps().getSubwayManager();
  }

  @NonNull
  public IsolinesManager getIsolinesManager()
  {
    return getOrganicMaps().getIsolinesManager();
  }

  @NonNull
  public LocationHelper getLocationHelper()
  {
    return getOrganicMaps().getLocationHelper();
  }

  private app.organicmaps.measurements.PhoneMeasurements mPhoneMeasurements;

  public app.organicmaps.measurements.PhoneMeasurements getPhoneMeasurements()
  {
    if (mPhoneMeasurements == null)
      mPhoneMeasurements = new app.organicmaps.measurements.PhoneMeasurements(this, getSensorHelper(), getLocationHelper());
    return mPhoneMeasurements;
  }

  public SensorHelper getSensorHelper()
  {
    return getOrganicMaps().getSensorHelper();
  }

  @NonNull
  public DisplayManager getDisplayManager()
  {
    return mDisplayManager;
  }

  @NonNull
  public OrganicMaps getOrganicMaps()
  {
    return mOrganicMaps;
  }

  @NonNull
  public LocationProviderFactoryImpl getLocationProviderFactory()
  {
    return mLocationProviderFactory;
  }

  @NonNull
  public static MwmApplication from(@NonNull Context context)
  {
    return (MwmApplication) context.getApplicationContext();
  }

  @NonNull
  public static SharedPreferences prefs(@NonNull Context context)
  {
    return from(context).getOrganicMaps().getPreferences();
  }

  @Override
  public void onCreate()
  {
    super.onCreate();
    Logger.i(TAG, "Initializing application");

    mIsCrashHandler = CrashHandlerUtils.isCrashHandler(this);
    if (mIsCrashHandler)
    {
      Logger.i(TAG, "Skipping onCreate on crash handler");
      // just enough for the logging system to work
      Config.initMinimal(BuildConfig.FLAVOR, BuildConfig.APPLICATION_ID, BuildConfig.VERSION_CODE,
                         BuildConfig.VERSION_NAME, BuildConfig.FILE_PROVIDER_AUTHORITY);
      return;
    }

    CrashHandlerUtils.installHandlers(this);
    app.organicmaps.util.CacheMaintenance.runPending(this);

    sInstance = this;

    PreferenceManager.getDefaultSharedPreferences(this).edit()
        .remove("exploresense_navigation_vibration").apply();
    PreferenceManager.setDefaultValues(this, R.xml.prefs_main, false);
    mOrganicMaps = new OrganicMaps(getApplicationContext(), BuildConfig.FLAVOR, BuildConfig.APPLICATION_ID,
                                   BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME,
                                   BuildConfig.FILE_PROVIDER_AUTHORITY, mLocationProviderFactory);

    ConnectionState.INSTANCE.initialize(this);

    DownloaderNotifier.createNotificationChannel(this);
    NavigationService.createNotificationChannel(this);
    TrackRecordingService.createNotificationChannel(this);

    registerActivityLifecycleCallbacks(this);
    mDisplayManager = new DisplayManager();
  }

  public boolean initOrganicMaps(@NonNull Runnable onComplete) throws IOException
  {
    if (mIsCrashHandler)
      throw new IllegalStateException("Can't init OMCore on crash handler");
    return mOrganicMaps.init(() -> {
      WorkManager.getInstance(this).cancelUniqueWork("UploadOsmChanges");
      app.organicmaps.backup.SettingsArchive.applyPending(this);
      ThemeSwitcher.INSTANCE.initialize(this);
      ThemeSwitcher.INSTANCE.restart(false);
      ProcessLifecycleOwner.get().getLifecycle().addObserver(mProcessLifecycleObserver);
      onComplete.run();
    });
  }

  private final LifecycleObserver mProcessLifecycleObserver = new DefaultLifecycleObserver() {
    @Override
    public void onStart(@NonNull LifecycleOwner owner)
    {
      MwmApplication.this.onForeground();
    }

    @Override
    public void onStop(@NonNull LifecycleOwner owner)
    {
      MwmApplication.this.onBackground();
    }
  };

  @Override
  public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState)
  {
    if (activity instanceof androidx.fragment.app.FragmentActivity fragmentActivity)
    {
      fragmentActivity.getSupportFragmentManager().registerFragmentLifecycleCallbacks(
          new androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
            @Override
            public void onFragmentStarted(@NonNull androidx.fragment.app.FragmentManager manager,
                                          @NonNull androidx.fragment.app.Fragment fragment)
            {
              if (mIsCrashHandler || !mOrganicMaps.arePlatformAndCoreInitialized() ||
                  fragment instanceof app.organicmaps.maplayer.PointQrDialog)
                return;
              if (fragment instanceof androidx.fragment.app.DialogFragment dialogFragment)
              {
                android.app.Dialog dialog = dialogFragment.getDialog();
                if (dialog != null && dialog.getWindow() != null)
                  DisplayPalette.applyDialog(dialog.getWindow(), Config.UiTheme.getCurrent());
              }
            }
          }, true);
    }
  }

  @Override
  public void onActivityStarted(@NonNull Activity activity)
  {}

  @Override
  public void onActivityResumed(@NonNull Activity activity)
  {
    if (mIsCrashHandler)
    {
      Logger.i(TAG, "Skipping onActivityResumed on crash handler");
      return;
    }
    Logger.d(TAG, "activity = " + activity);
    Utils.showOnLockScreen(Config.isShowOnLockScreenEnabled(), activity);
    Utils.keepScreenOn(Config.isKeepScreenOnEnabled(), activity.getWindow());
    if (mOrganicMaps.arePlatformAndCoreInitialized())
      DisplayPalette.apply(activity.getWindow(), Config.UiTheme.getCurrent());
    getSensorHelper().setRotation(activity.getWindowManager().getDefaultDisplay().getRotation());
    mTopActivity = new WeakReference<>(activity);
    if (mOrganicMaps.arePlatformAndCoreInitialized())
      app.organicmaps.workspace.WorkspaceForegroundSync.resume(activity);
  }

  @Override
  public void onActivityPaused(@NonNull Activity activity)
  {
    if (mIsCrashHandler)
    {
      Logger.i(TAG, "Skipping onActivityPaused on crash handler");
      return;
    }
    app.organicmaps.workspace.WorkspaceForegroundSync.pause(activity);
    Utils.keepScreenOn(false, activity.getWindow());
    Logger.d(TAG, "activity = " + activity);
    mTopActivity = null;
  }

  @Override
  public void onActivityStopped(@NonNull Activity activity)
  {}

  @Override
  public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState)
  {
    Logger.d(TAG, "activity = " + activity + " outState = " + outState);
  }

  @Override
  public void onActivityDestroyed(@NonNull Activity activity)
  {
    Logger.d(TAG, "activity = " + activity);
  }

  private void onForeground()
  {
    Logger.d(TAG);

    if (mIsCrashHandler)
      throw new IllegalStateException("Can't call onForeground on crash handler");

    getLocationHelper().resumeLocationInForeground();
  }

  private void onBackground()
  {
    Logger.d(TAG);

    if (mIsCrashHandler)
      throw new IllegalStateException("Can't call onBackground on crash handler");

    if (RoutingController.get().isNavigating())
      Logger.i(LOCATION_TAG, "Navigation is in progress, keeping location in the background");
    else if (!Map.isEngineCreated() || LocationState.getMode() == LocationState.PENDING_POSITION)
      Logger.i(LOCATION_TAG, "PENDING_POSITION mode, keeping location in the background");
    else if (TrackRecorder.isActiveOrStarting())
      Logger.i(LOCATION_TAG, "Track recorder is active, keeping location in the background");
    else
    {
      Logger.i(LOCATION_TAG, "Stopping location in the background");
      getLocationHelper().stop();
    }
  }
}
