package app.organicmaps.sdk.measurements;

import org.junit.Test;
import static org.junit.Assert.*;

public class InstrumentMathTest
{
  @Test public void headingNormalizationAndDeclination()
  {
    assertEquals(350, InstrumentMath.normalizeHeading(-10), 0.00001);
    assertEquals(5, InstrumentMath.trueHeading(350, 15), 0.00001);
    assertEquals(355, InstrumentMath.trueHeading(5, -10), 0.00001);
    assertTrue(Double.isNaN(InstrumentMath.normalizeHeading(Double.POSITIVE_INFINITY)));
  }

  @Test public void compassAnimationUsesShortestArcAndRetargets()
  {
    HeadingAnimation a = new HeadingAnimation();
    a.retarget(359, 0);
    a.retarget(1, 100);
    assertEquals(0, a.value(225), 0.00001);
    a.retarget(350, 225);
    assertEquals(0, a.value(225), 0.00001);
    assertEquals(355, a.value(350), 0.00001);
    a.retarget(350, 350); // repeated samples must not restart the animation
    assertEquals(350, a.value(475), 0.00001);
    assertFalse(a.running(475));
    a.clear();
    assertTrue(Double.isNaN(a.value(500)));
    a.retarget(1, 600);
    a.retarget(359, 700);
    assertEquals(0, a.value(825), 0.00001);
  }

  @Test public void tiltFlatSlopeAndVertical()
  {
    TiltReading flat = TiltReading.fromGravity(0, 0, 9.81, 0);
    assertNotNull(flat);
    assertEquals(0, flat.slopeDeg, 0.00001);
    assertEquals(0, TiltReading.fromGravity(0, 0, -9.81, 0).slopeDeg, 0.00001);
    TiltReading slope = TiltReading.fromGravity(4.905, 0, 9.81 * Math.sqrt(0.75), 0);
    assertEquals(30, slope.rightDeg, 0.00001);
    assertEquals(0, slope.topDeg, 0.00001);
    assertEquals(30, slope.slopeDeg, 0.00001);
    assertEquals(90, TiltReading.fromGravity(0, 9.81, 0, 0).slopeDeg, 0.00001);
    assertEquals(-90, TiltReading.fromGravity(-9.81, 0, 0, 0).rightDeg, 0.00001);
  }

  @Test public void tiltDisplayRotationAndInvalidData()
  {
    double z = 9.81 * Math.sqrt(0.75);
    TiltReading landscape = TiltReading.fromGravity(4.905, 0, z, 1);
    assertEquals(0, landscape.rightDeg, 0.00001);
    assertEquals(-30, landscape.topDeg, 0.00001);
    assertEquals(-30, TiltReading.fromGravity(4.905, 0, z, 2).rightDeg, 0.00001);
    assertEquals(30, TiltReading.fromGravity(4.905, 0, z, 3).topDeg, 0.00001);
    assertNull(TiltReading.fromGravity(0, 0, 0, 0));
    assertNull(TiltReading.fromGravity(Double.NaN, 0, 9.81, 0));
    assertNull(TiltReading.fromGravity(0, 0, 20, 0));
    assertNull(TiltReading.fromGravity(0, 0, 9.81, 4));
  }

  @Test public void stepSessionUsesDeltasAndRebases()
  {
    StepSession steps = new StepSession(0);
    assertFalse(steps.acceptCounter(1000));
    steps.start();
    assertTrue(steps.acceptCounter(1000));
    assertEquals(0, steps.count());
    assertTrue(steps.acceptCounter(1012));
    assertEquals(12, steps.count());
    assertFalse(steps.acceptCounter(Double.NaN));
    assertFalse(steps.acceptCounter(1012.5));
    assertTrue(steps.acceptCounter(2));
    assertTrue(steps.acceptCounter(4));
    assertEquals(14, steps.count());
    steps.pause();
    assertFalse(steps.acceptCounter(9));
    steps.start();
    assertTrue(steps.acceptCounter(30));
    assertEquals(14, steps.count());
    assertTrue(steps.acceptCounter(33));
    assertEquals(17, steps.count());
    steps.reset();
    assertEquals(0, steps.count());
    assertFalse(steps.active());
  }

