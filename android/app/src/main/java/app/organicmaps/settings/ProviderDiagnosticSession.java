package app.organicmaps.settings;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import androidx.core.content.ContextCompat;
import app.organicmaps.sdk.util.LocationUtils;

/** Explicit foreground request to one real Android provider. Never injects a fix into navigation. */
final class ProviderDiagnosticSession implements LocationListener
{
  private final LocationManager manager;
  private final Context context;
  private final String provider;
  private boolean running;
  private Location latest;
  private long count, interval = -1, started, firstFix = -1;

  ProviderDiagnosticSession(Context context, String provider)
  {
    this.context = context.getApplicationContext();
    this.provider = provider;
    manager = (LocationManager) this.context.getSystemService(Context.LOCATION_SERVICE);
  }

  boolean available()
  {
    try { return manager != null && provider != null && manager.getAllProviders().contains(provider); }
    catch (RuntimeException ignored) { return false; }
  }

  @SuppressLint("MissingPermission")
  boolean start()
  {
    stop();
    if (!available() || !LocationUtils.checkFineLocationPermission(context)) return false;
    try
    {
      if (!manager.isProviderEnabled(provider)) return false;
      started = SystemClock.elapsedRealtimeNanos();
      running = true;
      manager.requestLocationUpdates(provider, 1000L, 0f, this, Looper.getMainLooper());
      return true;
    }
    catch (RuntimeException ignored) { stop(); return false; }
  }

  // Lint does not recognize the SDK-dependent permission guard below.
  // Retain the actual guard for API 21–22 and cleanup after revocation on API 23+.
  @SuppressLint("MissingPermission")
  void stop()
  {
    running = false;
    // API 21–22 require a location permission even for removing a listener.
    // On newer releases always attempt cleanup, including after permission revocation.
    if (manager != null && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED))
      try { manager.removeUpdates(this); }
      catch (RuntimeException ignored) {}
    latest = null;
    count = 0;
    interval = -1;
    firstFix = -1;
  }

  boolean running() { return running; }
  Location latest() { return latest; }
  long count() { return count; }
  long intervalNs() { return interval; }
  long firstFixNs() { return firstFix; }

  @Override public void onLocationChanged(Location value)
  {
    if (!running || value == null) return;
    long stamp = value.getElapsedRealtimeNanos();
    if (stamp < started || stamp > SystemClock.elapsedRealtimeNanos() ||
        (latest != null && stamp <= latest.getElapsedRealtimeNanos())) return;
    if (latest != null) interval = stamp - latest.getElapsedRealtimeNanos();
    else firstFix = SystemClock.elapsedRealtimeNanos() - started;
    latest = new Location(value);
    ++count;
  }

  @Override public void onProviderDisabled(String name) { stop(); }
  @Override public void onProviderEnabled(String name) {}
  @Override public void onStatusChanged(String name, int status, Bundle extras) {}
}
