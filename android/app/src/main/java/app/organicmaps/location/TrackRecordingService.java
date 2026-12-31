package app.organicmaps.location;

import static android.Manifest.permission.ACCESS_FINE_LOCATION;
import static android.Manifest.permission.POST_NOTIFICATIONS;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;

import android.app.ForegroundServiceStartNotAllowedException;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.os.Build;
import android.os.IBinder;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresPermission;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationChannelCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import app.organicmaps.MwmActivity;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.LocationListener;
import app.organicmaps.sdk.location.TrackRecorder;
import app.organicmaps.sdk.util.LocationUtils;
import app.organicmaps.sdk.util.log.Logger;

public class TrackRecordingService extends Service implements LocationListener
{
  public static final String TRACK_REC_CHANNEL_ID = "TRACK RECORDING";
  public static final String STOP_TRACK_RECORDING = "STOP_TRACK_RECORDING";
  public static final int TRACK_REC_NOTIFICATION_ID = 54321;
  private NotificationCompat.Builder mNotificationBuilder;
  private static final String TAG = TrackRecordingService.class.getSimpleName();
  private boolean mWarningNotification = false;
  private NotificationCompat.Builder mWarningBuilder;
  private PendingIntent mPendingIntent;
  private PendingIntent mExitPendingIntent;
  private static final String START_TOKEN = "es_track_start_token";
  private long mStartToken = -1;
  private app.organicmaps.measurements.PhoneMeasurements.Subscription mMeasurements;
  private app.organicmaps.sdk.terrain.NativeTerrain.Geoid mTrackGeoid;

  @Nullable
  @Override
  public IBinder onBind(Intent intent)
  {
    return null;
  }

  @RequiresPermission(value = ACCESS_FINE_LOCATION)
  public static void startForegroundService(@NonNull Context context)
  {
    long token=TrackRecorder.markStarting();
    try
    {
      ContextCompat.startForegroundService(context,new Intent(context,TrackRecordingService.class)
          .putExtra(START_TOKEN,token));
    }
    catch (RuntimeException ex)
    {
      TrackRecorder.serviceStopped(token);
      throw ex;
    }
  }