  @Test public void elevationGestureAnchorsAndClamps()
  {
    RouteElevation e = new RouteElevation(new double[]{0,0,1000,20});
    double[] zoom = e.gestureWindow(1,0,2,0.5,0.5);
    assertArrayEquals(new double[]{250,750}, zoom, 0.00001);
    assertArrayEquals(new double[]{350,850}, e.gestureWindow(2,250,1,0,-0.2), 0.00001);
    assertArrayEquals(new double[]{500,1000}, e.gestureWindow(2,250,1,0,-10), 0.00001);
    assertArrayEquals(new double[]{0,1000}, e.gestureWindow(2,250,0.1,0.5,0.5), 0.00001);
  }

  @Test public void resetStepsPausesAndRejectsLateEvents()
  {
    StepSession steps=new StepSession(0);
    steps.start();
    assertTrue(steps.acceptCounter(1000));
    assertTrue(steps.acceptCounter(1012));
    steps.reset();
    assertFalse(steps.active());
    assertFalse(steps.hasBaseline());
    assertEquals(0,steps.count());
    assertFalse(steps.acceptCounter(1013));
    assertFalse(steps.acceptStep());
    steps.start();
    assertTrue(steps.acceptCounter(2000));
    assertEquals(0,steps.count());
    assertTrue(steps.acceptCounter(2003));
    assertEquals(3,steps.count());
    steps.reset();
    assertFalse(steps.active());
    assertEquals(0,steps.count());
  }

  @Test public void tiltNormalAxisDistinguishesFaceUpAndDown()
  {
    assertEquals(90, TiltReading.fromGravity(0,0,9.81,0).normalDeg, 0.00001);
    assertEquals(-90, TiltReading.fromGravity(0,0,-9.81,0).normalDeg, 0.00001);
    assertEquals(0, TiltReading.fromGravity(9.81,0,0,0).normalDeg, 0.00001);
  }

  @Test public void stepDetectorAndRestoredCount()
  {
    StepSession steps = new StepSession(20);
    assertFalse(steps.acceptStep());
    steps.start();
    assertTrue(steps.acceptStep());
    steps.start();
    assertTrue(steps.acceptStep());
    assertEquals(22, steps.count());
    steps.pause();
    assertFalse(steps.acceptStep());
  }

  @Test public void stopwatchPauseAndMonotonicElapsed()
  {
    MonotonicTimer watch = new MonotonicTimer(false, 0);
    assertTrue(watch.start(1000));
    assertEquals(0, watch.value(999));
    assertEquals(3000, watch.value(4000));
    assertFalse(watch.start(4000));
    watch.pause(4500);
    assertEquals(3500, watch.value(5000));
    assertTrue(watch.start(10000));
    assertEquals(3750, watch.value(10250));
    watch.reset();
    assertEquals(0, watch.value(20000));
    assertFalse(watch.running(20000));
  }

  @Test public void countdownStopsAtZeroAndResets()
  {
    MonotonicTimer timer = new MonotonicTimer(true, 5000);
    assertTrue(timer.start(1000));
    assertEquals(3000, timer.value(3000));
    timer.pause(3000);
    assertEquals(3000, timer.value(10000));
    assertTrue(timer.start(20000));
    assertEquals(1, timer.value(22999));
    assertEquals(0, timer.value(23000));
    assertTrue(timer.finished(100000));
    assertFalse(timer.running(100000));
    assertFalse(timer.start(100000));
    timer.reset();
    assertEquals(5000, timer.value(100001));
    timer.setDuration(MonotonicTimer.MAX_DURATION_MS);
    assertEquals(MonotonicTimer.MAX_DURATION_MS, timer.value(100001));
  }

  @Test(expected = IllegalArgumentException.class)
  public void zeroCountdownRejected()
  {
    new MonotonicTimer(true, 0);
  }

  private static double angleError(double actual, double expected)
  {
    return Math.abs(((actual - expected + 540) % 360) - 180);
  }

