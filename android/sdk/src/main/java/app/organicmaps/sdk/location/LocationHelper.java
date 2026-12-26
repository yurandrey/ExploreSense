package app.organicmaps.sdk.location;

import static android.Manifest.permission.ACCESS_COARSE_LOCATION;
import static android.Manifest.permission.ACCESS_FINE_LOCATION;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.os.Handler;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresPermission;
import androidx.annotation.UiThread;
import androidx.core.content.ContextCompat;
import androidx.core.location.GnssStatusCompat;
import androidx.core.location.LocationManagerCompat;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.bookmarks.data.FeatureId;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.routing.JunctionInfo;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.sdk.util.LocationUtils;
import app.organicmaps.sdk.util.ConnectionState;
import android.net.NetworkInfo;
import app.organicmaps.sdk.util.log.Logger;
import java.util.HashMap;
import org.chromium.base.ObserverList;

public class LocationHelper implements BaseLocationProvider.Listener
{
  private static final long AGPS_EXPIRATION_TIME_MS = 16 * 60 * 60 * 1000; // 16 hours
  private static final long LOCATION_UPDATE_TIMEOUT_MS = 30 * 1000; // 30 seconds

  @NonNull
  private final Context mContext;
  @NonNull
  private final SensorHelper mSensorHelper;

  private static final String TAG = LocationState.LOCATION_TAG;

  private final ObserverList<LocationListener> mListeners = new ObserverList<>();
  private final ObserverList.RewindableIterator<LocationListener> mListenersIterator = mListeners.rewindableIterator();

  @Nullable
  private Location mSavedLocation;
  private MapObject mMyPosition;
  @NonNull
  private BaseLocationProvider mLocationProvider;
  @NonNull
  private final LocationProviderFactory mLocationProviderFactory;
  private long mInterval;
  private boolean mInFirstRun;
  private boolean mActive;
  private Handler mHandler;
  private Runnable mLocationTimeoutRunnable = this::notifyLocationUpdateTimeout;

  private static final double INTERVAL_PROVIDER_DECISION = 3.0; // seconds
  private final HashMap<String, Integer> mProviderLocationCounts = new HashMap<>();
  private final HashMap<String, Float> mProviderAccuracyMeans = new HashMap<>();
  private double mTimeAtLastProviderChange = Double.NaN;
  private String mCurrentProvider = null;
  private long mLastRecoveryNanos;
  private long mLastAgpsAttemptMillis = -1;
  private long mLastAcceptedNanos;
  private long mLastFixIntervalNanos = -1;
  private int mSatellitesVisible = -1;
  private int mSatellitesUsed = -1;
  private boolean mGnssCallbackRegistered;
  private boolean mGnssStarted;
  private boolean mColdRecoveryAttempted;
  private final ProviderDiagnostics mProviderDiagnostics = new ProviderDiagnostics();
  private long mReceivedFixes;
  private long mAcceptedFixes;
  private boolean mDetailedDiagnostics;
  private boolean mBarometerGpsDemand;
  private long mBarometerGpsEpoch;
  @Nullable private Location mBarometerGpsObservation;
  private GnssStatusCompat mDetailedGnssStatus;
  private long mDetailedGnssTimeNs = -1;
  private int mTtffMs = -1;
  private final java.util.Map<String, Location> mDetailedFixes = new java.util.LinkedHashMap<>();

  @NonNull
  private final GnssStatusCompat.Callback mGnssStatusCallback = new GnssStatusCompat.Callback() {
    @Override
    public void onStarted()
    {
      mGnssStarted = true;
      mTtffMs = -1;
      Logger.d(TAG);
    }

    @Override
    public void onStopped()
    {
      mGnssStarted = false;
      mSatellitesVisible = -1;
      mSatellitesUsed = -1;
      mDetailedGnssStatus = null;
      mDetailedGnssTimeNs = -1;
      mTtffMs = -1;
      Logger.d(TAG);
    }

    @Override
    public void onFirstFix(int ttffMillis)
    {
      mTtffMs = ttffMillis;
      Logger.d(TAG, "ttffMillis = " + ttffMillis);
    }

    @Override
    public void onSatelliteStatusChanged(@NonNull GnssStatusCompat status)
    {
      int used = 0;
      boolean fixed = false;
      for (int i = 0; i < status.getSatelliteCount(); i++)
      {
        if (status.usedInFix(i))
        {
          used++;
          fixed = true;
        }
      }
      mGnssStarted = true;
      mSatellitesVisible = status.getSatelliteCount();
      mSatellitesUsed = used;
      if (mDetailedDiagnostics)
      {
        mDetailedGnssStatus = status;
        mDetailedGnssTimeNs = android.os.SystemClock.elapsedRealtimeNanos();
      }
      Logger.d(TAG, "total = " + status.getSatelliteCount() + " used = " + used + " fixed = " + fixed);
    }
  };

