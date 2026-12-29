// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

/** Independent GPS observation converted once from WGS84. Accuracy is
 * the GNSS input uncertainty, not a bound on the converted result. */
public record Egm2008Fix(TerrainGeometry.Point point,HeightReference.Height height,
    double inputAccuracyM,long timeNs)
{
  public static final long MAX_AGE_NS=20_000_000_000L;
  public static final long MAX_PAIR_NS=5_000_000_000L;

  public Egm2008Fix
  {
    if(point==null || height==null || height.datum()!=TerrainGrid.Datum.EGM2008 ||
        !(inputAccuracyM>0 && inputAccuracyM<=30) || timeNs<=0)
      throw new IllegalArgumentException("Invalid EGM2008 GPS observation");
  }

  public static boolean fresh(long time,long now)
  { return time>0 && now>=time && now-time<=MAX_AGE_NS; }

  public boolean fresh(long now) { return fresh(timeNs,now); }

  public boolean pairsWith(long pressureNs,long now)
  { return fresh(now) && fresh(pressureNs,now) && Math.abs(pressureNs-timeNs)<=MAX_PAIR_NS; }
}