  @Test public void astronomyReferencePositions()
  {
    // Independent Swiss Ephemeris/Moshier, topocentric geometric positions.
    // UTC millis, lat, lon, Sun az/alt, Moon az/alt, illuminated fraction.
    double[][] samples = {
        {1798200000000L, 60.17, 24.94, 202.81821, 3.99422, 2.21804, -7.22370, 0.96807},
        {1782032400000L, 60.17, 24.94, 149.58980, 50.57903, 77.52058, -7.07094, 0.44531},
        {1712599200000L, 32.78, -96.8, 163.55561, 63.93334, 164.12678, 63.78394, 0.00001},
        {1711350000000L, 0, 0, 87.90752, 13.52223, 268.81818, -14.02645, 0.99993},
        {-2194214400000L, -33.87, 151.21, 29.87704, 26.33807, 301.82584, 24.73929, 0.39143},
        {4101548400000L, 51.5, -0.12, 220.95311, 5.17541, 104.04410, 23.83616, 0.68714},
        {946728000000L, 89, 0, 179.18461, -22.03482, 237.84583, -11.25717, 0.23009}
    };
    for (double[] sample : samples)
    {
      long instant = (long) sample[0];
      Astronomy.Horizontal sun = Astronomy.position(Astronomy.Body.SUN, sample[1], sample[2], instant);
      Astronomy.Horizontal moon = Astronomy.position(Astronomy.Body.MOON, sample[1], sample[2], instant);
      assertTrue(angleError(sun.azimuthDeg, sample[3]) < 0.25);
      assertEquals(sample[4], sun.altitudeDeg, 0.25);
      assertTrue(angleError(moon.azimuthDeg, sample[5]) < 0.5);
      assertEquals(sample[6], moon.altitudeDeg, 0.25);
      assertEquals(sample[7], Astronomy.phase(instant).illuminated, 0.01);
    }
    long instant = 1798200000000L;
    Astronomy.Horizontal polaris = Astronomy.position(Astronomy.Body.POLARIS, 60.17, 24.94, instant);
    assertTrue(angleError(polaris.azimuthDeg, 0) < 2);
    assertEquals(60.17, polaris.altitudeDeg, 1.0);
  }

  @Test public void astronomyPolarDayAndNight()
  {
    long summer = 1782000000000L;
    long winter = 1798156800000L;
    long day = 86400000L;
    Astronomy.DayEvents s = Astronomy.events(Astronomy.Body.SUN, 80, 0, summer, summer+day, Astronomy.SUN_HORIZON);
    assertEquals(day, s.aboveMs);
    assertTrue(s.rises.isEmpty());
    assertTrue(s.sets.isEmpty());
    Astronomy.DayEvents w = Astronomy.events(Astronomy.Body.SUN, 80, 0, winter, winter+day, Astronomy.SUN_HORIZON);
    assertEquals(0, w.aboveMs);
    assertTrue(w.rises.isEmpty());
    assertTrue(w.sets.isEmpty());
  }

  @Test public void astronomyEventsAndShadow()
  {
    long day = 86400000L, start = 1711324800000L;
    Astronomy.DayEvents events = Astronomy.events(Astronomy.Body.SUN, 0, 0, start, start+day, Astronomy.SUN_HORIZON);
    assertEquals(1, events.rises.size());
    assertEquals(1, events.sets.size());
    assertEquals(12 * 3600000L, events.aboveMs, 600000);
    Astronomy.Horizontal sun = Astronomy.position(Astronomy.Body.SUN, 60.17, 24.94, 1782032400000L);
    Astronomy.Shadow shadow = Astronomy.shadow(sun, 1);
    assertNotNull(shadow);
    assertTrue(angleError(shadow.azimuthDeg, sun.azimuthDeg + 180) < 0.00001);
    assertEquals(1, shadow.lengthM * Math.tan(Math.toRadians(sun.altitudeDeg)), 0.00001);
    assertNull(Astronomy.shadow(sun, 0));
    assertNull(Astronomy.shadow(Astronomy.position(Astronomy.Body.SUN, 80, 0, 1798156800000L), 1));
    assertEquals(0, Astronomy.phase(1712599200000L).sector);
    assertEquals(4, Astronomy.phase(1711350000000L).sector);
    Astronomy.DayEvents twilight = Astronomy.events(Astronomy.Body.SUN, 0, 0, start, start+day, -18);
    assertTrue(twilight.aboveMs > events.aboveMs);
  }

