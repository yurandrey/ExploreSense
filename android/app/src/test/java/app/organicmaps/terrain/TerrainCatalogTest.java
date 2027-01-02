package app.organicmaps.terrain;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class TerrainCatalogTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static final long BUDGET=64L*1024*1024;
  private static final int HGT_BYTES=2*1201*1201;
  private static final TerrainTileKey KEY=new TerrainTileKey(85,179);
  private static TerrainStore.Description hgt()
  {
    return new TerrainStore.Description(new HgtTerrainSource.Metadata(
        "NASADEM fixture","1",TerrainGrid.Datum.EGM96,1201),"fixture",BUDGET);
  }
  private static CopernicusStore.Description cog()
  {
    return new CopernicusStore.Description(CopernicusDged.Product.GLO90,
        "1","fixture",BUDGET,CopernicusStore.Layout.CROPPED_COG);
  }

  @Test public void archiveSourcesAreExplicitAndGuarded() throws Exception
  {
    File root=folder.newFolder();
    var catalog=TerrainCatalog.production(root);
    var fine=TerrainDownload.Provider.GLO30;
    var coarse=TerrainDownload.Provider.GLO90;
    assertThrows(IOException.class,()->catalog.withArchiveSources(false,true,(a,b)->null));
    assertEquals(0,root.list().length);
    catalog.createCopernicus(fine.id(),fine.description(BUDGET));
    catalog.createCopernicus(coarse.id(),coarse.description(BUDGET));
    catalog.select(coarse.id());
    var revision=catalog.selectedId();
    var second=TerrainCatalog.production(root);
    assertEquals("done",catalog.withArchiveSources(true,true,(a,b)->{
      assertEquals(new File(root,fine.id()).getCanonicalFile(),a.directory());
      assertEquals(new File(root,coarse.id()).getCanonicalFile(),b.directory());
      assertTrue(a.attribution().startsWith(fine.attribution()));
      assertTrue(b.attribution().contains("0.2 m quantization"));
      assertTrue(b.license().contains("Copernicus DEM licence"));
      assertThrows(IllegalStateException.class,()->catalog.select(fine.id()));
      assertThrows(IllegalStateException.class,()->second.withArchiveSources(false,true,(x,y)->null));
      // A competing catalog mutation must fail, not wait for provider I/O.
      var task=new java.util.concurrent.FutureTask<Boolean>(()->{
        try {second.createCopernicus("blocked",cog());return false;}
        catch(IllegalStateException expected) {return true;}
      });
      var worker=new Thread(task);
      worker.start();
      try {assertTrue(task.get(5,java.util.concurrent.TimeUnit.SECONDS));}
      catch(InterruptedException e) {Thread.currentThread().interrupt();throw new IOException(e);}
      catch(java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e)
      {throw new IOException(e);}
      return "done";
    }));
    assertEquals(revision,catalog.selectedId());
    assertThrows(IOException.class,()->catalog.withArchiveSources(false,true,(a,b)->{
      assertNull(a);assertNotNull(b);throw new IOException("cancelled");
    }));
    second.createCopernicus("after",cog());
    assertThrows(IllegalArgumentException.class,()->catalog.withArchiveSources(false,false,(a,b)->null));
    var legacy=new TerrainCatalog(root);
    assertThrows(IOException.class,()->legacy.withArchiveSources(false,true,(a,b)->null));
  }

  @Test public void archiveRejectsMisidentifiedProvider() throws IOException
  {
    var catalog=TerrainCatalog.production(folder.newFolder());
    var provider=TerrainDownload.Provider.GLO90;
    catalog.createCopernicus(provider.id(),cog());
    assertThrows(IOException.class,()->catalog.withArchiveSources(false,true,(a,b)->{
      fail("Unreviewed provider metadata admitted");return null;
    }));
    catalog.createCopernicus("after",cog());
  }

  @Test public void productionCatalogPreservesLegacyButRejectsItsUse() throws IOException
  {
    File root=folder.newFolder();
    var fixture=new TerrainCatalog(root);
    fixture.createHgt("old",hgt());
    fixture.importHgt("old",KEY.fileName(),new ByteArrayInputStream(new byte[HGT_BYTES]));
    var production=TerrainCatalog.production(root);
    production.createCopernicus("cop",cog());
    var list=production.list();
    assertEquals(2,list.size());
    assertTrue(list.get(0).dataset().usableForTerrain());
    assertFalse(list.get(1).dataset().usableForTerrain());
    assertEquals(1,list.get(1).dataset().tiles());
    production.verify("old");
    production.select("cop");
    assertThrows(IOException.class,()->production.select("old"));
    assertEquals("cop",production.selectedId());
    var region=new TerrainRegion(85.1,179.1,85.9,179.9);
    assertThrows(IOException.class,()->production.plan("old",region,TerrainCoverage.Purpose.INTERIOR));
    assertThrows(IOException.class,()->production.plan("old",List.of(region),TerrainCoverage.Purpose.INTERIOR));
    assertThrows(IOException.class,()->production.createHgt("new",hgt()));
    assertThrows(IOException.class,()->production.importHgt("old",KEY.fileName(),
        new ByteArrayInputStream(new byte[HGT_BYTES])));
    assertThrows(IOException.class,()->production.importCopernicus("old",KEY,folder.newFile()));
    assertEquals(TerrainGrid.Datum.EGM2008,production.calculate(0,TerrainSurface::info).datum());
    assertEquals(2,production.list().size());
    fixture.select("old");
    assertTrue(fixture.calculate(HGT_BYTES,s->s.elevation(new TerrainGeometry.Point(85.5,179.5))).available());
  }

  @Test public void productionRechecksManifestAtCalculation() throws IOException
  {
    File root=folder.newFolder();
    var fixture=new TerrainCatalog(root);
    fixture.createHgt("old",hgt());
    var production=TerrainCatalog.production(root);
    production.createCopernicus("cop",cog());
    production.select("cop");
    assertTrue(new File(root,"cop").renameTo(new File(root,"saved")));
    assertTrue(new File(root,"old").renameTo(new File(root,"cop")));
    assertThrows(IOException.class,()->production.calculate(0,TerrainSurface::info));
  }

  @Test public void explicitSelectionAndIndependentSourceFormats() throws IOException
  {
    File root=folder.newFolder();
    var catalog=new TerrainCatalog(root);
    assertNull(catalog.selectedId());
    assertThrows(IOException.class,()->catalog.calculate(0,TerrainSurface::info));
    assertEquals(TerrainCatalog.Format.HGT,catalog.createHgt("nasa",hgt()).format());
    assertEquals(TerrainCatalog.Format.COG,catalog.createCopernicus("cop",cog()).format());
    assertNull(catalog.selectedId());
    assertEquals(List.of("cop","nasa"),catalog.list().stream().map(TerrainCatalog.Entry::id).toList());
    catalog.select("nasa");
    assertEquals(TerrainGrid.Datum.EGM96,catalog.calculate(0,TerrainSurface::info).datum());
    assertThrows(IOException.class,()->catalog.select("absent"));
    assertEquals("nasa",catalog.selectedId());
    catalog.select("cop");
    assertEquals(TerrainGrid.Datum.EGM2008,catalog.calculate(0,TerrainSurface::info).datum());
    assertEquals("cop",catalog.selectedId());
    assertNull(new TerrainCatalog(root).selectedId());
    catalog.clearSelection();
    assertNull(catalog.selectedId());
  }

  @Test public void noOverwriteOrWrongFormatImport() throws IOException
  {
    var catalog=new TerrainCatalog(folder.newFolder());
    catalog.createHgt("nasa",hgt());catalog.createCopernicus("cop",cog());
    assertThrows(IOException.class,()->catalog.createCopernicus("nasa",cog()));
    assertThrows(IllegalArgumentException.class,()->catalog.createHgt("../unsafe",hgt()));
    assertThrows(IllegalArgumentException.class,()->catalog.createHgt("NASA",hgt()));
    assertThrows(IOException.class,()->catalog.importHgt("cop",KEY.fileName(),
        new ByteArrayInputStream(new byte[0])));
    assertThrows(IOException.class,()->catalog.importCopernicus("nasa",KEY,folder.newFile()));
    assertTrue(catalog.importHgt("nasa",KEY.fileName(),new ByteArrayInputStream(new byte[HGT_BYTES])));
    assertFalse(catalog.importHgt("nasa",KEY.fileName(),new ByteArrayInputStream(new byte[HGT_BYTES])));
    catalog.verify("nasa");
    catalog.select("nasa");
    var p=new TerrainGeometry.Point(85.5,179.5);
    assertTrue(catalog.calculate(HGT_BYTES,s->s.elevation(p)).available());
    catalog.select("cop");
    assertEquals(TerrainSurface.Status.NO_TILE,catalog.calculate(0,s->s.elevation(p)).status());
  }

  @Test public void brokenCatalogEntriesAreExplicitAndNotRepaired() throws IOException
  {
    File root=folder.newFolder();
    var catalog=new TerrainCatalog(root);
    catalog.createHgt("good",hgt());
    File broken=new File(root,"broken");
    assertTrue(broken.mkdir());
    File unexpected=new File(root,"unexpected");
    assertTrue(unexpected.createNewFile());
    var list=catalog.list();
    assertEquals(3,list.size());
    assertFalse(list.get(0).available());
    assertNotNull(list.get(0).error());
    assertTrue(list.get(1).available());
    assertFalse(list.get(2).available());
    assertTrue(broken.isDirectory());
    assertTrue(unexpected.isFile());
    assertThrows(IOException.class,()->catalog.createHgt("broken",hgt()));
  }

  @Test public void calculationRejectsReentrantMutationAndReleasesGuardOnError() throws IOException
  {
    File root=folder.newFolder();
    var catalog=new TerrainCatalog(root);
    catalog.createHgt("nasa",hgt());catalog.select("nasa");
    var other=new TerrainCatalog(root);
    assertThrows(IOException.class,()->catalog.calculate(0,s->{
      assertThrows(IllegalStateException.class,catalog::clearSelection);
      assertThrows(IllegalStateException.class,()->other.createHgt("other",hgt()));
      throw new IOException("cancelled");
    }));
    assertEquals("nasa",catalog.selectedId());
    other.createHgt("other",hgt());
    catalog.clearSelection();
    assertNull(catalog.selectedId());
  }

  @Test public void croppedHaloWrapsDatelineAndUsesNativeRecordSizes() throws IOException
  {
    var catalog=new TerrainCatalog(folder.newFolder());
    catalog.createCopernicus("cop",cog());
    var region=new TerrainRegion(85.1,179.1,85.9,179.9);
    var plan=catalog.plan("cop",region,TerrainCoverage.Purpose.INTERPOLATION);
    assertEquals(List.of(KEY),plan.primary());
    assertEquals(Set.of(new TerrainTileKey(85,-180),new TerrainTileKey(84,179),
        new TerrainTileKey(84,-180)),new HashSet<>(plan.halo()));
    long north=4L*1201*121+76,south=4L*1201*241+76;
    assertEquals(2*north+2*south,plan.missingRecordBytes());
    assertEquals(1,plan.missingPrimary().size());
    assertEquals(3,plan.missingHalo().size());
    assertTrue(plan.canImport());
    assertFalse(plan.recordsPresent());
  }

  @Test public void derivativeHaloAndFullGlobeAreDeduplicated() throws IOException
  {
    var catalog=new TerrainCatalog(folder.newFolder());catalog.createHgt("nasa",hgt());
    var region=new TerrainRegion(0.1,179.1,.9,179.9);
    var plain=catalog.plan("nasa",region,TerrainCoverage.Purpose.INTERPOLATION);
    assertTrue(plain.halo().isEmpty());
    var expanded=catalog.plan("nasa",region,TerrainCoverage.Purpose.DERIVATIVES);
    assertEquals(8,expanded.halo().size());
    assertTrue(expanded.halo().contains(new TerrainTileKey(-1,-180)));
    assertEquals(9L*(HGT_BYTES+76),expanded.missingRecordBytes());
    var globe=catalog.plan("nasa",new TerrainRegion(-90,-180,90,180),
        TerrainCoverage.Purpose.DERIVATIVES);
    assertEquals(64800,globe.primary().size());
    assertTrue(globe.halo().isEmpty());
    assertFalse(globe.fitsBudget());
  }

  @Test public void coverageTracksInstalledRecordsAndInterruptedStage() throws IOException
  {
    File root=folder.newFolder();
    var catalog=new TerrainCatalog(root);catalog.createHgt("nasa",hgt());
    var region=new TerrainRegion(85.1,179.1,85.9,179.9);
    assertTrue(catalog.importHgt("nasa",KEY.fileName(),new ByteArrayInputStream(new byte[HGT_BYTES])));
    File stage=new File(new File(root,"nasa"),".tile-interrupted.tmp");
    assertTrue(stage.createNewFile());
    var plan=catalog.plan("nasa",region,TerrainCoverage.Purpose.INTERIOR);
    assertTrue(plan.recordsPresent());
    assertEquals(0,plan.missingRecordBytes());
    assertEquals(BUDGET-HGT_BYTES-76,plan.remainingBudget());
    assertEquals(1,plan.interruptedImports());
    assertFalse(plan.canImport());
    assertEquals(1,catalog.discardInterruptedImports("nasa"));
    assertTrue(catalog.plan("nasa",region,TerrainCoverage.Purpose.INTERIOR).canImport());
  }
}