  public LocationHelper(@NonNull Context context, @NonNull SensorHelper sensorHelper,
                        @NonNull LocationProviderFactory locationProviderFactory)
  {
    mContext = context;
    mSensorHelper = sensorHelper;
    mLocationProviderFactory = locationProviderFactory;
    mLocationProvider = mLocationProviderFactory.getProvider(mContext, this);
    mHandler = new Handler();
  }

  /**
   * @return MapObject.MY_POSITION, null if location is not yet determined or "My position" button is switched off.
   */
  @Nullable
  public MapObject getMyPosition()
  {
    if (!isActive())
    {
      mMyPosition = null;
      return null;
    }

    if (mSavedLocation == null)
      return null;

    if (mMyPosition == null)
      mMyPosition = MapObject.createMapObject(FeatureId.EMPTY, MapObject.MY_POSITION, "", "",
                                              mSavedLocation.getLatitude(), mSavedLocation.getLongitude());

    return mMyPosition;
  }

  /**
   * Obtains last known location.
   * @return {@code null} if no location is saved.
   */
  @Nullable
  public Location getSavedLocation()
  {
    return mSavedLocation;
  }

  /**
   * Indicates about whether a location provider is polling location updates right now or not.
   */
  public boolean isActive()
  {
    return mActive;
  }

  private void notifyLocationUpdated()
  {
    if (mSavedLocation == null)
      throw new IllegalStateException("No saved location");

    mHandler.removeCallbacks(mLocationTimeoutRunnable);
    mHandler.postDelayed(mLocationTimeoutRunnable, LOCATION_UPDATE_TIMEOUT_MS); // Reset the timeout.

    mListenersIterator.rewind();
    while (mListenersIterator.hasNext())
      mListenersIterator.next().onLocationUpdated(mSavedLocation);

    // If we are still in the first run mode, i.e. user is staying on the first run screens,
    // not on the map, we mustn't post location update to the core. Only this preserving allows us
    // to play nice zoom animation once a user will leave first screens and will see a map.
    if (mInFirstRun)
    {
      Logger.d(TAG, "Location update is obtained and must be ignored, because the app is in a first run mode");
      return;
    }

    LocationState.nativeLocationUpdated(mSavedLocation.getTime(), mSavedLocation.getLatitude(),
                                        mSavedLocation.getLongitude(), mSavedLocation.getAccuracy(),
                                        mSavedLocation.getAltitude(), mSavedLocation.getSpeed(),
                                        mSavedLocation.getBearing());
    TrackRecorder.offerLocation(mSavedLocation);
  }

  /** Keep one direct GPS observation while automatic altitude is displayed.
   * This observer does not request updates or participate in navigation selection. */
  public void setBarometerGpsDemand(boolean enabled)
  {
    if (mBarometerGpsDemand == enabled) return;
    mBarometerGpsDemand = enabled;
    clearBarometerGpsObservation();
  }

  private void clearBarometerGpsObservation()
  {
    mBarometerGpsObservation = null;
    ++mBarometerGpsEpoch;
  }

  public long getBarometerGpsEpoch() { return mBarometerGpsEpoch; }

  @Nullable public Location getBarometerGpsObservation()
  {
    return mBarometerGpsDemand && isActive() && mLocationProvider instanceof AndroidNativeProvider &&
        mBarometerGpsObservation != null ? new Location(mBarometerGpsObservation) : null;
  }

