package app.organicmaps.terrain;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class TerrainDownloadTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static final TerrainDownload.Provider P=TerrainDownload.Provider.GLO90;
  private static final TerrainTileKey KEY=new TerrainTileKey(85,30);
  private static final TerrainRegion REGION=new TerrainRegion(85.1,30.1,85.9,30.9);
  private static final long BUDGET=64L*1024*1024;

  private ByteArrayInputStream index(String text)
  { return new ByteArrayInputStream(text.getBytes(StandardCharsets.US_ASCII)); }

  private File tile(TerrainTileKey key) throws IOException
  {
    return CopernicusCompressedTest.writeFixture(folder.newFile(),key,true,true,true,
        ByteOrder.LITTLE_ENDIAN,false,0);
  }

  @Test public void providerNamesAndHostsAreCanonical() throws IOException
  {
    var p=TerrainDownload.Provider.GLO30;
    assertEquals("Copernicus_DSM_COG_10_S03_00_W060_00_DEM",
        p.name(new TerrainTileKey(-3,-60)));
    String name="Copernicus_DSM_COG_30_N85_00_E030_00_DEM";
    assertEquals("https://copernicus-dem-90m.s3.amazonaws.com/"+name+"/"+name+".tif",
        P.tile(KEY).toString());
    assertEquals("https://copernicus-dem-90m.s3.amazonaws.com/tileList.txt",P.index().toString());
    assertEquals(TerrainGrid.Datum.EGM2008,new TerrainSurface.Info("fixture","1",
        TerrainGrid.Datum.EGM2008,"fixture",1,1).datum());
  }

  @Test public void reviewDoesNotCreateDatasetAndBatchImportsOnlyListedMissingFiles() throws IOException
  {
    var catalog=new TerrainCatalog(folder.newFolder());
    File scratch=folder.newFolder(),input=tile(KEY);
    var review=TerrainDownload.prepare(catalog,P,REGION,BUDGET);
    assertTrue(catalog.list().isEmpty());
    assertEquals(9,review.missingCount());
    assertTrue(review.allowed());
    List<String> requests=new ArrayList<>();
    List<Integer> progress=new ArrayList<>();
    var result=TerrainDownload.download(catalog,review,scratch,url->{
      requests.add(url.toString());
      if(url.equals(P.index())) return index(P.name(KEY)+"\n");
      if(url.toString().equals(P.tile(KEY).toString())) return new FileInputStream(input);
      throw new IOException("Unexpected tile");
    },(done,total,key)->{assertEquals(9,total);progress.add(done);},()->false);
    assertEquals(1,result.imported());
    assertEquals(8,result.unavailable().size());
    assertEquals(2,requests.size());
    assertEquals(9,progress.size());
    assertEquals(0,scratch.list().length);
    assertNull(catalog.selectedId());
    catalog.select(P.id());
    assertEquals(TerrainGrid.Datum.EGM2008,catalog.calculate(0,TerrainSurface::info).datum());
    assertTrue(catalog.calculate(0,s->s.elevation(new TerrainGeometry.Point(85.5,30.5))).available());
    var again=TerrainDownload.prepare(catalog,P,REGION,BUDGET);
    assertEquals(8,again.missingCount());
    var second=TerrainDownload.download(catalog,again,scratch,url->{
      if(url.toString().equals(P.index().toString())) return index(P.name(KEY)+"\n");
      throw new IOException("Already installed tile requested");
    },(a,b,c)->{},()->false);
    assertEquals(0,second.imported());
    assertEquals(8,second.unavailable().size());
  }

  @Test public void changedReviewAndOversizedRegionRejectBeforeNetwork() throws IOException
  {
    var catalog=new TerrainCatalog(folder.newFolder());
    File scratch=folder.newFolder();
    var review=TerrainDownload.prepare(catalog,P,REGION,BUDGET);
    catalog.createCopernicus(P.id(),P.description(BUDGET));
    assertThrows(IOException.class,()->TerrainDownload.download(catalog,review,scratch,url->{
      fail("Unexpected network");return null;
    },(a,b,c)->{},()->false));
    var large=TerrainDownload.prepare(catalog,P,new TerrainRegion(-90,-180,90,180),BUDGET);
    assertFalse(large.allowed());
    assertThrows(IOException.class,()->TerrainDownload.download(catalog,large,scratch,url->{
      fail("Unexpected network");return null;
    },(a,b,c)->{},()->false));
  }

  @Test public void malformedIndexAndCorruptTileDoNotCommitRecords() throws IOException
  {
    var catalog=new TerrainCatalog(folder.newFolder());File scratch=folder.newFolder();
    var review=TerrainDownload.prepare(catalog,P,REGION,BUDGET);
    assertThrows(IOException.class,()->TerrainDownload.download(catalog,review,scratch,
        url->index("<html>error</html>"),(a,b,c)->{},()->false));
    assertTrue(catalog.list().isEmpty());
    assertThrows(IOException.class,()->TerrainDownload.download(catalog,review,scratch,
        url->url.toString().equals(P.index().toString())?index(P.name(KEY)+"\n"):index("broken"),
        (a,b,c)->{},()->false));
    assertEquals(0,catalog.list().get(0).dataset().tiles());
    assertEquals(0,scratch.list().length);
  }

  @Test public void cancelAfterFirstCommitRetainsTileAndCleansScratch() throws IOException
  {
    var catalog=new TerrainCatalog(folder.newFolder());
    File scratch=folder.newFolder(),input=tile(KEY);
    var review=TerrainDownload.prepare(catalog,P,REGION,BUDGET);
    AtomicBoolean stop=new AtomicBoolean();
    assertThrows(java.io.InterruptedIOException.class,()->TerrainDownload.download(catalog,review,scratch,
        url->url.toString().equals(P.index().toString())?index(P.name(KEY)+"\n"):new FileInputStream(input),
        (done,total,key)->stop.set(true),stop::get));
    assertEquals(1,catalog.list().get(0).dataset().tiles());
    assertEquals(0,scratch.list().length);
  }
}
