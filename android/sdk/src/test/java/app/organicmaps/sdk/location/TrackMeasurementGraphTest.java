package app.organicmaps.sdk.location;

import org.junit.Test;
import static org.junit.Assert.*;

public class TrackMeasurementGraphTest
{
  @Test public void gapAndSegmentAndSourceSplit()
  {
    var g = new TrackMeasurementGraph(TrackMeasurements.Field.LIGHT, new double[]{
        0,0,1000,0,0,0,0,1,0,
        0,1,2000,10,0,0.00009,20,1,0,
        0,3,4000,30,0,0.00027,15,1,0,
        1,0,9000,30,1,1,18,1,0,
        1,1,10000,40,1,1.00009,19,2,0});
    assertEquals(4,g.runs.size());
    assertEquals(2,g.runs.get(0).size());
    assertEquals(0,g.minimum,0);
    assertEquals(20,g.maximum,0);
    assertEquals(8,g.seconds(g.runs.get(2).get(0)),0);
    assertNull(g.nearest(20,0,0.00018));
    assertSame(g.runs.get(1).get(0),g.nearest(30,0,0.00027));
    assertSame(g.runs.get(2).get(0),g.nearest(30,1,1));
    assertSame(g.runs.get(0).get(1),g.nearest(9,0,0.00008));
  }

  @Test public void headingWrapAndStationaryTime()
  {
    var g = new TrackMeasurementGraph(TrackMeasurements.Field.TRUE_HEADING,new double[]{
        0,0,1000,0,0,0,359,1,1,
        0,1,2000,0,0,0,1,1,1,
        0,2,3000,0,0,0,5,1,1});
    assertEquals(2,g.runs.size());
    assertEquals(1,g.seconds(g.runs.get(1).get(0)),0);
    assertEquals(2,g.seconds(g.runs.get(1).get(1)),0);
  }

  @Test public void unmatchedSegmentBoundaryDoesNotSelectEarlierRun()
  {
    var g = new TrackMeasurementGraph(TrackMeasurements.Field.LIGHT,new double[]{
        0,0,1000,0,0,0,1,1,0,
        0,1,2000,10,0,0.00009,2,1,0,
        1,1,9000,20,1,1.00009,3,1,0});
    assertNull(g.nearest(10,1,1));
    assertSame(g.runs.get(0).get(1),g.nearest(10,0,0.00009));
  }

  @Test public void geometryWithNoTimeAndMissingAltitude()
  {
    var g = TrackMeasurementGraph.originalElevation(new double[]{
        0,0,0,0,0,0,0,0,0,
        0,2,0,20,0,0.00018,-4,0,0,
        1,0,0,20,1,1,8,0,0,
        1,1,0,30,1,1.00009,10,0,0});
    assertTrue(g.geometry);
    assertNull(g.field);
    assertEquals(3,g.runs.size());
    assertEquals(-4,g.minimum,0);
    assertEquals(10,g.maximum,0);
    assertEquals(20,g.x(g.runs.get(2).get(0)),0);
    assertNull(g.nearest(10,0,0.00009));
    assertSame(g.runs.get(2).get(0),g.nearest(20,1,1));
  }

  @Test public void originalGeometryRetainsExplicitDatumAndKnownIntervalStatistics()
  {
    var raw=new double[]{
        0,0,0,0,0,0,100,0,0,
        0,1,0,10,0,.00009,110,0,0,
        0,3,0,30,0,.00027,130,0,0};
    var g=TrackMeasurementGraph.originalElevation(raw,
        TrackMeasurementGraph.DATUM_WGS84_ELLIPSOID);
    assertEquals(TrackMeasurementGraph.DATUM_WGS84_ELLIPSOID,g.heightDatum);
    assertEquals(2,g.runs.size());
    var stats=g.heightStatistics();
    assertEquals(1,stats.knownIntervals());
    assertEquals(10,stats.ascentMeters(),0);
    assertEquals(0,stats.descentMeters(),0);
    assertEquals(100,g.minimum,0);
    assertEquals(130,g.maximum,0);
    assertThrows(IllegalArgumentException.class,()->TrackMeasurementGraph.originalElevation(raw,4));
  }

  @Test public void separateAltitudeDatumAndDistanceAxis()
  {
    var g = TrackMeasurementGraph.altitudeProfile(TrackMeasurements.Field.AUTO_ALTITUDE,new double[]{
        0,0,1000,0,0,0,5,1,1,
        0,1,2000,10,0,0.00009,7,1,1,
        1,0,4000,10,1,1,11,1,1,
        1,1,5000,20,1,1.00009,12,1,1});
    assertTrue(g.distanceAxis);
    assertFalse(g.geometry);
    assertEquals(20,g.x(g.runs.get(1).get(1)),0);
    assertNull(g.atUnambiguousDistance(10));
    assertSame(g.runs.get(0).get(1),g.atUnambiguousDistance(8));
    assertNull(g.atUnambiguousDistance(30));
    try { TrackMeasurementGraph.altitudeProfile(TrackMeasurements.Field.LIGHT,new double[0]); fail(); }
    catch (IllegalArgumentException expected) {}
  }

