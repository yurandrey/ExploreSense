package app.organicmaps.sdk.location;

import static org.junit.Assert.*;
import org.junit.Test;

public class TrackSamplingPolicyTest
{
  private static final long S=1_000_000_000L;
  private static TrackSamplingPolicy policy(TrackSamplingPolicy.Mode mode)
  { return new TrackSamplingPolicy(mode,5,10,30,S); }
  private static boolean fix(TrackSamplingPolicy p,long second,double lon)
  { return p.accept(second*S,100000+second*1000,second*S,0,lon,5,false); }

  @Test public void timeRecordsStationaryFixesAndNoExtraDistanceGate()
  {
    var p=policy(TrackSamplingPolicy.Mode.TIME);
    assertTrue(fix(p,1,0)); assertFalse(fix(p,5,0.001));
    assertTrue(fix(p,6,0)); assertFalse(fix(p,6,0));
    assertTrue(fix(p,11,0));
  }

  @Test public void distanceUsesLastRecordedPosition()
  {
    var p=policy(TrackSamplingPolicy.Mode.DISTANCE);
    assertTrue(fix(p,1,0)); assertFalse(fix(p,2,0.00004));
    assertFalse(fix(p,3,0.00008)); assertTrue(fix(p,4,0.0001));
    assertFalse(fix(p,40,0.0001));
  }

  @Test public void eitherAndBothAreDistinct()
  {
    var either=policy(TrackSamplingPolicy.Mode.EITHER);
    var both=policy(TrackSamplingPolicy.Mode.BOTH);
    assertTrue(fix(either,1,0)); assertTrue(fix(both,1,0));
    assertTrue(fix(either,2,0.0002)); assertFalse(fix(both,2,0.0002));
    assertFalse(fix(both,6,0)); assertTrue(fix(both,7,0.0002));
    assertTrue(fix(either,7,0.0002));
  }

  @Test public void invalidFixesDoNotSeedSession()
  {
    var p=policy(TrackSamplingPolicy.Mode.TIME);
    assertFalse(p.accept(S-1,1000,S,0,0,5,false));
    assertFalse(p.accept(S,1000,17*S,0,0,5,false));
    assertFalse(p.accept(2*S,2000,S,0,0,5,false));
    assertFalse(p.accept(S,1000,S,0,0,31,false));
    assertFalse(p.accept(S,1000,S,0,0,0,false));
    assertFalse(p.accept(S,1000,S,0,0,Double.NaN,false));
    assertFalse(p.accept(S,1000,S,Double.NaN,0,5,false));
    assertFalse(p.accept(S,1000,S,0,181,5,false));
    assertFalse(p.accept(S,1000,S,0,0,5,true));
    assertTrue(fix(p,1,0)); assertTrue(fix(p,6,0));
  }

  @Test public void monotonicIntervalsAndOrderedUtc()
  {
    var p=policy(TrackSamplingPolicy.Mode.TIME);
    assertTrue(p.accept(S,100000,S,0,0,5,false));
    assertFalse(p.accept(2*S,9999999,2*S,0,0,5,false));
    assertFalse(p.accept(6*S,99999,6*S,0,0,5,false));
    assertFalse(p.accept(5*S,100001,6*S,0,0,5,false));
    assertTrue(p.accept(7*S,100001,7*S,0,0,5,false));
  }

  @Test public void dateLineAndNewSession()
  {
    var p=policy(TrackSamplingPolicy.Mode.DISTANCE);
    assertTrue(fix(p,1,179.99999)); assertFalse(fix(p,2,-179.99999));
    assertTrue(fix(p,3,-179.9998));
    assertTrue(fix(policy(TrackSamplingPolicy.Mode.DISTANCE),1,0));
  }

  @Test public void settingsRoundTripAndRecoveredUtcBoundary()
  {
    var p=TrackSamplingPolicy.parse("BOTH,20,50,15",10*S,20000);
    assertEquals("BOTH,20,50,15",p.encode());
    assertFalse(p.accept(10*S,20000,10*S,0,0,5,false));
    assertTrue(p.accept(11*S,21000,11*S,0,0,5,false));
    assertFalse(p.accept(12*S,22000,12*S,0,0.01,5,false));
    assertTrue(p.accept(31*S,41000,31*S,0,0.01,5,false));
    try { TrackSamplingPolicy.parse("TIME,5,10,0",0,0); fail(); }
    catch (IllegalArgumentException expected) {}
  }

  @Test(expected=IllegalArgumentException.class) public void rejectsInvalidSettings()
  { new TrackSamplingPolicy(TrackSamplingPolicy.Mode.TIME,0,10,30,0); }
}