  /** Foreground diagnostic observer only; does not change location requests. */
  public void setDetailedDiagnostics(boolean enabled)
  {
    mDetailedDiagnostics = enabled;
    mDetailedFixes.clear();
    mDetailedGnssStatus = null;
    mDetailedGnssTimeNs = -1;
  }

  public java.util.List<Location> getDetailedFixes()
  {
    java.util.List<Location> result = new java.util.ArrayList<>();
    for (Location fix : mDetailedFixes.values()) result.add(new Location(fix));
    return result;
  }

  @Nullable public GnssStatusCompat getDetailedGnssStatus() { return mDetailedGnssStatus; }
  public long getDetailedGnssTimeNs() { return mDetailedGnssTimeNs; }
  public int getTtffMs() { return mTtffMs; }

  public int getSatellitesVisible() { return mSatellitesVisible; }
  public int getSatellitesUsed() { return mSatellitesUsed; }
  public String getProviderName() { return mLocationProvider.getClass().getSimpleName(); }
  public String getRegisteredProviders()
  {
    return mLocationProvider instanceof AndroidNativeProvider provider ? provider.getRegisteredProviders() : getProviderName();
  }
  public boolean isGnssCallbackRegistered() { return mGnssCallbackRegistered; }
  public boolean isGnssStarted() { return mGnssStarted; }
  public java.util.List<ProviderDiagnostics.Stats> getProviderDiagnostics() { return mProviderDiagnostics.snapshot(); }
  public long getReceivedFixes() { return mReceivedFixes; }
  public long getRequestedIntervalMs() { return isActive() ? mInterval : Config.getLocationUpdateIntervalMs(); }
  public long getLastFixIntervalMs() { return mLastFixIntervalNanos < 0 ? -1 : mLastFixIntervalNanos / 1_000_000L; }
  public long getAcceptedFixes() { return mAcceptedFixes; }

  @SuppressLint("MissingPermission")
  private void notifyLocationUpdateTimeout()
  {
    mHandler.removeCallbacks(mLocationTimeoutRunnable);
    if (!isActive())
    {
      Logger.w(TAG, "Provider is not active");
      return;
    }

    Logger.d(TAG, "No fresh location update");
    checkForAgpsUpdates();
    // Release the provider preference on loss of fixes. Continue listening rather
    // than permanently preferring a provider that has stopped delivering.
    resetProviderDecision();
    long now = android.os.SystemClock.elapsedRealtimeNanos();
    boolean stalled = mLastAcceptedNanos > 0 && now - mLastAcceptedNanos >= 60_000_000_000L;
    boolean neverStarted = mLastAcceptedNanos == 0 && mReceivedFixes == 0 && !mGnssStarted &&
        !mColdRecoveryAttempted && now - mLastRecoveryNanos >= 90_000_000_000L;
    if ((stalled || neverStarted) && now - mLastRecoveryNanos >= 60_000_000_000L &&
        !(mLocationProvider instanceof RouteSimulationProvider) &&
        LocationUtils.checkLocationPermission(mContext))
    {
      mLastRecoveryNanos = now;
      if (neverStarted)
        mColdRecoveryAttempted = true;
      // One cold recovery only if no GNSS activity or coordinates were observed.
      Logger.w(TAG, "Restarting stalled location subscription");
      try
      {
        mLocationProvider.stop();
        mLocationProvider.start(mInterval);
      }
      catch (RuntimeException e)
      {
        Logger.w(TAG, "Location subscription recovery failed: " + e.getClass().getSimpleName());
      }
    }
    mHandler.postDelayed(mLocationTimeoutRunnable, LOCATION_UPDATE_TIMEOUT_MS);
    mListenersIterator.rewind();
    while (mListenersIterator.hasNext())
      mListenersIterator.next().onLocationUpdateTimeout();
  }

