package app.organicmaps.sdk.location;

import android.location.Location;
import android.os.Build;
import android.os.SystemClock;
import app.organicmaps.sdk.util.Config;

/** Android front end to the existing native track recorder. A session is armed only by
 * the foreground recording service. Map/navigation updates are independent of sampling. */
public class TrackRecorder
{
  private static TrackSamplingPolicy session;
  private static boolean starting, paused, firstSample;
  private static long generation;
  private static String sessionSettings;
  private static long restStartUtc, restStartElapsed;

  public static native void nativeStartTrackRecording();
  public static native void nativeStopTrackRecording();
  public static native boolean nativeDiscardTrackRecording();
  public static native boolean nativeSaveTrackRecordingWithName(String name);
  public static native boolean nativeHasStorageError();
  private static native boolean nativeBeginRest(long utcMs);
  private static native boolean nativeEndRest(long utcMs,long durationMs,boolean estimated);
  private static native long nativeOpenRestStartMs();
  public static native String nativeRestInfo();
  public static native String nativeSavedRestInfo(long trackId);
  public static native boolean nativeIsTrackRecordingEmpty();
  public static native boolean nativeIsTrackRecordingEnabled();

  private static native long nativeLastRecordedUtcMs();
  private static native void nativeRecordSample(long time,double lat,double lon,float accuracy,
      double altitude,float speed,float bearing,float verticalAccuracy,boolean segmentStart);

  public static TrackSamplingPolicy settings()
  {
    try { return TrackSamplingPolicy.parse(Config.getTrackSampling(),0,0); }
    catch (IllegalArgumentException ex) { return TrackSamplingPolicy.parse(TrackSamplingPolicy.DEFAULT_SETTINGS,0,0); }
  }

  public static synchronized long markStarting()
  {
    starting=true;
    return ++generation;
  }

  public static synchronized boolean isActiveOrStarting() { return starting || session != null; }
  public static synchronized boolean isStarting() { return starting; }
  public static synchronized boolean isPaused() { return paused; }
  public static synchronized boolean isCurrentStart(long token)
  { return token==generation && (starting || session!=null); }

  public static synchronized boolean beginSampling(long token)
  {
    if (!isCurrentStart(token) || !nativeIsTrackRecordingEnabled()) return false;
    starting=false;
    if (session != null) return true;
    if (sessionSettings==null) sessionSettings=settings().encode();
    long lastUtc=nativeLastRecordedUtcMs();
    if (nativeHasStorageError() || !finishRest()) return false;
    session=TrackSamplingPolicy.parse(sessionSettings,SystemClock.elapsedRealtimeNanos(),lastUtc);
    paused=false;
    firstSample=true;
    return true;
  }

  public static synchronized void pauseSampling()
  {
    ++generation;
    session=null;
    starting=false;
    paused=true;
    nativeLastRecordedUtcMs(); // Drain queued samples before suspending the service.
  }

  public static synchronized boolean isResting()
  {
    return nativeIsTrackRecordingEnabled() && nativeOpenRestStartMs()>0;
  }

  public static synchronized boolean beginRest()
  {
    if (session==null || starting || nativeHasStorageError()) return false;
    long utc=System.currentTimeMillis(), elapsed=SystemClock.elapsedRealtime();
    pauseSampling();
    if (!nativeBeginRest(utc)) return false;
    restStartUtc=utc;
    restStartElapsed=elapsed;
    return true;
  }

  public static synchronized long currentRestDuration(long startUtc)
  {
    if (restStartUtc==startUtc)
      return Math.max(0,SystemClock.elapsedRealtime()-restStartElapsed);
    return TrackRestStops.recoveredDuration(startUtc,System.currentTimeMillis());
  }

  public static synchronized boolean currentRestEstimated(long startUtc)
  { return restStartUtc!=startUtc; }

  public static synchronized boolean finishRest()
  {
    long start=nativeOpenRestStartMs();
    if (start==0) return true;
    long now=System.currentTimeMillis();
    boolean estimated=currentRestEstimated(start);
    long duration=estimated ? TrackRestStops.recoveredDuration(start,now) : currentRestDuration(start);
    if (!nativeEndRest(now,duration,estimated)) return false;
    restStartUtc=restStartElapsed=0;
    return true;
  }

  public static synchronized void serviceStopped(long token)
  {
    if (token!=generation) return;
    session=null;
    starting=false;
  }

  public static synchronized void endSampling()
  {
    ++generation;
    session=null;
    starting=paused=firstSample=false;
    sessionSettings=null;
    restStartUtc=restStartElapsed=0;
  }

  public static synchronized void offerLocation(Location fix)
  {
    if (session == null || !nativeIsTrackRecordingEnabled() || nativeHasStorageError() || !fix.hasAccuracy()) return;
    if (!session.accept(fix.getElapsedRealtimeNanos(),fix.getTime(),SystemClock.elapsedRealtimeNanos(),
        fix.getLatitude(),fix.getLongitude(),fix.getAccuracy(),fix.isFromMockProvider())) return;
    float vertical=Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && fix.hasVerticalAccuracy() ?
        fix.getVerticalAccuracyMeters() : -1;
    nativeRecordSample(fix.getTime(),fix.getLatitude(),fix.getLongitude(),fix.getAccuracy(),
        fix.hasAltitude() ? fix.getAltitude() : Double.NaN,
        fix.hasSpeed() ? fix.getSpeed() : -1,fix.hasBearing() ? fix.getBearing() : -1,vertical,firstSample);
    firstSample=false;
  }
}