  public static void createNotificationChannel(@NonNull Context context)
  {
    final NotificationManagerCompat notificationManager = NotificationManagerCompat.from(context);
    final NotificationChannelCompat channel =
        new NotificationChannelCompat.Builder(TRACK_REC_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(context.getString(R.string.track_recording))
            .setLightsEnabled(false)
            .setVibrationEnabled(false)
            .build();
    notificationManager.createNotificationChannel(channel);
  }

  private PendingIntent getPendingIntent(@NonNull Context context)
  {
    if (mPendingIntent != null)
      return mPendingIntent;

    final int FLAG_IMMUTABLE = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ? 0 : PendingIntent.FLAG_IMMUTABLE;
    final Intent contentIntent = new Intent(context, MwmActivity.class);
    mPendingIntent =
        PendingIntent.getActivity(context, 0, contentIntent, PendingIntent.FLAG_UPDATE_CURRENT | FLAG_IMMUTABLE);
    return mPendingIntent;
  }

  private PendingIntent getExitPendingIntent(@NonNull Context context)
  {
    if (mExitPendingIntent != null)
      return mExitPendingIntent;

    final int FLAG_IMMUTABLE = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ? 0 : PendingIntent.FLAG_IMMUTABLE;
    final Intent exitIntent = new Intent(context, MwmActivity.class);
    exitIntent.setAction(STOP_TRACK_RECORDING);
    mExitPendingIntent =
        PendingIntent.getActivity(context, 1, exitIntent, PendingIntent.FLAG_UPDATE_CURRENT | FLAG_IMMUTABLE);
    return mExitPendingIntent;
  }

  @NonNull
  public NotificationCompat.Builder getNotificationBuilder(@NonNull Context context)
  {
    if (mNotificationBuilder != null)
      return mNotificationBuilder;

    mNotificationBuilder =
        new NotificationCompat.Builder(context, TRACK_REC_CHANNEL_ID)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationManager.IMPORTANCE_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setOngoing(true)
            .setShowWhen(true)
            .setOnlyAlertOnce(true)
            .setSmallIcon(R.drawable.ic_logo_small)
            .setContentTitle(context.getString(R.string.track_recording))
            .addAction(0, context.getString(R.string.navigation_stop_button), getExitPendingIntent(context))
            .setContentIntent(getPendingIntent(context))
            .setColor(ContextCompat.getColor(context, R.color.notification));

    return mNotificationBuilder;
  }

  public static void stopService(@NonNull Context context)
  {
    Logger.i(TAG);
    context.stopService(new Intent(context, TrackRecordingService.class));
  }

  @Override
  public void onDestroy()
  {
    mNotificationBuilder = null;
    mWarningBuilder = null;
    TrackRecorder.serviceStopped(mStartToken);
    if (mMeasurements!=null) { mMeasurements.close(); mMeasurements=null; }
    if (mTrackGeoid!=null) { mTrackGeoid.close(); mTrackGeoid=null; }
    // Explicit save/discard already stops the native tracker. An unexpected service
    // shutdown must retain the unfinished session flag and file for recovery.
    if (MwmApplication.from(this).getOrganicMaps().arePlatformAndCoreInitialized())
      MwmApplication.from(this).getLocationHelper().removeListener(this);
    // The notification is cancelled automatically by the system.
    super.onDestroy();
  }

  @Override
  public int onStartCommand(@NonNull Intent intent, int flags, int startId)
  {
    long token=intent.getLongExtra(START_TOKEN,-1);
    if (!TrackRecorder.isCurrentStart(token))
    {
      stopSelfResult(startId);
      return START_NOT_STICKY;
    }
    mStartToken=token;
    if (!MwmApplication.from(this).getOrganicMaps().arePlatformAndCoreInitialized())
    {
      Logger.w(TAG, "Application is not initialized");
      stopSelf();
      return START_NOT_STICKY; // The service will be stopped by stopSelf().
    }

    if (!LocationUtils.checkFineLocationPermission(this))
    {
      // In a hypothetical scenario, the user could revoke location permissions after the app's process crashed,
      // but before the service with START_STICKY was restarted by the system.
      Logger.w(TAG, "Permission ACCESS_FINE_LOCATION is not granted, skipping TrackRecordingService");
      stopSelf();
      return START_NOT_STICKY; // The service will be stopped by stopSelf().
    }

    Logger.i(TAG, "Starting Track Recording Foreground service");

    try
    {
      int type = 0;
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        type = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
      ServiceCompat.startForeground(this, TrackRecordingService.TRACK_REC_NOTIFICATION_ID,
                                    getNotificationBuilder(this).build(), type);
    }
    catch (Exception e)
    {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e instanceof ForegroundServiceStartNotAllowedException)
      {
        // App not in a valid state to start foreground service (e.g started from bg)
        Logger.e(TAG, "Not in a valid state to start foreground service", e);
      }
      else
        Logger.e(TAG, "Failed to promote the service to foreground", e);
      TrackRecorder.serviceStopped(token);
      stopSelf();
      return START_NOT_STICKY;
    }

    // Only start/reattach the native tracker after successful foreground promotion.
    if (TrackRecorder.isStarting()) TrackRecorder.nativeStartTrackRecording();
    if (!TrackRecorder.beginSampling(token))
    {
      if (TrackRecorder.nativeHasStorageError()) reportStorageError();
      stopSelf();
      return START_NOT_STICKY;
    }
    var phone=MwmApplication.from(this).getPhoneMeasurements();
    if (mMeasurements!=null) mMeasurements.close();
    mMeasurements=phone.subscribe(app.organicmaps.sdk.location.TrackMeasurements.quantities(
        TrackRecorder.selectedMeasurements()));
    TrackRecorder.setMeasurementSource(token,phone::latestForTrack);
    // Pin the verified native grid once off the UI thread. GNSS EGM2008
    // is captured only when the local model and fix quality permit.
    // No disk access or downloads for accepted fixes.
    TrackRecorder.setAltitudeNormalizer(token,null);
    if(mTrackGeoid!=null) { mTrackGeoid.close();mTrackGeoid=null; }
    var context=getApplicationContext();
    app.organicmaps.sdk.util.concurrency.ThreadPool.getStorage().execute(()->{
      try
      {
        var grid=app.organicmaps.terrain.GeoidData.openTrackSnapshot(context);
        boolean posted=new android.os.Handler(android.os.Looper.getMainLooper()).post(()->{
          if(mStartToken!=token || !TrackRecorder.isCurrentStart(token))
          { grid.close();return; }
          if(mTrackGeoid!=null) mTrackGeoid.close();
          mTrackGeoid=grid;
          TrackRecorder.setAltitudeNormalizer(token,(lat,lon,height)->{
            try { return grid.orthometricHeight(lat,lon,height); }
            catch(java.io.IOException | RuntimeException failure) { return Double.NaN; }
          });
        });
        if(!posted) grid.close();
      }
      catch (java.io.IOException | RuntimeException e)
      { android.util.Log.w(TAG,"Offline track geoid unavailable",e); }
    });
    final LocationHelper locationHelper = MwmApplication.from(this).getLocationHelper();

    // Subscribe to location updates. This call is idempotent.
    locationHelper.addListener(this);

    // Restart the location with more frequent refresh interval for Track Recording.
    locationHelper.restartWithNewMode();

    return START_NOT_STICKY;
  }

