// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class RouteTerrainDownloadTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static final TerrainDownload.Provider P=TerrainDownload.Provider.GLO90;
  private static final TerrainTileKey KEY=new TerrainTileKey(85,30);
  private static TerrainGeometry.Point p(double lat,double lon)
  { return new TerrainGeometry.Point(lat,lon); }
  private static Set<TerrainTileKey> owners(double lat,double lon)
  { return CopernicusTerrainSource.croppedOwners(P.product(),p(lat,lon)); }

  @Test public void exactOwnersRespectNorthWestAndPositiveWeights()
  {
    assertEquals(Set.of(KEY),owners(85.5,30.5));
    assertEquals(Set.of(new TerrainTileKey(84,30)),owners(85,30));
    assertEquals(Set.of(new TerrainTileKey(85,31)),owners(85.5,31));
    assertEquals(Set.of(KEY,new TerrainTileKey(85,31)),owners(85.5,30.999));
    assertEquals(Set.of(KEY,new TerrainTileKey(84,30)),owners(85.0001,30.5));
    assertEquals(Set.of(KEY,new TerrainTileKey(84,30),new TerrainTileKey(85,31),new TerrainTileKey(84,31)),
        owners(85.0001,30.999));
    // Exact last owned column does not require the east tile.
    assertEquals(Set.of(KEY),owners(85.5,31-1.0/120));
  }

  @Test public void longitudeWidthOfSouthernRowAndDateLineAreRespected()
  {
    // At 85 degrees the southern band is twice as wide in samples.
    // 0.006 degrees from east boundary: north requires east, south does not.
    assertEquals(Set.of(KEY,new TerrainTileKey(85,31),new TerrainTileKey(84,30)),
        owners(85.0001,30.994));
    assertEquals(Set.of(new TerrainTileKey(85,179),new TerrainTileKey(85,-180)),owners(85.5,179.999));
    assertEquals(Set.of(new TerrainTileKey(85,-180)),owners(85.5,180));
    assertEquals(Set.of(new TerrainTileKey(89,0)),owners(90,180));
    assertTrue(owners(-90,20).isEmpty());
  }

  @Test public void localPlanUsesOnlySampleOwnersAndNeverSelectsOrCreates()
      throws IOException
  {
    var catalog=TerrainCatalog.production(folder.newFolder());
    var review=RouteTerrainDownload.prepare(catalog,null,P,List.of(p(85.5,30.1),p(85.5,30.2)),()->false);
    assertEquals(List.of(KEY),review.coverage().primary());
    assertTrue(review.coverage().halo().isEmpty());
    assertEquals(TerrainCoverage.Purpose.INTERIOR,review.purpose());
    assertEquals(P.recordBytes(KEY),review.coverage().missingRecordBytes());
    assertTrue(catalog.list().isEmpty());
    assertNull(catalog.selectedId());
  }

  @Test public void routeCrossesDateLineWithoutRequestingUnrelatedRegions() throws IOException
  {
    var catalog=TerrainCatalog.production(folder.newFolder());
    var review=RouteTerrainDownload.prepare(catalog,null,P,List.of(p(85.5,179.98),p(85.5,-179.98)),()->false);
    assertEquals(Set.of(new TerrainTileKey(85,179),new TerrainTileKey(85,-180)),
        Set.copyOf(review.coverage().primary()));
  }

  @Test public void geometryPlanMatchesProfileSamplesAndLimits() throws IOException
  {
    var vertices=List.of(p(0,0),p(0,0),p(0,.002),p(.001,.002));
    var positions=TerrainProfile.sampleGeometry(vertices,90,20000,()->false);
    var result=TerrainProfile.calculate(new TerrainSurface()
    {
      public Info info(){return new Info("fixture","1",TerrainGrid.Datum.EGM2008,"fixture",1.0/1200,1.0/1200);}
      public Reading elevation(TerrainGeometry.Point p){return new Reading(Status.AVAILABLE,0);}
    },vertices,90,20000,()->false);
    assertEquals(positions.size(),result.samples().size());
    for(int i=0;i<positions.size();i++)
    {
      assertEquals(positions.get(i).point(),result.samples().get(i).point());
      assertEquals(positions.get(i).distanceMeters(),result.samples().get(i).distanceMeters(),0);
    }
    assertThrows(IllegalArgumentException.class,()->TerrainProfile.sampleGeometry(vertices,90,2,()->false));
    assertThrows(InterruptedIOException.class,()->TerrainProfile.sampleGeometry(vertices,90,20000,()->true));
  }

  @Test public void selectedSourceIsStrictAndReviewRevalidated() throws IOException
  {
    var catalog=TerrainCatalog.production(folder.newFolder());
    var points=List.of(p(85.5,30.1),p(85.5,30.2));
    assertThrows(IOException.class,()->RouteTerrainDownload.prepare(catalog,"manual",P,points,()->false));
    assertThrows(IOException.class,()->RouteTerrainDownload.prepare(catalog,P.id(),P,points,()->false));
    catalog.createCopernicus(P.id(),P.description(64L*1024*1024));
    assertThrows(IOException.class,()->RouteTerrainDownload.prepare(catalog,P.id(),TerrainDownload.Provider.GLO30,points,()->false));
    var review=RouteTerrainDownload.prepare(catalog,P.id(),P,points,()->false);
    assertTrue(review.existing());assertEquals(1,review.missingCount());
    assertEquals(64L*1024*1024,review.budget());
    var fixture=CopernicusCompressedTest.writeFixture(folder.newFile(),KEY,true,true,true,ByteOrder.LITTLE_ENDIAN,false,0);
    catalog.importCopernicus(P.id(),KEY,fixture);
    assertThrows(IOException.class,()->TerrainDownload.download(catalog,review,folder.newFolder(),url->{
      fail("Unexpected network");return null;
    },(a,b,c)->{},()->false));
    assertEquals(0,RouteTerrainDownload.prepare(catalog,P.id(),P,points,()->false).missingCount());
  }

  @Test public void downloaderRequestsOnlyReviewedRouteTileAndNoAutomaticSelection() throws IOException
  {
    // Pure JVM unit test; production native route acquisition is exercised
    // by NativeTerrainBridgeTest on a host JNI library and Android ART.
    var catalog=new TerrainCatalog(folder.newFolder());
    var review=RouteTerrainDownload.prepare(catalog,null,P,List.of(p(85.5,30.1),p(85.5,30.2)),()->false);
    var fixture=CopernicusCompressedTest.writeFixture(folder.newFile(),KEY,true,true,true,ByteOrder.LITTLE_ENDIAN,false,0);
    var requests=new ArrayList<String>();
    var result=TerrainDownload.download(catalog,review,folder.newFolder(),url->{
      requests.add(url.toString());
      if(url.toString().equals(P.index().toString())) return new ByteArrayInputStream((P.name(KEY)+"\n"+
          P.name(new TerrainTileKey(85,31))+"\n").getBytes(StandardCharsets.US_ASCII));
      if(url.toString().equals(P.tile(KEY).toString())) return new FileInputStream(fixture);
      throw new IOException("Unexpected tile");
    },(a,b,c)->{},()->false);
    assertEquals(List.of(P.index().toString(),P.tile(KEY).toString()),requests);
    assertEquals(1,result.imported());assertTrue(result.unavailable().isEmpty());
    assertNull(catalog.selectedId());
  }
}
