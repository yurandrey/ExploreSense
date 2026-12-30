// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class RouteTerrainCorridorTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static TerrainGeometry.Point p(double lat,double lon)
  { return new TerrainGeometry.Point(lat,lon); }
  private static Set<TerrainTileKey> tiles(double radius,TerrainGeometry.Point... points) throws IOException
  { return RouteTerrainCorridor.tiles(List.of(points),radius,()->false); }

  @Test public void straightLongSegmentIncludesInteriorAndEndCaps() throws IOException
  {
    var keys=tiles(12000,p(.1,.1),p(.1,3.9));
    for(int w=0;w<=3;w++) assertTrue(keys.contains(new TerrainTileKey(0,w)));
    assertTrue(keys.contains(new TerrainTileKey(0,-1)));
    assertTrue(keys.contains(new TerrainTileKey(0,4)));
    assertFalse(keys.contains(new TerrainTileKey(3,2)));
  }

  @Test public void bentRouteDoesNotFillWholeBoundingRectangle() throws IOException
  {
    var keys=tiles(10000,p(.5,.5),p(.5,4.5),p(4.5,4.5));
    assertTrue(keys.contains(new TerrainTileKey(0,2)));
    assertTrue(keys.contains(new TerrainTileKey(2,4)));
    assertFalse(keys.contains(new TerrainTileKey(2,2)));
  }

  @Test public void continuousCoverageForIndependentDensePointsAndBearings() throws IOException
  {
    var from=p(59.9,179.7);var to=p(60.3,-179.6);
    double radius=30000;
    var keys=tiles(radius,from,to);
    var arc=new TerrainGeometry.Arc(from,to);
    for(int i=0;i<=100;i++)
    {
      var center=arc.at(i/100.0);
      for(int b=0;b<360;b+=10)
      {
        var target=TerrainGeometry.destination(center,b,radius);
        assertTrue(keys.contains(TerrainTileKey.at(target.latitude(),target.longitude())));
      }
    }
    assertFalse(keys.stream().anyMatch(k->Math.abs(k.west())<170));
    assertEquals(keys,tiles(radius,to,from));
  }

  @Test public void capIntersectionUsesClosedRectangleNotCenter() 
  {
    var key=new TerrainTileKey(0,0);
    assertTrue(RouteTerrainCorridor.intersects(p(.5,-.001),1000/TerrainGeometry.EARTH_RADIUS_METERS,key));
    assertFalse(RouteTerrainCorridor.intersects(p(.5,-.1),1000/TerrainGeometry.EARTH_RADIUS_METERS,key));
    assertTrue(RouteTerrainCorridor.intersects(p(1,1),0,key));
    assertTrue(RouteTerrainCorridor.intersects(p(.5,179.999),1000/TerrainGeometry.EARTH_RADIUS_METERS,
        new TerrainTileKey(0,-180)));
  }

  @Test public void nearPoleCoverageIncludesAllLongitudesIfCapReachesPole() throws IOException
  {
    var keys=tiles(15000,p(89.95,10),p(89.96,20));
    for(int w=-180;w<180;w++) assertTrue(keys.contains(new TerrainTileKey(89,w)));
  }

  @Test public void radiusAndCancellationLimitsNeverReturnTruncatedCoverage() throws IOException
  {
    assertThrows(IllegalArgumentException.class,()->tiles(0,p(1,1),p(2,2)));
    assertThrows(IllegalArgumentException.class,()->tiles(Double.NaN,p(1,1),p(2,2)));
    assertThrows(IllegalArgumentException.class,()->tiles(500001,p(1,1),p(2,2)));
    assertThrows(IllegalArgumentException.class,()->tiles(1000,p(1,1),p(1,1)));
    assertThrows(InterruptedIOException.class,()->RouteTerrainCorridor.tiles(
        List.of(p(1,1),p(2,2)),1000,()->true));
    assertThrows(IOException.class,()->tiles(500000,p(89.9,0),p(89.9,1)));
  }

  @Test public void corridorUsesInterpolationHaloAndRetainsSelectedSource() throws IOException
  {
    var catalog=TerrainCatalog.production(folder.newFolder());
    var provider=TerrainDownload.Provider.GLO90;
    var points=List.of(p(85.5,30.2),p(85.5,30.3));
    var plan=RouteTerrainDownload.prepare(catalog,null,provider,points,1000,()->false);
    assertEquals(TerrainCoverage.Purpose.INTERPOLATION,plan.purpose());
    assertEquals(List.of(new TerrainTileKey(85,30)),plan.coverage().primary());
    assertEquals(Set.of(new TerrainTileKey(85,31),new TerrainTileKey(84,30),new TerrainTileKey(84,31)),
        Set.copyOf(plan.coverage().halo()));
    assertEquals(4,plan.missingCount());
    assertTrue(catalog.list().isEmpty());
    assertThrows(IOException.class,()->RouteTerrainDownload.prepare(catalog,"manual",provider,points,1000,()->false));
    assertThrows(IOException.class,()->RouteTerrainDownload.prepare(catalog,provider.id(),provider,points,1000,()->false));
    var profile=RouteTerrainDownload.prepare(catalog,null,provider,points,()->false);
    assertEquals(1,profile.missingCount());
    assertNotEquals(profile,plan);
  }

  @Test public void independentPointOwnersAreIncludedInCorridorReview() throws IOException
  {
    var catalog=TerrainCatalog.production(folder.newFolder());
    var provider=TerrainDownload.Provider.GLO90;
    var from=p(84.95,179.8);var to=p(85.12,-179.7);
    double radius=10000;
    var plan=RouteTerrainDownload.prepare(catalog,null,provider,List.of(from,to),radius,()->false);
    var required=new java.util.HashSet<>(plan.coverage().primary());
    required.addAll(plan.coverage().halo());
    var arc=new TerrainGeometry.Arc(from,to);
    for(int i=0;i<=50;i++)
      for(int bearing=0;bearing<360;bearing+=15)
      {
        var target=TerrainGeometry.destination(arc.at(i/50.0),bearing,radius);
        assertTrue(required.containsAll(CopernicusTerrainSource.croppedOwners(provider.product(),target)));
      }
    var larger=RouteTerrainCorridor.tiles(List.of(from,to),radius*2,()->false);
    assertTrue(larger.containsAll(plan.coverage().primary()));
  }

  @Test public void corridorReviewSkipsInstalledAndRejectsChangedCoverage() throws IOException
  {
    var catalog=TerrainCatalog.production(folder.newFolder());
    var provider=TerrainDownload.Provider.GLO90;
    var points=List.of(p(85.5,30.2),p(85.5,30.3));
    var review=RouteTerrainDownload.prepare(catalog,null,provider,points,1000,()->false);
    var key=new TerrainTileKey(85,30);
    var fixture=CopernicusCompressedTest.writeFixture(folder.newFile(),key,true,true,true,
        java.nio.ByteOrder.LITTLE_ENDIAN,false,0);
    catalog.createCopernicus(provider.id(),provider.description(TerrainDownload.DEFAULT_BUDGET));
    catalog.importCopernicus(provider.id(),key,fixture);
    assertThrows(IOException.class,()->TerrainDownload.download(catalog,review,folder.newFolder(),url->{
      fail("Unexpected network");return null;
    },(a,b,c)->{},()->false));
    var next=RouteTerrainDownload.prepare(catalog,provider.id(),provider,points,1000,()->false);
    assertTrue(next.coverage().missingPrimary().isEmpty());
    assertEquals(3,next.missingCount());
    assertEquals(3,next.coverage().missingHalo().size());
  }

  @Test public void corridorIsIndependentOfProfileSampleLimit() throws IOException
  {
    var catalog=TerrainCatalog.production(folder.newFolder());
    var points=List.of(p(.5,.5),p(.5,8.5));
    var provider=TerrainDownload.Provider.GLO30;
    assertThrows(IllegalArgumentException.class,()->RouteTerrainDownload.prepare(catalog,null,provider,points,()->false));
    assertTrue(RouteTerrainDownload.prepare(catalog,null,provider,points,1000,()->false).missingCount()>0);
  }
}