  @Test(expected = IllegalArgumentException.class)
  public void astronomyRejectsInvalidCoordinates()
  {
    Astronomy.position(Astronomy.Body.SUN, 91, 0, 1711324800000L);
  }

  @Test(expected = IllegalArgumentException.class)
  public void astronomyRejectsInvalidDay()
  {
    Astronomy.events(Astronomy.Body.SUN, 0, 0, 1711324800000L, 1711497600000L, -6);
  }

  @Test public void deadlineCountdownPersistsMonotonicState()
  {
    DeadlineCountdown state = DeadlineCountdown.reset(5000).start(1000);
    assertEquals(6000, state.deadlineMs);
    assertEquals(3500, state.value(2500));
    DeadlineCountdown restored = new DeadlineCountdown(state.durationMs, state.remainingMs, state.deadlineMs);
    assertTrue(restored.running(5999));
    assertEquals(1, restored.value(5999));
    assertTrue(restored.due(6000));
    assertFalse(restored.running(6000));
    assertEquals(0, restored.value(100000));
    DeadlineCountdown paused = state.pause(2500);
    assertEquals(3500, paused.value(100000));
    assertFalse(paused.due(100000));
    assertEquals(103500, paused.start(100000).deadlineMs);
    assertEquals(105000, restored.start(100000).deadlineMs);
    assertEquals(0, restored.pause(6000).deadlineMs);
  }

  @Test(expected = IllegalArgumentException.class)
  public void deadlineCountdownRejectsInvalidState()
  {
    new DeadlineCountdown(1000, 1001, 0);
  }

  @Test public void geodesicEquatorAndDateline()
  {
    Geodesy.Inverse g = Geodesy.inverse(0, 0, 0, 1);
    assertEquals(111319.490793, g.distanceM, 0.001);
    assertEquals(90, g.initialDeg, 0.00001);
    assertEquals(90, g.finalDeg, 0.00001);
    assertFalse(g.approximate);
    Geodesy.Inverse date = Geodesy.inverse(0, 179, 0, -179);
    assertEquals(222638.981586, date.distanceM, 0.001);
    Geodesy.Point p = Geodesy.direct(0, 179, 90, date.distanceM);
    assertEquals(0, p.lat, 0.000001);
    assertEquals(-179, p.lon, 0.000001);
  }

  @Test public void geodesicReferenceAndRoundtrip()
  {
    Geodesy.Inverse g = Geodesy.inverse(-37.95103341666667, 144.42486788888888,
        -37.65282113888889, 143.92649552777777);
    assertEquals(54972.271, g.distanceM, 0.02);
    assertEquals(306.868159, g.initialDeg, 0.0001);
    Geodesy.Point p = Geodesy.direct(-37.95103341666667, 144.42486788888888, g.initialDeg, g.distanceM);
    assertEquals(-37.65282113888889, p.lat, 0.000001);
    assertEquals(143.92649552777777, p.lon, 0.000001);
    Geodesy.Inverse coincident = Geodesy.inverse(60, 180, 60, -180);
    assertEquals(0, coincident.distanceM, 0);
    assertTrue(Double.isNaN(coincident.initialDeg));
    Geodesy.Inverse antipodal = Geodesy.inverse(0, 0, 0, 180);
    assertTrue(antipodal.approximate);
    assertTrue(Double.isNaN(antipodal.initialDeg));
    assertEquals(20015114.44, antipodal.distanceM, 0.1);
  }

  @Test(expected = IllegalArgumentException.class)
  public void geodesicRejectsInvalidCoordinates()
  {
    Geodesy.inverse(91, 0, 0, 0);
  }

  @Test public void routeElevationStatsInterpolationAndZoom()
  {
    RouteElevation p = new RouteElevation(new double[]{0, 100, 100, 150, 200, 80, 400, 120});
    assertEquals(400, p.distanceM, 0);
    assertEquals(80, p.minM, 0);
    assertEquals(150, p.maxM, 0);
    assertEquals(90, p.ascentM, 0);
    assertEquals(70, p.descentM, 0);
    assertEquals(125, p.altitudeAt(50), 0);
    assertEquals(100, p.altitudeAt(300), 0);
    assertEquals(120, p.altitudeAt(400), 0);
    assertEquals(2, p.lowerBound(101));
    assertArrayEquals(new double[]{0,400}, p.window(1, 0.5), 0);
    assertArrayEquals(new double[]{300,400}, p.window(4, 1), 0);
    assertArrayEquals(new double[]{150,250}, p.window(4, 0.5), 0);
  }

