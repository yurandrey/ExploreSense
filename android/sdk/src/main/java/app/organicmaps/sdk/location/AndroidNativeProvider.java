package app.organicmaps.sdk.location;

import static android.Manifest.permission.ACCESS_COARSE_LOCATION;
import static android.Manifest.permission.ACCESS_FINE_LOCATION;
import static app.organicmaps.sdk.util.concurrency.UiThread.runLater;

import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.RequiresPermission;
import androidx.core.location.LocationListenerCompat;
import androidx.core.location.LocationManagerCompat;
import androidx.core.location.LocationRequestCompat;
import app.organicmaps.sdk.util.LocationUtils;
import app.organicmaps.sdk.util.ExploreNetworkPolicy;
import app.organicmaps.sdk.util.log.Logger;
import java.util.HashSet;
import java.util.Set;

public class AndroidNativeProvider extends BaseLocationProvider
{
  private static final String TAG = AndroidNativeProvider.class.getSimpleName();

  private class NativeLocationListener implements LocationListenerCompat
  {
    @Override
    public void onLocationChanged(@NonNull Location location)
    {
      if (!mProviders.isEmpty() && (ExploreNetworkPolicy.allowsOnlineFeatures() ||
          LocationManager.GPS_PROVIDER.equals(location.getProvider())))
        mListener.onLocationChanged(location);
    }

    @Override
    public void onProviderDisabled(@NonNull String provider)
    {
      Logger.d(TAG, "Disabled location provider: " + provider);
      mProviders.remove(provider);
      if (mProviders.isEmpty())
        mListener.onLocationDisabled();
    }

    @Override
    public void onProviderEnabled(@NonNull String provider)
    {
      Logger.d(TAG, "Enabled location provider: " + provider);
      // Only a registered, policy-authorized provider may participate.
      if (ExploreNetworkPolicy.allowsOnlineFeatures() || LocationManager.GPS_PROVIDER.equals(provider))
        mProviders.add(provider);
    }

    @Override
    public void onStatusChanged(String provider, int status, Bundle extras)
    {
      Logger.d(TAG, "Status changed for location provider: " + provider + "; new status = " + status);
    }
  }

  @NonNull
  private final Context mContext;
  @NonNull
  private final LocationManager mLocationManager;
  private final Set<String> mProviders;
  private int mGeneration;

  @NonNull
  final private NativeLocationListener mNativeLocationListener = new NativeLocationListener();

  public AndroidNativeProvider(@NonNull Context context, @NonNull BaseLocationProvider.Listener listener)
  {
    super(listener);
    mContext = context;
    mLocationManager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
    mProviders = new HashSet<>();
    // This service is always available on all versions of Android
    if (mLocationManager == null)
      throw new IllegalStateException("Can't get LOCATION_SERVICE");
  }

  // A permission is checked externally
  @Override
  @RequiresPermission(anyOf = {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION})
  public void start(long interval)
  {
    Logger.d(TAG);
    final int generation = ++mGeneration;
    if (!mProviders.isEmpty())
      throw new IllegalStateException("Already started");

    final LocationRequestCompat locationRequest =
        new LocationRequestCompat
            .Builder(interval)
            // The quality is a hint to providers on how they should weigh power vs accuracy tradeoffs.
            .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY)
            .build();

    if (!ExploreNetworkPolicy.allowsOnlineFeatures())
    {
      if (LocationUtils.checkFineLocationPermission(mContext) &&
          mLocationManager.isProviderEnabled(LocationManager.GPS_PROVIDER))
        mProviders.add(LocationManager.GPS_PROVIDER);
    }
    else if (mLocationManager.isProviderEnabled(LocationUtils.FUSED_PROVIDER))
    {
      // The FUSED provider takes into account both GPS and NETWORK and potentially other sensors as well.
      // https://issuetracker.google.com/issues/215186921#comment3
      mProviders.add(LocationUtils.FUSED_PROVIDER);
    }
    else
    {
      if (LocationUtils.checkFineLocationPermission(mContext) &&
          mLocationManager.isProviderEnabled(LocationManager.GPS_PROVIDER))
        mProviders.add(LocationManager.GPS_PROVIDER);

      if (mLocationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
        mProviders.add(LocationManager.NETWORK_PROVIDER);
    }
    
    if (mProviders.isEmpty())
    {
      // Call this callback in the next event loop to allow LocationHelper::start() to finish.
      Logger.e(TAG, "No providers available");
      runLater(() -> {
        if (generation == mGeneration && mProviders.isEmpty())
          mListener.onLocationDisabled();
      });
      return;
    }

    Location recent = null;
    for (String provider : mProviders)
    {
      Logger.d(TAG, "Request Android native provider '" + provider + "' to get locations at this interval = " + interval
                        + " ms");
      LocationManagerCompat.requestLocationUpdates(mLocationManager, provider, locationRequest, mNativeLocationListener,
                                                   Looper.myLooper());
      // An already available fix can be delivered immediately, without a new network request.
      Location cached = mLocationManager.getLastKnownLocation(provider);
      if (cached != null && (recent == null || cached.getElapsedRealtimeNanos() > recent.getElapsedRealtimeNanos()))
        recent = cached;
    }
    final Location cached = recent;
    if (cached != null)
      runLater(() -> {
        long age = android.os.SystemClock.elapsedRealtimeNanos() - cached.getElapsedRealtimeNanos();
        if (generation == mGeneration && !mProviders.isEmpty() && age >= 0 && age <= 5_000_000_000L)
          mListener.onLocationChanged(cached);
      });
  }

  @SuppressWarnings("MissingPermission")
  // A permission is checked externally
  @Override
  public void stop()
  {
    Logger.d(TAG);
    ++mGeneration;
    mProviders.clear();
    LocationManagerCompat.removeUpdates(mLocationManager, mNativeLocationListener);
  }
}