  @Override
  public void onLocationChanged(@NonNull Location location)
  {
    if (!isActive())
    {
      Logger.w(TAG, "Provider is not active");
      return;
    }

    if (mDetailedDiagnostics)
    {
      String key = location.getProvider() == null ? "unknown" : location.getProvider();
      Location previous = mDetailedFixes.get(key);
      if ((previous != null || mDetailedFixes.size() < 16) &&
          (previous == null || location.getElapsedRealtimeNanos() > previous.getElapsedRealtimeNanos()))
        mDetailedFixes.put(key, new Location(location));
    }
    ++mReceivedFixes;
    mProviderDiagnostics.received(location.getProvider(), location.getElapsedRealtimeNanos(),
                                  location.hasAccuracy() ? location.getAccuracy() : Float.NaN);
    if (!LocationUtils.isAccuracySatisfied(location))
    {
      Logger.w(TAG, "Location rejected: missing accuracy");
      return;
    }

    final long fixTime = location.getElapsedRealtimeNanos();
    // Observe GPS independently of the horizontal navigation provider decision.
    // The automatic altitude layer additionally checks time, vertical accuracy,
    // height datum and pressure pairing; no coordinates are persisted.
    if (mBarometerGpsDemand && mLocationProvider instanceof AndroidNativeProvider &&
        LocationManager.GPS_PROVIDER.equals(location.getProvider()) &&
        !location.isFromMockProvider() && location.hasAltitude() && fixTime > 0 &&
        (mBarometerGpsObservation == null ||
         fixTime > mBarometerGpsObservation.getElapsedRealtimeNanos()))
      mBarometerGpsObservation = new Location(location);
    if (fixTime <= 0 || (mSavedLocation != null &&
        fixTime < mSavedLocation.getElapsedRealtimeNanos()))
      return;
    if (mLastAcceptedNanos > 0 &&
        fixTime - mLastAcceptedNanos > LocationUpdateInterval.providerDecisionTimeoutNanos(mInterval))
      resetProviderDecision();
    updateProviderDecision(location);
    if (mCurrentProvider != null && !mCurrentProvider.equals(location.getProvider()))
    {
      Logger.d(TAG, "Location rejected by provider selection");
      return;
    }

    Logger.d(TAG, "Location received from " + location.getProvider());

    // Duplicate filtering
    // Android location system sometimes sends exact duplicate updates
    // Especially when TrackerService subscribes to updates also
    if (mSavedLocation != null)
    {
      // Check for exact duplicates (same timestamp and coordinates)
      boolean isExactDuplicate = location.getElapsedRealtimeNanos() == mSavedLocation.getElapsedRealtimeNanos()
                              && location.getLatitude() == mSavedLocation.getLatitude()
                              && location.getLongitude() == mSavedLocation.getLongitude();
      if (isExactDuplicate)
      {
        Logger.d(TAG, "Rejected exact duplicate");
        return;
      }
    }

    mSavedLocation = location;
    ++mAcceptedFixes;
    mProviderDiagnostics.accepted(location.getProvider());
    if (mLastAcceptedNanos > 0 && fixTime > mLastAcceptedNanos)
      mLastFixIntervalNanos = fixTime - mLastAcceptedNanos;
    mLastAcceptedNanos = fixTime;
    mMyPosition = null;
    notifyLocationUpdated();
  }

  private void updateProviderDecision(Location location)
  {
    if (Double.isNaN(mTimeAtLastProviderChange))
      mTimeAtLastProviderChange = location.getElapsedRealtimeNanos();

    String provider = location.getProvider();

    Integer cnt = mProviderLocationCounts.getOrDefault(provider, 0);
    Float avg = mProviderAccuracyMeans.getOrDefault(provider, 0.0f);

    if (cnt == null || avg == null)
    {
      mProviderLocationCounts.clear();
      mProviderAccuracyMeans.clear();
      return;
    }

    int count = cnt;
    float average = avg;

    float accuracy = location.getAccuracy();
    int newCount = count + 1;
    float newAverage = (count * average + accuracy) / newCount;

    mProviderLocationCounts.put(provider, newCount);
    mProviderAccuracyMeans.put(provider, newAverage);

    double currentTime = location.getElapsedRealtimeNanos();
    double timeDiff = (currentTime - mTimeAtLastProviderChange) * 1.0E-9;

    if (timeDiff > INTERVAL_PROVIDER_DECISION)
    {
      mCurrentProvider = getMinAccuracyProvider();
      Logger.d(TAG, "Selected: " + mCurrentProvider + ", with acc. " + mProviderAccuracyMeans.get(mCurrentProvider));
      mTimeAtLastProviderChange = currentTime;
      mProviderLocationCounts.clear();
      mProviderAccuracyMeans.clear();
    }
  }