  public NotificationCompat.Builder getWarningBuilder(Context context)
  {
    if (mWarningBuilder != null)
      return mWarningBuilder;

    mWarningBuilder =
        new NotificationCompat.Builder(context, TRACK_REC_CHANNEL_ID)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationManager.IMPORTANCE_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setShowWhen(true)
            .setOnlyAlertOnce(true)
            .setSmallIcon(R.drawable.warning_icon)
            .setContentTitle(context.getString(R.string.current_location_unknown_error_title))
            .setContentText(context.getString(R.string.dialog_routing_location_turn_wifi))
            .setStyle(new NotificationCompat.BigTextStyle().bigText(
                context.getString(R.string.dialog_routing_location_turn_wifi)))
            .addAction(0, context.getString(R.string.navigation_stop_button), getExitPendingIntent(context))
            .setContentIntent(getPendingIntent(context))
            .setColor(ContextCompat.getColor(context, R.color.notification_warning));

    return mWarningBuilder;
  }

  private void reportStorageError()
  {
    android.widget.Toast.makeText(this,R.string.es_track_storage_error,android.widget.Toast.LENGTH_LONG).show();
    TrackRecorder.serviceStopped(mStartToken);
    stopSelf();
  }

  @Override
  public void onLocationUpdateTimeout()
  {
    if (TrackRecorder.nativeHasStorageError()) { reportStorageError(); return; }
    Logger.i(TAG, "Location update timeout");
    mWarningNotification = true;
    // post notification permission is not there but we will not stop the runnable because if
    // in between user gives permission then warning will not be updated until next restart
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        && ActivityCompat.checkSelfPermission(this, POST_NOTIFICATIONS) != PERMISSION_GRANTED)
      return;

    NotificationManagerCompat.from(this).notify(TRACK_REC_NOTIFICATION_ID, getWarningBuilder(this).build());
  }

  @Override
  public void onLocationUpdated(@NonNull Location location)
  {
    if (TrackRecorder.nativeHasStorageError()) { reportStorageError(); return; }
    if (mWarningNotification)
    {
      mWarningNotification = false;

      // post notification permission is not there but we will not stop the runnable because if
      // in between user gives permission then warning will not be updated until next restart
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
          && ActivityCompat.checkSelfPermission(this, POST_NOTIFICATIONS) != PERMISSION_GRANTED)
        return;

      NotificationManagerCompat.from(this).notify(TRACK_REC_NOTIFICATION_ID, getNotificationBuilder(this).build());
    }
  }
}