  @Test(expected = IllegalArgumentException.class)
  public void routeElevationRejectsMissingAltitude()
  {
    new RouteElevation(new double[]{0, 0, 100, -32768});
  }

  @Test(expected = IllegalArgumentException.class)
  public void routeElevationRejectsDecreasingDistance()
  {
    new RouteElevation(new double[]{0, 1, 100, 2, 50, 3});
  }

  @Test public void mixedPlanPreservesOnlyUnchangedDirectedLegs()
  {
    var a = new app.organicmaps.sdk.routing.MixedRoutePlan.Waypoint(1, 60, 24);
    var b = new app.organicmaps.sdk.routing.MixedRoutePlan.Waypoint(2, 60.1, 24);
    var c = new app.organicmaps.sdk.routing.MixedRoutePlan.Waypoint(3, 60.2, 24);
    var d = new app.organicmaps.sdk.routing.MixedRoutePlan.Waypoint(4, 60.15, 24);
    var plan = app.organicmaps.sdk.routing.MixedRoutePlan.uniform(java.util.Arrays.asList(a,b,c),
        app.organicmaps.sdk.routing.MixedRoutePlan.Mode.PEDESTRIAN);
    assertTrue(plan.ready());
    assertFalse(plan.mixed());
    plan = plan.withMode(1, app.organicmaps.sdk.routing.MixedRoutePlan.Mode.RULER);
    assertTrue(plan.mixed());
    assertEquals(1, plan.revision);
    var edited = plan.withWaypoints(java.util.Arrays.asList(a,b,d,c));
    assertEquals(2, edited.revision);
    assertEquals(app.organicmaps.sdk.routing.MixedRoutePlan.Mode.PEDESTRIAN, edited.modes().get(0));
    assertNull(edited.modes().get(1));
    assertNull(edited.modes().get(2));
    assertFalse(edited.ready());
    var reversed = plan.withWaypoints(java.util.Arrays.asList(c,b,a));
    assertNull(reversed.modes().get(0));
    assertNull(reversed.modes().get(1));
    var changed = plan.withWaypoints(java.util.Arrays.asList(a,
        new app.organicmaps.sdk.routing.MixedRoutePlan.Waypoint(2, 60.11, 24),c));
    assertNull(changed.modes().get(0));
    assertNull(changed.modes().get(1));
    assertSame(plan, plan.withWaypoints(java.util.Arrays.asList(a,b,c)));
  }

  @Test(expected = IllegalArgumentException.class)
  public void mixedPlanRejectsDuplicateWaypointIds()
  {
    var a = new app.organicmaps.sdk.routing.MixedRoutePlan.Waypoint(1, 60, 24);
    app.organicmaps.sdk.routing.MixedRoutePlan.uniform(java.util.Arrays.asList(a,a),
        app.organicmaps.sdk.routing.MixedRoutePlan.Mode.RULER);
  }

  @Test public void mixedDraftKeepsUnchangedLegsAndRestoresState()
  {
    var draft = new app.organicmaps.sdk.routing.MixedRouteDraft();
    var walk = app.organicmaps.sdk.routing.MixedRoutePlan.Mode.PEDESTRIAN;
    var car = app.organicmaps.sdk.routing.MixedRoutePlan.Mode.VEHICLE;
    var first = draft.reconcile(new double[]{60,24,61,24,62,24}, walk);
    draft.assign(0, car);
    var inserted = draft.reconcile(new double[]{60,24,61,24,61.5,24,62,24}, walk);
    assertEquals(car, inserted.modes().get(0));
    assertNull(inserted.modes().get(1));
    assertNull(inserted.modes().get(2));
    assertFalse(inserted.ready());
    assertEquals(first.points().get(2).id, inserted.points().get(3).id);
    long removedId = inserted.points().get(2).id;
    var removed = draft.reconcile(new double[]{60,24,61,24,62,24}, walk);
    assertEquals(car, removed.modes().get(0));
    assertNull(removed.modes().get(1));
    var again = draft.reconcile(new double[]{60,24,61,24,61.5,24,62,24}, walk);
    assertTrue(again.points().get(2).id > removedId);
    var restored = new app.organicmaps.sdk.routing.MixedRouteDraft();
    restored.restore(7, 10, new long[]{1,2,3}, new double[]{60,24,61,24,62,24},
        new String[]{"VEHICLE",null});
    assertEquals(7, restored.plan().revision);
    assertEquals(car, restored.plan().modes().get(0));
    assertNull(restored.plan().modes().get(1));
    assertEquals(10, restored.nextId());
  }