  private void resetProviderDecision()
  {
    mCurrentProvider = null;
    mProviderLocationCounts.clear();
    mProviderAccuracyMeans.clear();
    mTimeAtLastProviderChange = Double.NaN;
  }

  private String getMinAccuracyProvider()
  {
    String minAccuracyProvider = null;
    float minAccuracy = Float.MAX_VALUE;
    for (String p : mProviderAccuracyMeans.keySet())
    {
      Float pAcc = mProviderAccuracyMeans.get(p);
      if (pAcc == null)
        continue;
      float pAccuracy = pAcc;

      if (pAccuracy < minAccuracy)
      {
        minAccuracy = pAccuracy;
        minAccuracyProvider = p;
      }
    }
    return minAccuracyProvider;
  }

  // Used by GoogleFusedLocationProvider.
  @SuppressWarnings("unused")
  @Override
  @UiThread
  public void onLocationResolutionRequired(@NonNull PendingIntent pendingIntent)
  {
    Logger.d(TAG);

    if (!isActive())
    {
      Logger.w(TAG, "Provider is not active");
      return;
    }

    // Stop provider until location resolution is granted.
    stop();
    LocationState.nativeOnLocationError(LocationState.ERROR_GPS_OFF);

    mListenersIterator.rewind();
    while (mListenersIterator.hasNext())
      mListenersIterator.next().onLocationResolutionRequired(pendingIntent);
  }

  // Used by GoogleFusedLocationProvider.
  @SuppressWarnings("unused")
  @RequiresPermission(anyOf = {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION})
  @Override
  @UiThread
  public void onFusedLocationUnsupported()
  {
    // Try to downgrade to the native provider first and restart the service before notifying the user.
    Logger.d(TAG, "provider = " + mLocationProvider.getClass().getSimpleName() + " is not supported,"
                      + " downgrading to use native provider");
    mLocationProvider.stop();
    clearBarometerGpsObservation();
    mLocationProvider = new AndroidNativeProvider(mContext, this);
    mActive = true;
    mLocationProvider.start(mInterval);
  }

  // RouteSimulationProvider doesn't really require location permissions.
  @SuppressLint("MissingPermission")
  public void startNavigationSimulation(JunctionInfo[] points)
  {
    Logger.i(TAG);
    mLocationProvider.stop();
    clearBarometerGpsObservation();
    mLocationProvider = new RouteSimulationProvider(mContext, this, points);
    mActive = true;
    mLocationProvider.start(mInterval);
  }

  @Override
  @UiThread
  public void onLocationDisabled()
  {
    Logger.d(TAG, "provider = " + mLocationProvider.getClass().getSimpleName()
                      + " settings = " + LocationUtils.areLocationServicesTurnedOn(mContext));

    stop();
    LocationState.nativeOnLocationError(LocationState.ERROR_GPS_OFF);

    mListenersIterator.rewind();
    while (mListenersIterator.hasNext())
      mListenersIterator.next().onLocationDisabled();
  }

  /**
   * Registers listener to obtain location updates.
   *
   * @param listener    listener to be registered.
   */
  @UiThread
  public void addListener(@NonNull LocationListener listener)
  {
    Logger.d(TAG, "listener: " + listener + " count was: " + mListeners.size());

    mListeners.addObserver(listener);
    if (mSavedLocation != null)
      listener.onLocationUpdated(mSavedLocation);
  }

  /**
   * Removes given location listener.
   * @param listener listener to unregister.
   */
  @UiThread
  public void removeListener(@NonNull LocationListener listener)
  {
    Logger.d(TAG, "listener: " + listener + " count was: " + mListeners.size());
    mListeners.removeObserver(listener);
  }

  private long calcLocationUpdatesInterval()
  {
    return Config.getLocationUpdateIntervalMs();
  }

