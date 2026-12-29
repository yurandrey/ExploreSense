// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import org.junit.Test;
import static org.junit.Assert.*;

public final class MwmRouteProfileTest
{
  private static final double N=Double.NaN;

  @Test public void actualZeroNegativeAndReverseSlopeRemainValid()
  {
    var p=new MwmRouteProfile(new double[]{0,10,-10,0,10,20,0,-5,20,30,-5,4});
    assertEquals(1,p.runs.size());assertEquals(4,p.runs.get(0).size());
    assertEquals(-10,p.minimumMeters,0);assertEquals(4,p.maximumMeters,0);
    assertEquals(19,p.ascentMeters,0);assertEquals(5,p.descentMeters,0);
    assertEquals(30,p.knownDistanceMeters,0);assertEquals(3,p.knownEdges);
  }

  @Test public void missingEndpointsAndMiddleAreNeverConnected()
  {
    var p=new MwmRouteProfile(new double[]{
      0,10,N,N,10,20,2,4,20,30,N,N,30,40,100,90,40,50,N,N});
    assertEquals(2,p.runs.size());assertEquals(50,p.distanceMeters,0);
    assertEquals(20,p.knownDistanceMeters,0);assertEquals(2,p.knownEdges);
    assertEquals(10,p.runs.get(0).get(0).distanceMeters(),0);
    assertEquals(40,p.runs.get(1).get(1).distanceMeters(),0);
    assertEquals(2,p.ascentMeters,0);assertEquals(10,p.descentMeters,0);
    assertThrows(UnsupportedOperationException.class,()->p.runs.get(0).clear());
  }

  @Test public void incompatibleSharedVertexIsSeparateEvenWithCompleteCoverage()
  {
    var p=new MwmRouteProfile(new double[]{0,10,0,10,10,20,30,35});
    assertEquals(2,p.runs.size());assertEquals(1,p.discontinuities);
    assertEquals(15,p.ascentMeters,0);
    assertEquals(20,p.knownDistanceMeters,0);
  }

  @Test public void emptyCoverageHasUndefinedStatistics()
  {
    var p=new MwmRouteProfile(new double[]{0,0,N,N,0,10,N,N});
    assertTrue(p.runs.isEmpty());assertEquals(0,p.knownEdges);
    assertTrue(Double.isNaN(p.minimumMeters));assertTrue(Double.isNaN(p.ascentMeters));
  }

  @Test public void rejectsMalformedWireRecords()
  {
    assertThrows(IllegalArgumentException.class,()->new MwmRouteProfile(null));
    assertThrows(IllegalArgumentException.class,()->new MwmRouteProfile(new double[]{1,10,0,1}));
    assertThrows(IllegalArgumentException.class,()->new MwmRouteProfile(new double[]{0,10,0,N}));
    assertThrows(IllegalArgumentException.class,()->new MwmRouteProfile(new double[]{0,10,-32768,0}));
    assertThrows(IllegalArgumentException.class,()->new MwmRouteProfile(new double[]{0,0,0,1}));
    assertThrows(IllegalArgumentException.class,()->new MwmRouteProfile(new double[]{0,10,0,1,11,20,1,2}));
    assertThrows(IllegalArgumentException.class,()->new MwmRouteProfile(new double[]{0,Double.POSITIVE_INFINITY,N,N}));
    assertThrows(IllegalArgumentException.class,()->new MwmRouteProfile(new double[80000]));
  }
}