  @Test public void mixedDraftRejectsDuplicateCoordinatesTransactionally()
  {
    var draft = new app.organicmaps.sdk.routing.MixedRouteDraft();
    var mode = app.organicmaps.sdk.routing.MixedRoutePlan.Mode.RULER;
    var original = draft.reconcile(new double[]{60,24,61,24}, mode);
    long next = draft.nextId();
    try
    {
      draft.reconcile(new double[]{60,180,60,-180}, mode);
      fail("Duplicate dateline coordinates accepted");
    }
    catch (IllegalArgumentException expected) {}
    assertSame(original, draft.plan());
    assertEquals(next, draft.nextId());
  }

  @Test public void standardPressureAltitude()
  {
    assertEquals(0, InstrumentMath.pressureAltitude(101325, 101325), 0.001);
    assertEquals(1000, InstrumentMath.pressureAltitude(89875, 101325), 1.0);
    assertTrue(InstrumentMath.pressureAltitude(103000, 101325) < 0);
    assertTrue(Double.isNaN(InstrumentMath.pressureAltitude(0, 101325)));
  }

  @Test public void calibrationInvertsPressureAltitude()
  {
    double reference = InstrumentMath.referencePressure(95000, 500);
    assertTrue(InstrumentMath.validReferencePressure(reference));
    assertEquals(500, InstrumentMath.pressureAltitude(95000, reference), 0.00001);
    assertEquals(101325, InstrumentMath.referencePressure(101325, 0), 0.00001);
    assertEquals(-100, InstrumentMath.pressureAltitude(102000,
        InstrumentMath.referencePressure(102000, -100)), 0.00001);
  }

  @Test public void rejectsInvalidCalibration()
  {
    assertTrue(Double.isNaN(InstrumentMath.referencePressure(0, 100)));
    assertTrue(Double.isNaN(InstrumentMath.referencePressure(100000, 12000)));
    assertTrue(Double.isNaN(InstrumentMath.referencePressure(100000, Double.NaN)));
    assertTrue(Double.isNaN(InstrumentMath.referencePressure(100000, 5000)));
    assertFalse(InstrumentMath.validReferencePressure(Double.POSITIVE_INFINITY));
    assertFalse(InstrumentMath.validReferencePressure(Double.NaN));
  }

  @Test public void targetDirectionAndAntimeridian()
  {
    TargetDirection east = TargetDirection.between(0, 0, 0, 1);
    assertEquals(90, east.bearingDeg, 0.00001);
    assertEquals(111319.490793, east.distanceM, 0.001);
    assertEquals(20, east.relativeHeading(70), 0.00001);
    assertEquals(350, east.relativeHeading(100), 0.00001);
    assertEquals(0, TargetDirection.between(0, 0, 1, 0).bearingDeg, 0.00001);
    assertEquals(90, TargetDirection.between(0, 179, 0, -179).bearingDeg, 0.00001);
    assertTrue(east.isDirectionUsable(10));
    assertFalse(east.isDirectionUsable(200000));
    assertFalse(east.isDirectionUsable(Double.NaN));
  }

  @Test public void ellipsoidalNearAntipodalTarget()
  {
    var direction = TargetDirection.between(-41.32,174.81,40.96,-5.50);
    assertEquals(19959679.267, direction.distanceM,0.01);
    assertEquals(161.067669986, direction.bearingDeg,0.000001);
    assertTrue(direction.isDirectionUsable(10));
  }

