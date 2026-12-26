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
  private static boolean starting;

  public static native void nativeStartTrackRecording();
  public static native void nativeStopTrackRecording();
  public static native void nativeDiscardTrackRecording();
  public static native void nativeSaveTrackRecordingWithName(String name);
  public static native boolean nativeIsTrackRecordingEmpty();
  public static native boolean nativeIsTrackRecordingEnabled();

  private static native long nativeLastRecordedUtcMs();
  private static native void nativeRecordSample(long time,double lat,double lon,float accuracy,
      double altitude,float speed,float bearing,float verticalAccuracy);

  public static TrackSamplingPolicy settings()
  {
    try { return TrackSamplingPolicy.parse(Config.getTrackSampling(),0,0); }
    catch (IllegalArgumentException ex) { return TrackSamplingPolicy.parse(TrackSamplingPolicy.DEFAULT_SETTINGS,0,0); }
  }

  public static synchronized void markStarting() { starting=true; }

  public static synchronized boolean isActiveOrStarting() { return starting || session != null; }

  public static synchronized void beginSampling()
  {
    starting=false;
    if (session != null || !nativeIsTrackRecordingEnabled()) return;
    session=TrackSamplingPolicy.parse(settings().encode(),SystemClock.elapsedRealtimeNanos(),
        nativeLastRecordedUtcMs());
  }

  public static synchronized void endSampling() { session=null; starting=false; }

  public static synchronized void offerLocation(Location fix)
  {
    if (session == null || !nativeIsTrackRecordingEnabled() || !fix.hasAccuracy()) return;
    if (!session.accept(fix.getElapsedRealtimeNanos(),fix.getTime(),SystemClock.elapsedRealtimeNanos(),
        fix.getLatitude(),fix.getLongitude(),fix.getAccuracy(),fix.isFromMockProvider())) return;
    float vertical=Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && fix.hasVerticalAccuracy() ?
        fix.getVerticalAccuracyMeters() : -1;
    nativeRecordSample(fix.getTime(),fix.getLatitude(),fix.getLongitude(),fix.getAccuracy(),
        fix.hasAltitude() ? fix.getAltitude() : Double.NaN,
        fix.hasSpeed() ? fix.getSpeed() : -1,fix.hasBearing() ? fix.getBearing() : -1,vertical);
  }
}