  @Test public void preferredAltitudeUsesContinuousGnssThenIndependentBarometer()
  {
    var gnss=TrackMeasurements.Field.GNSS_EGM2008_ALTITUDE;
    var baro=TrackMeasurements.Field.BAROMETER_EGM2008_ALTITUDE;
    double[] summary=new double[TrackMeasurements.Field.values().length*7];
    summary[(gnss.id-1)*7]=3;
    summary[(baro.id-1)*7]=3;
    double[] brokenGnss={
        0,0,1000,0,0,0,-10,2,1,
        0,2,3000,20,0,.00018,10,2,1,
        1,0,4000,20,1,1,15,2,1};
    double[] continuousBaro={
        0,0,1000,0,0,0,100,1,1,
        0,1,2000,10,0,.00009,110,1,1};
    var selected=TrackMeasurementGraph.preferredAltitude(summary,id->
        id==gnss.id?brokenGnss:continuousBaro);
    assertNotNull(selected);
    assertSame(baro,selected.field);
    double[] continuousGnss={
        0,0,1000,0,0,0,-10,2,1,
        0,1,2000,10,0,.00009,0,2,1};
    selected=TrackMeasurementGraph.preferredAltitude(summary,id->
        id==gnss.id?continuousGnss:continuousBaro);
    assertSame(gnss,selected.field);
    summary[(gnss.id-1)*7]=1;
    selected=TrackMeasurementGraph.preferredAltitude(summary,id->
        id==gnss.id?continuousGnss:continuousBaro);
    assertSame(baro,selected.field);
    summary[(baro.id-1)*7]=0;
    assertNull(TrackMeasurementGraph.preferredAltitude(summary,id->continuousGnss));
  }

  @Test public void normalizedAltitudeStatsOnlyUseKnownIntervals()
  {
    var g=TrackMeasurementGraph.altitudeProfile(TrackMeasurements.Field.GNSS_EGM2008_ALTITUDE,new double[]{
        0,0,1000,0,0,0,-10,2,1,
        0,1,2000,10,0,.001,0,2,1,
        0,3,4000,30,0,.003,100,2,1,
        0,4,5000,40,0,.004,90,2,1,
        1,0,9000,40,1,1,1000,2,1});
    var stats=g.heightStatistics();
    assertEquals(2,stats.knownIntervals());
    assertEquals(20,stats.knownDistanceMeters(),0);
    assertEquals(10,stats.ascentMeters(),0);
    assertEquals(10,stats.descentMeters(),0);
    assertEquals(-10,g.minimum,0);
    assertEquals(1000,g.maximum,0);
    var single=TrackMeasurementGraph.altitudeProfile(TrackMeasurements.Field.BAROMETER_EGM2008_ALTITUDE,
        new double[]{0,0,1000,0,0,0,0,1,1});
    assertTrue(Double.isNaN(single.heightStatistics().ascentMeters()));
    assertTrue(Double.isNaN(single.heightStatistics().descentMeters()));
  }

  @Test public void normalizedGraphCannotClaimOtherProviderOrRawValue()
  {
    var gnss=TrackMeasurements.Field.GNSS_EGM2008_ALTITUDE;
    var baro=TrackMeasurements.Field.BAROMETER_EGM2008_ALTITUDE;
    assertThrows(IllegalArgumentException.class,()->TrackMeasurementGraph.altitudeProfile(gnss,
        new double[]{0,0,1000,0,0,0,1,4,1}));
    assertThrows(IllegalArgumentException.class,()->TrackMeasurementGraph.altitudeProfile(gnss,
        new double[]{0,0,1000,0,0,0,1,2,0}));
    assertThrows(IllegalArgumentException.class,()->TrackMeasurementGraph.altitudeProfile(baro,
        new double[]{0,0,1000,0,0,0,1,2,1}));
    assertThrows(IllegalArgumentException.class,()->TrackMeasurementGraph.altitudeProfile(baro,
        new double[]{0,0,1000,0,0,0,-501,1,1}));
  }

  @Test public void invalidGraphRejected()
  {
    for (double[] d : new double[][]{ {}, {1}, {0,0,1000,0,0,0,Double.NaN,1,0},
        {0,0,1000,0,0,0,1,1,0,0,1,1000,0,0,0,1,1,0},
        {0,0,1000,0,0,0,1,1,0,0,0,2000,0,0,0,1,1,0}})
    {
      try { new TrackMeasurementGraph(TrackMeasurements.Field.LIGHT,d); fail(); }
      catch (IllegalArgumentException expected) {}
    }
  }
}
