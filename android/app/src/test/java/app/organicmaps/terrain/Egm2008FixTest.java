// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import org.junit.Test;
import static org.junit.Assert.*;

public final class Egm2008FixTest
{
  private static final long S=1_000_000_000L;
  private static final TerrainGeometry.Point POINT=new TerrainGeometry.Point(60,25);
  private static final HeightReference.Height HEIGHT=new HeightReference.Height(123.4,TerrainGrid.Datum.EGM2008);
  private static Egm2008Fix fix() { return new Egm2008Fix(POINT,HEIGHT,10,100*S); }

  @Test public void freshnessRejectsFutureAndOldFixes()
  {
    var fix=fix();
    assertFalse(fix.fresh(99*S));assertTrue(fix.fresh(100*S));
    assertTrue(fix.fresh(120*S));assertFalse(fix.fresh(120*S+1));
    assertFalse(Egm2008Fix.fresh(0,100*S));
    assertFalse(Egm2008Fix.fresh(-1,100*S));
  }

  @Test public void pressureMustBeFreshAndCloseToFixTime()
  {
    var fix=fix();
    assertTrue(fix.pairsWith(95*S,110*S));
    assertTrue(fix.pairsWith(105*S,110*S));
    assertFalse(fix.pairsWith(95*S-1,110*S));
    assertFalse(fix.pairsWith(105*S+1,110*S));
    assertFalse(fix.pairsWith(102*S,101*S));
    assertFalse(fix.pairsWith(95*S,116*S));
    assertFalse(fix.pairsWith(105*S,121*S));
  }

  @Test public void onlyFiniteTypedEgm2008AndQualifiedGpsAccuracyAllowed()
  {
    for(var datum:new TerrainGrid.Datum[]{TerrainGrid.Datum.UNKNOWN,TerrainGrid.Datum.EGM96,TerrainGrid.Datum.WGS84_ELLIPSOID})
      assertThrows(IllegalArgumentException.class,()->new Egm2008Fix(POINT,
          new HeightReference.Height(10,datum),5,100*S));
    for(double accuracy:new double[]{0,-1,30.001,Double.NaN,Double.POSITIVE_INFINITY})
      assertThrows(IllegalArgumentException.class,()->new Egm2008Fix(POINT,HEIGHT,accuracy,100*S));
    assertThrows(IllegalArgumentException.class,()->new Egm2008Fix(POINT,HEIGHT,5,0));
    assertSame(HEIGHT,new Egm2008Fix(POINT,HEIGHT,30,100*S).height());
  }
}