  @Test public void undefinedTargetDirection()
  {
    assertTrue(Double.isNaN(TargetDirection.between(60, 25, 60, 25).bearingDeg));
    assertTrue(Double.isNaN(TargetDirection.between(0, 0, 0, 180).bearingDeg));
    assertFalse(TargetDirection.between(0, 0, 0, 0).isDirectionUsable(0));
  }

  @Test(expected = IllegalArgumentException.class)
  public void invalidTargetCoordinates()
  {
    TargetDirection.between(91, 0, 0, 0);
  }

  @Test public void freshnessUsesMonotonicTime()
  {
    Measurement reading = new Measurement("phone", Measurement.Quantity.PRESSURE_PA,
        100000, Double.NaN, 1_000_000_000L, false);
    assertFalse(reading.isFresh(999_999_999L));
    assertTrue(reading.isFresh(31_000_000_000L));
    assertFalse(reading.isFresh(31_000_000_001L));
    assertTrue(Double.isNaN(reading.uncertainty));
  }

  @Test(expected = IllegalArgumentException.class)
  public void invalidHumidityIsNotClamped()
  {
    new Measurement("phone", Measurement.Quantity.HUMIDITY_PERCENT, 101, Double.NaN, 1, false);
  }
  @Test public void altitudeReferenceRequiresIndependentFreshFixes()
  {
    AltitudeReferenceFilter filter = new AltitudeReferenceFilter();
    long start = 1_000_000_000L;
    assertFalse(filter.offer(95000, start, 500, Double.NaN, start, start));
    assertFalse(filter.offer(95000, start, 500, 31, start, start));
    assertTrue(filter.offer(95000, start, 500, 5, start, start));
    assertFalse(filter.offer(95000, start, 500, 5, start, start));
    assertNull(filter.estimate(start));
    for (int i = 1; i < 5; i++)
    {
      long time = start + i * 10_000_000_000L;
      assertTrue(filter.offer(95000, time, i == 2 ? 600 : 500, 5, time, time));
    }
    AltitudeReferenceFilter.Estimate result = filter.estimate(start + 40_000_000_000L);
    assertNotNull(result);
    assertEquals(InstrumentMath.referencePressure(95000, 500), result.referencePa, 0.00001);
    assertFalse(result.provisional);
    assertNull(filter.estimate(start + 71_000_000_000L));
    filter.clear();
    assertNull(filter.estimate(start + 40_000_000_000L));
  }

  @Test public void altitudeReferenceAcceptsLowerQualityAsProvisional()
  {
    AltitudeReferenceFilter filter = new AltitudeReferenceFilter();
    for (int i = 0; i < 3; i++)
    {
      long time = 1_000_000_000L + i * 5_000_000_000L;
      assertTrue(filter.offer(95000, time, 500, 25, time, time));
    }
    AltitudeReferenceFilter.Estimate result = filter.estimate(11_000_000_000L);
    assertNotNull(result);
    assertTrue(result.provisional);
    assertEquals(25, result.medianInputAccuracyM, 0.00001);
  }

  @Test public void altitudeReferenceRejectsUnsynchronizedInputs()
  {
    AltitudeReferenceFilter filter = new AltitudeReferenceFilter();
    assertFalse(filter.offer(95000, 1_000_000_000L, 500, 5,
        7_000_000_000L, 7_000_000_000L));
    assertFalse(filter.offer(95000, 20_000_000_000L, 500, 5,
        20_000_000_000L, 41_000_000_000L));
  }

  @Test public void verticalSpeedUsesActualTimeAndRejectsStaleSamples()
  {
    VerticalSpeedEstimator estimator = new VerticalSpeedEstimator();
    long start = 1_000_000_000L;
    double[] times = {0, 0.4, 1.1, 2.2, 4};
    for (double t : times)
    {
      double height = 100 + 2 * t;
      double pressure = InstrumentMath.STANDARD_PRESSURE_PA /
          (InstrumentMath.referencePressure(100000, height) / 100000);
      estimator.offer(pressure, start + (long) (t * 1e9));
    }
    Measurement speed = estimator.latest(start + 4_000_000_000L);
    assertNotNull(speed);
    assertEquals(2, speed.value, 0.00001);
    assertNull(estimator.latest(start + 8_000_000_000L));
    estimator.offer(100000, start + 9_000_000_000L);
    assertNull(estimator.latest(start + 9_000_000_000L));
  }