  /**
   * Restart the location with a new refresh interval if changed.
   */
  @RequiresPermission(anyOf = {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION})
  public void restartWithNewMode()
  {
    if (!isActive())
    {
      start();
      return;
    }

    final long newInterval = calcLocationUpdatesInterval();
    if (newInterval == mInterval)
      return;

    Logger.i(TAG, "update refresh interval: old = " + mInterval + " new = " + newInterval);
    mLocationProvider.stop();
    mInterval = newInterval;
    mLastAcceptedNanos = 0;
    mLastFixIntervalNanos = -1;
    mLastRecoveryNanos = android.os.SystemClock.elapsedRealtimeNanos();
    mColdRecoveryAttempted = false;
    mReceivedFixes = 0;
    mAcceptedFixes = 0;
    mProviderDiagnostics.reset();
    resetProviderDecision();
    mLocationProvider.start(newInterval);
    mHandler.removeCallbacks(mLocationTimeoutRunnable);
    mHandler.postDelayed(mLocationTimeoutRunnable, LOCATION_UPDATE_TIMEOUT_MS);
  }

  /** Apply a new request interval without enabling a previously disabled receiver. */
  @UiThread
  @SuppressLint("MissingPermission")
  public void applyLocationUpdateInterval()
  {
    if (isActive() && !(mLocationProvider instanceof RouteSimulationProvider) &&
        LocationUtils.checkLocationPermission(mContext))
      restartWithNewMode();
  }

  /** Recreate the provider when the user changes network or location settings. */
  @UiThread
  @SuppressLint("MissingPermission")
  public void refreshLocationProvider()
  {
    if (mLocationProvider instanceof RouteSimulationProvider)
      return;
    final boolean active = isActive();
    if (active)
      stop();
    clearBarometerGpsObservation();
    mLocationProvider = mLocationProviderFactory.getProvider(mContext, this);
    mSavedLocation = null;
    mMyPosition = null;
    resetProviderDecision();
    if (active && LocationUtils.checkLocationPermission(mContext))
      start();
  }

  /**
   * Starts polling location updates.
   */
  @RequiresPermission(anyOf = {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION})
  public void start()
  {
    if (isActive())
    {
      Logger.d(TAG, "Already started");
      return;
    }

    Logger.i(TAG);
    checkForAgpsUpdates();

    if (LocationUtils.checkFineLocationPermission(mContext))
      mSensorHelper.start();

    final long oldInterval = mInterval;
    mInterval = calcLocationUpdatesInterval();
    Logger.i(TAG, "provider = " + mLocationProvider.getClass().getSimpleName() + " mInFirstRun = " + mInFirstRun
                      + " oldInterval = " + oldInterval + " interval = " + mInterval);
    resetProviderDecision();
    mLastAcceptedNanos = 0;
    mLastFixIntervalNanos = -1;
    mColdRecoveryAttempted = false;
    mReceivedFixes = 0;
    mAcceptedFixes = 0;
    mProviderDiagnostics.reset();
    mLastRecoveryNanos = android.os.SystemClock.elapsedRealtimeNanos();
    mActive = true;
    subscribeToGnssStatusUpdates();
    mLocationProvider.start(mInterval);
    mHandler.postDelayed(mLocationTimeoutRunnable, LOCATION_UPDATE_TIMEOUT_MS);
  }

  /**
   * Stops the polling location updates.
   */
  public void stop()
  {
    clearBarometerGpsObservation();
    if (!isActive())
    {
      Logger.d(TAG, "Already stopped");
      return;
    }

    Logger.i(TAG);
    mLocationProvider.stop();
    unsubscribeFromGnssStatusUpdates();
    mSatellitesVisible = -1;
    mSatellitesUsed = -1;
    mSensorHelper.stop();
    mHandler.removeCallbacks(mLocationTimeoutRunnable);
    mActive = false;
  }

  /**
   * Resume location services when entering the foreground.
   */
  public void resumeLocationInForeground()
  {
    if (isActive())
    {
      checkForAgpsUpdates();
      return;
    }
    else if (!Map.isEngineCreated())
    {
      // LocationState.nativeGetMode() is initialized only after drape creation.
      // https://github.com/organicmaps/organicmaps/issues/1128#issuecomment-1784435190
      Logger.d(TAG, "Engine is not created yet.");
      return;
    }
    else if (LocationState.getMode() == LocationState.NOT_FOLLOW_NO_POSITION)
    {
      Logger.i(TAG, "Location updates are stopped by the user manually.");
      return;
    }
    else if (!LocationUtils.checkLocationPermission(mContext))
    {
      Logger.i(TAG, "Permissions ACCESS_FINE_LOCATION and ACCESS_COARSE_LOCATION are not granted");
      return;
    }

    start();
  }

