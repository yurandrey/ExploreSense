// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import app.organicmaps.sdk.measurements.Astronomy;
import java.util.List;
import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;

public final class SolarEventDirectionsTest
{
  private static final long START=1710892800000L,END=START+86400000L;
  private static final TerrainGeometry.Point POINT=new TerrainGeometry.Point(0,0);
  private static Astronomy.DayEvents day(TerrainGeometry.Point p,long start)
  { return Astronomy.events(Astronomy.Body.SUN,p.latitude(),p.longitude(),start,
      start+86400000L,Astronomy.SUN_HORIZON); }

  @Test public void equinoxBearingsUseEventTimeAndTrueNorth()
  {
    var solar=day(POINT,START);
    var result=SolarEventDirections.ordinary(POINT,solar);
    assertTrue(result.complete());assertTrue(result.hasRise());assertTrue(result.hasSet());
    assertEquals(2,result.events().size());
    var rise=result.events().get(0);var set=result.events().get(1);
    assertTrue(rise.rising());assertFalse(set.rising());
    assertEquals(solar.rises.get(0).longValue(),rise.utcMs());
    assertEquals(solar.sets.get(0).longValue(),set.utcMs());
    assertEquals(90,rise.azimuthDegrees(),2);
    assertEquals(270,set.azimuthDegrees(),2);
    for(var e:result.events())
      assertEquals(Astronomy.position(Astronomy.Body.SUN,0,0,e.utcMs()).azimuthDeg,e.azimuthDegrees(),0);
  }

  @Test public void polarDayAndNightHaveNoInventedArrows()
  {
    var p=new TerrainGeometry.Point(85,0);
    for(long start:new long[]{1718928000000L,1734739200000L})
    {
      var result=SolarEventDirections.ordinary(p,day(p,start));
      assertTrue(result.complete());
      assertFalse(result.hasRise());assertFalse(result.hasSet());
      assertTrue(result.events().isEmpty());
    }
  }

  @Test public void multipleEventsRetainOrderAndPartialStatus()
  {
    var result=SolarEventDirections.from(POINT,List.of(START+1000,START+3000),
        List.of(START+2000,START+4000),false);
    assertFalse(result.complete());assertEquals(4,result.events().size());
    for(int i=0;i<4;i++)
    {
      assertEquals(START+(i+1)*1000,result.events().get(i).utcMs());
      assertEquals(i%2==0,result.events().get(i).rising());
    }
    assertThrows(UnsupportedOperationException.class,()->result.events().clear());
    var partial=SolarEventDirections.from(POINT,List.of(),List.of(START+1000),false);
    assertFalse(partial.hasRise());assertTrue(partial.hasSet());assertFalse(partial.complete());
  }

  @Test public void liveSunUsesRealInstantWithoutNeedingRiseOrSet()
  {
    var noon=SolarEventDirections.ordinaryCurrent(POINT,START+12*3600000L);
    var midnight=SolarEventDirections.ordinaryCurrent(POINT,START);
    assertEquals(TerrainSunEvents.State.ABOVE,noon.visibility());
    assertEquals(TerrainSunEvents.State.BELOW,midnight.visibility());
    assertEquals(Astronomy.position(Astronomy.Body.SUN,0,0,START).azimuthDeg,midnight.azimuthDegrees(),0);
    var polar=new TerrainGeometry.Point(85,0);
    assertEquals(TerrainSunEvents.State.ABOVE,
        SolarEventDirections.ordinaryCurrent(polar,1718928000000L).visibility());
    assertEquals(TerrainSunEvents.State.BELOW,
        SolarEventDirections.ordinaryCurrent(polar,1734739200000L).visibility());
  }