  @Test public void verticalSpeedStationaryAndDescent()
  {
    VerticalSpeedEstimator estimator = new VerticalSpeedEstimator();
    for (int i = 0; i <= 4; i++) estimator.offer(100000, (i + 1) * 1_000_000_000L);
    assertEquals(0, estimator.latest(5_000_000_000L).value, 0.00001);
    estimator.clear();
    for (int i = 0; i <= 4; i++)
    {
      double pressure = InstrumentMath.STANDARD_PRESSURE_PA /
          (InstrumentMath.referencePressure(100000, 100 - i * 1.5) / 100000);
      estimator.offer(pressure, (i + 1) * 1_000_000_000L);
    }
    assertEquals(-1.5, estimator.latest(5_000_000_000L).value, 0.00001);
  }

  @Test public void automaticReferenceIsProvisionalHeldAndExpires()
  {
    AutomaticAltitudeReference ref = new AutomaticAltitudeReference();
    long start = 1_000_000_000L;
    for (int i = 0; i < 3; ++i)
    {
      long t = start + i * 5_000_000_000L;
      assertTrue(ref.offer(95000, t, 500, 25, t, t));
    }
    long last = start + 10_000_000_000L;
    assertEquals(AutomaticAltitudeReference.Quality.PROVISIONAL, ref.quality(last));
    assertEquals(500, InstrumentMath.pressureAltitude(95000, ref.referencePa(last)), 0.00001);
    assertEquals(AutomaticAltitudeReference.Quality.HELD, ref.quality(last + 31_000_000_000L));
    assertEquals(AutomaticAltitudeReference.Quality.UNAVAILABLE, ref.quality(last + 601_000_000_000L));
    assertTrue(Double.isNaN(ref.referencePa(last + 601_000_000_000L)));
    ref.clear();
    assertEquals(AutomaticAltitudeReference.Quality.UNAVAILABLE, ref.quality(last));
  }

  @Test public void automaticReferenceLimitsCorrectionRate()
  {
    AutomaticAltitudeReference ref = new AutomaticAltitudeReference();
    long start = 1_000_000_000L;
    for (int i = 0; i < 5; ++i)
    {
      long t = start + i * 5_000_000_000L;
      assertTrue(ref.offer(95000, t, 500, 5, t, t));
    }
    long before = start + 20_000_000_000L;
    double initial = ref.referencePa(before);
    assertEquals(AutomaticAltitudeReference.Quality.TRACKING, ref.quality(before));
    // Replace the window gradually with a consistent different altitude.
    for (int i = 5; i < 25; ++i)
    {
      long t = start + i * 5_000_000_000L;
      double old = ref.referencePa(t);
      assertTrue(ref.offer(95000, t, 530, 5, t, t));
      assertTrue(Math.abs(ref.referencePa(t) - old) <= 25.00001);
    }
    assertTrue(ref.referencePa(start + 120_000_000_000L) > initial);
  }

  private static String nmea(String payload)
  {
    int checksum = 0;
    for (int i = 0; i < payload.length(); ++i) checksum ^= payload.charAt(i);
    return "$" + payload + "*" + String.format(java.util.Locale.US, "%02X", checksum);
  }

  @Test public void gsaDopChecksChecksumAndFix()
  {
    String payload = "GNGSA,A,3,01,02,03,04,05,06,07,08,09,10,11,12,1.8,1.0,1.5,1";
    app.organicmaps.sdk.location.NmeaDop dop = app.organicmaps.sdk.location.NmeaDop.parse(nmea(payload));
    assertNotNull(dop);
    assertEquals(1.8, dop.pdop, 0.00001);
    assertEquals(1.0, dop.hdop, 0.00001);
    assertEquals(1.5, dop.vdop, 0.00001);
    assertNull(app.organicmaps.sdk.location.NmeaDop.parse(nmea(payload.replace(",A,3,", ",A,1,"))));
    assertNull(app.organicmaps.sdk.location.NmeaDop.parse(nmea(payload).replace("1.8", "1.9")));
    assertNull(app.organicmaps.sdk.location.NmeaDop.parse("$GNGSA"));
  }

}
