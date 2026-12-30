// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.sdk.measurements;

import app.organicmaps.sdk.measurements.AutomaticAltitudeReference.Quality;

/** Native session-only independent EGM2008 pressure reference.
 * The trusted location adapter must qualify the fix before calling offer.
 * No acquisition, persistence, datum inference or Java fallback.
 * A handle exists only between the first offer and clear/close. */
public final class NativeAutomaticAltitudeReference implements AutoCloseable
{
  static { System.loadLibrary("organicmaps"); }
  private long handle;

  public record Snapshot(Quality quality,double referencePa,long ageNs,int samples,double inputAccuracyM) {}
  private static final Snapshot UNAVAILABLE=new Snapshot(Quality.UNAVAILABLE,Double.NaN,-1,0,Double.NaN);

  public synchronized boolean offer(double pressurePa,long pressureNs,double altitudeM,
      double verticalAccuracyM,long fixNs,long nowNs)
  {
    if(handle==0) handle=nativeCreate();
    return handle!=0 && nativeOffer(handle,pressurePa,pressureNs,altitudeM,verticalAccuracyM,fixNs,nowNs);
  }

  public synchronized Snapshot snapshot(long nowNs)
  {
    if(handle==0) return UNAVAILABLE;
    double[] data=nativeStatus(handle,nowNs);
    Quality quality=switch((int)data[0])
    {
      case 0 -> Quality.UNAVAILABLE;
      case 1 -> Quality.PROVISIONAL;
      case 2 -> Quality.TRACKING;
      case 3 -> Quality.HELD;
      default -> throw new IllegalStateException("Unknown native reference status");
    };
    return new Snapshot(quality,data[1],(long)data[2],(int)data[3],data[4]);
  }

  public Quality quality(long nowNs) { return snapshot(nowNs).quality(); }
  public double referencePa(long nowNs) { return snapshot(nowNs).referencePa(); }
  public long referenceAgeNs(long nowNs) { return snapshot(nowNs).ageNs(); }
  public int sampleCount(long nowNs) { return snapshot(nowNs).samples(); }
  public double inputAccuracyM(long nowNs) { return snapshot(nowNs).inputAccuracyM(); }

  public synchronized void clear()
  {
    if(handle!=0) { nativeClose(handle);handle=0; }
  }

  @Override public void close() { clear(); }

  private static native long nativeCreate();
  private static native boolean nativeOffer(long handle,double pressurePa,long pressureNs,double altitudeM,
      double verticalAccuracyM,long fixNs,long nowNs);
  private static native double[] nativeStatus(long handle,long nowNs);
  private static native void nativeClose(long handle);
}