  @Test public void liveTerrainVisibilityUsesSkylineAndPreservesUnknown() throws IOException
  {
    var surface=new TerrainSurface()
    {
      public Info info() { return new Info("fixture","1",TerrainGrid.Datum.EGM2008,"fixture",.01,.01); }
      public Reading elevation(TerrainGeometry.Point p) { return new Reading(Status.AVAILABLE,100); }
    };
    var settings=new TerrainViewshed.Settings(1000,36,10,1);
    var horizon=TerrainHorizon.calculate(surface,POINT,30,settings,()->false);
    long instant=START+12*3600000L;
    assertEquals(TerrainSunEvents.at(horizon,instant),
        SolarEventDirections.terrainCurrent(horizon,instant).visibility());
    var missing=new TerrainSurface()
    {
      public Info info() { return surface.info(); }
      public Reading elevation(TerrainGeometry.Point p) { return new Reading(Status.NO_TILE,Double.NaN); }
    };
    var unknown=TerrainHorizon.calculate(missing,POINT,1.5,settings,()->false);
    assertEquals(TerrainSunEvents.State.UNKNOWN,SolarEventDirections.terrainCurrent(unknown,instant).visibility());
    assertEquals(SolarEventDirections.ordinaryCurrent(POINT,instant).azimuthDegrees(),
        SolarEventDirections.terrainCurrent(unknown,instant).azimuthDegrees(),0);
  }

  @Test public void terrainCanHideSunDuringOrdinaryDaylight() throws IOException
  {
    var ridge=new TerrainSurface()
    {
      public Info info() { return new Info("fixture","1",TerrainGrid.Datum.EGM2008,"fixture",.01,.01); }
      public Reading elevation(TerrainGeometry.Point p)
      { return new Reading(Status.AVAILABLE,p.equals(POINT)?0:100); }
    };
    var horizon=TerrainHorizon.calculate(ridge,POINT,1.5,
        new TerrainViewshed.Settings(1000,36,10,1),()->false);
    long morning=START+7*3600000L;
    assertEquals(TerrainSunEvents.State.ABOVE,SolarEventDirections.ordinaryCurrent(POINT,morning).visibility());
    assertEquals(TerrainSunEvents.State.BELOW,SolarEventDirections.terrainCurrent(horizon,morning).visibility());
  }

  @Test public void allDirectionsShareHeadingFrameAndNorthUpFallback()
  {
    assertEquals(0,SolarEventDirections.screenBearing(90,90),0);
    assertEquals(270,SolarEventDirections.screenBearing(0,90),0);
    assertEquals(2,SolarEventDirections.screenBearing(1,359),0);
    assertEquals(358,SolarEventDirections.screenBearing(359,1),0);
    assertEquals(120,SolarEventDirections.screenBearing(120,Double.NaN),0);
    assertTrue(Double.isNaN(SolarEventDirections.screenBearing(Double.NaN,90)));
  }

  @Test public void terrainUsesItsOwnCrossingsAndNoDirectionForMissingData() throws IOException
  {
    var surface=new TerrainSurface()
    {
      public Info info() { return new Info("fixture","1",TerrainGrid.Datum.EGM2008,"fixture",.01,.01); }
      public Reading elevation(TerrainGeometry.Point p) { return new Reading(Status.AVAILABLE,100); }
    };
    var settings=new TerrainViewshed.Settings(1000,36,10,1);
    var horizon=TerrainHorizon.calculate(surface,POINT,30,settings,()->false);
    var solar=TerrainSunEvents.calculate(horizon,START,END,()->false);
    var result=SolarEventDirections.terrain(solar);
    assertTrue(result.complete());assertTrue(result.hasRise());assertTrue(result.hasSet());
    assertEquals(solar.rises().get(0).longValue(),result.events().get(0).utcMs());
    assertNotEquals(day(POINT,START).rises.get(0).longValue(),result.events().get(0).utcMs());
    var missing=new TerrainSurface()
    {
      public Info info() { return surface.info(); }
      public Reading elevation(TerrainGeometry.Point p) { return new Reading(Status.NO_TILE,Double.NaN); }
    };
    var unknown=SolarEventDirections.terrain(TerrainSunEvents.calculate(
        TerrainHorizon.calculate(missing,POINT,1.5,settings,()->false),START,END,()->false));
    assertFalse(unknown.complete());assertTrue(unknown.events().isEmpty());
  }
}