  /** Requests platform GNSS assistance independently of the app HTTP policy. */
  @SuppressWarnings("deprecation")
  public void checkForAgpsUpdates()
  {
    if (!Config.isAgpsEnabled() || !LocationUtils.checkFineLocationPermission(mContext))
      return;

    final NetworkInfo network = ConnectionState.INSTANCE.getActiveNetwork();
    if (network == null || !network.isConnected())
      return;

    long previousTimestamp = Config.getAgpsTimestamp();
    long currentTimestamp = System.currentTimeMillis();
    if (previousTimestamp > 0 && currentTimestamp >= previousTimestamp &&
        currentTimestamp - previousTimestamp < AGPS_EXPIRATION_TIME_MS)
      return;

    final LocationManager manager = (LocationManager) mContext.getSystemService(Context.LOCATION_SERVICE);
    if (manager == null || !manager.isProviderEnabled(LocationManager.GPS_PROVIDER))
      return;

    long elapsed = android.os.SystemClock.elapsedRealtime();
    if (mLastAgpsAttemptMillis >= 0 && elapsed - mLastAgpsAttemptMillis < 5 * 60 * 1000L)
      return;
    mLastAgpsAttemptMillis = elapsed;
    try
    {
      boolean dataAccepted = manager.sendExtraCommand(LocationManager.GPS_PROVIDER, "force_xtra_injection", null);
      boolean timeAccepted = manager.sendExtraCommand(LocationManager.GPS_PROVIDER, "force_time_injection", null);
      if (dataAccepted)
        Config.setAgpsTimestamp(currentTimestamp);
      Logger.d(TAG, "GNSS assistance command accepted: data=" + dataAccepted + " time=" + timeAccepted);
    }
    catch (RuntimeException e)
    {
      // Vendor GNSS implementations may reject or not support these commands.
      // Assistance must never prevent ordinary GPS navigation.
      Logger.w(TAG, "A-GPS assistance request not available");
    }
  }

  private void subscribeToGnssStatusUpdates()
  {
    // Subscribe to the low-level GNSS status to keep the green dot location indicator always firing.
    // https://github.com/organicmaps/organicmaps/issues/5999#issuecomment-1793713369
    if (!LocationUtils.checkFineLocationPermission(mContext))
      return;
    final LocationManager locationManager = (LocationManager) mContext.getSystemService(Context.LOCATION_SERVICE);
    mGnssCallbackRegistered = LocationManagerCompat.registerGnssStatusCallback(
        locationManager, ContextCompat.getMainExecutor(mContext), mGnssStatusCallback);
  }

  private void unsubscribeFromGnssStatusUpdates()
  {
    final LocationManager locationManager = (LocationManager) mContext.getSystemService(Context.LOCATION_SERVICE);
    LocationManagerCompat.unregisterGnssStatusCallback(locationManager, mGnssStatusCallback);
    mGnssCallbackRegistered = false;
    mGnssStarted = false;
    mDetailedGnssStatus = null;
    mDetailedGnssTimeNs = -1;
    mTtffMs = -1;
    mDetailedFixes.clear();
  }

  @UiThread
  public boolean isInFirstRun()
  {
    return mInFirstRun;
  }

  @UiThread
  public void onEnteredIntoFirstRun()
  {
    Logger.i(TAG);
    mInFirstRun = true;
  }

  @UiThread
  public void onExitFromFirstRun()
  {
    Logger.i(TAG);
    if (!mInFirstRun)
      throw new AssertionError("Must be called only after 'onEnteredIntoFirstRun' method!");

    mInFirstRun = false;

    // If there is a location we need just to pass it to the listeners, so that
    // my position state machine will be switched to the FOLLOW state.
    if (mSavedLocation != null)
    {
      notifyLocationUpdated();
      Logger.d(TAG, "Current location is available, so play the nice zoom animation");
      Framework.nativeRunFirstLaunchAnimation();
    }
  }
}
