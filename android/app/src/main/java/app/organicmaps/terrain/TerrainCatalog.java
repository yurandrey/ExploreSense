package app.organicmaps.terrain;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/** Local catalog of managed datasets. No automatic selection, deletion,
 * migration, downloads or cross-datum fallback. Use off the UI thread.
 * One private directory, one application process, no external writers.
 * The application persists the selected ID separately if desired. */
public final class TerrainCatalog
{
  public static final int MAX_DATASETS=128;
  private static final Pattern ID=Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
  private static final Object LOCK=new Object();
  private final File root;
  private final boolean production;
  private String selected;
  private static boolean calculating;
  // A read-only archive operation reserves the cooperative catalog across
  // native I/O and provider readback, without holding the Java monitor.
  private static boolean archiveReading;

  public enum Format { HGT, DGED, COG }

  public record Dataset(String id,Format format,TerrainSurface.Info info,int tiles,
      long recordBytes,long budget,int interruptedImports)
  {
    public boolean usableForTerrain()
    { return format!=Format.HGT && info.datum()==TerrainGrid.Datum.EGM2008; }
  }
  public record Entry(String id,Dataset dataset,String error)
  {
    public boolean available() { return dataset!=null; }
  }

  /** Legacy-capable catalog for low-level format tests, not Android consumers. */
  TerrainCatalog(File directory) throws IOException
  { this(directory,false); }

  public static TerrainCatalog production(File directory) throws IOException
  { return new TerrainCatalog(directory,true); }

  private TerrainCatalog(File directory,boolean production) throws IOException
  {
    this.production=production;
    if(directory==null) throw new IllegalArgumentException("Missing DEM catalog directory");
    root=directory.getCanonicalFile();
    if(!root.isDirectory()) throw new IOException("DEM catalog directory unavailable");
  }

  private File child(String id) throws IOException
  {
    if(id==null || !ID.matcher(id).matches())
      throw new IllegalArgumentException("Invalid DEM dataset ID");
    File dir=new File(root,id);
    if(!dir.getCanonicalFile().equals(dir)) throw new IOException("Aliased DEM dataset path");
    return dir;
  }

  private static final String NATIVE_LOCK_SUFFIX=".exploresense-dem.lock";

  private File[] entries() throws IOException
  {
    File[] files=root.listFiles();
    // Native dataset leases leave a persistent sibling lock per dataset.
    // Count only exact, regular, unaliased lock files of existing datasets
    // as internal metadata. Unexpected files remain visible as broken entries.
    if(files==null || files.length>2*MAX_DATASETS)
      throw new IOException("DEM catalog unavailable or too many entries");
    List<File> visible=new ArrayList<>();
    for(File file:files)
    {
      String name=file.getName();
      if(name.endsWith(NATIVE_LOCK_SUFFIX))
      {
        String id=name.substring(0,name.length()-NATIVE_LOCK_SUFFIX.length());
        if(ID.matcher(id).matches() && file.isFile() && file.getCanonicalFile().equals(file) &&
            child(id).isDirectory())
          continue;
      }
      visible.add(file);
    }
    if(visible.size()>MAX_DATASETS)
      throw new IOException("Too many DEM datasets");
    File[] result=visible.toArray(File[]::new);
    Arrays.sort(result,Comparator.comparing(File::getName));
    return result;
  }

  private static final class Opened
  {
    final TerrainStore hgt;
    final CopernicusStore cop;
    Opened(TerrainStore hgt,CopernicusStore cop) { this.hgt=hgt;this.cop=cop; }
    TerrainSurface source(long cache) throws IOException
    { return hgt!=null?hgt.source(cache):cop.source(cache); }
    Dataset describe(String id) throws IOException
    {
      var info=source(0).info();
      if(hgt!=null)
      {
        var c=hgt.coverage();
        return new Dataset(id,Format.HGT,info,c.tiles().size(),c.recordBytes(),c.budget(),
            c.interruptedImports());
      }
      var c=cop.coverage();
      return new Dataset(id,cop.description().layout()==CopernicusStore.Layout.CROPPED_COG?
          Format.COG:Format.DGED,info,c.tiles().size(),c.recordBytes(),c.budget(),c.interruptedImports());
    }
  }

  private Opened open(String id) throws IOException
  {
    File dir=child(id);
    if(!dir.isDirectory()) throw new IOException("DEM dataset directory unavailable");
    File manifest=new File(dir,"dataset.esd");
    if(!manifest.getCanonicalFile().equals(manifest) || !manifest.isFile())
      throw new IOException("Missing or aliased DEM manifest");
    int magic;
    try(var in=new DataInputStream(new FileInputStream(manifest))) { magic=in.readInt(); }
    // The corresponding store still verifies the complete manifest digest.
    return switch(magic)
    {
      case 0x45534431 -> new Opened(TerrainStore.open(dir),null);
      case 0x45534432,0x45534433,0x45534434 -> new Opened(null,CopernicusStore.open(dir));
      default -> throw new IOException("Unsupported DEM manifest");
    };
  }

  private Opened active(String id) throws IOException
  {
    var opened=open(id);
    if(production && opened.cop==null)
      throw new IOException("Legacy HGT dataset is inactive; select Copernicus EGM2008");
    return opened;
  }

  private void requireLegacyAccess() throws IOException
  {
    if(production) throw new IOException("Legacy HGT creation and import are disabled");
  }

  /** Report broken entries explicitly; do not make them look empty. */
  public List<Entry> list() throws IOException
  {
    synchronized(LOCK)
    {
      List<Entry> out=new ArrayList<>();
      for(File file:entries())
      {
        String id=file.getName();
        try { out.add(new Entry(id,open(id).describe(id),null)); }
        catch(IOException | IllegalArgumentException e)
        { out.add(new Entry(id,null,e.getMessage()==null?"Invalid DEM dataset":e.getMessage())); }
      }
      return List.copyOf(out);
    }
  }

  private void mutable()
  {
    if(calculating || archiveReading)
      throw new IllegalStateException("DEM catalog operation in progress");
  }

  // The UI selects products, never filesystem paths or arbitrary license
  // strings. Only the reserved, exact built-in ESD4 provider identity is
  // eligible here; user-created datasets have no reviewed redistribution
  // metadata and are not silently relabeled as official data.
  record ArchiveSource(File directory,String license,String attribution) {}
  @FunctionalInterface interface ArchiveRead<T>
  { T run(ArchiveSource fine,ArchiveSource coarse) throws IOException; }

  private ArchiveSource officialArchiveSource(TerrainDownload.Provider provider) throws IOException
  {
    var opened=active(provider.id());
    if(opened.cop==null || !opened.cop.blocked())
      throw new IOException("Archive requires built-in ESD4 DEM");
    var description=opened.cop.description();
    if(!description.equals(provider.description(description.byteBudget())))
      throw new IOException("Built-in DEM dataset identity conflict");
    return new ArchiveSource(child(provider.id()),
        "Copernicus DEM licence; https://registry.opendata.aws/copernicus-dem/",
        description.attribution()+" Adapted: ExploreSense ESD4, 0.2 m quantization.");
  }

  <T> T withArchiveSources(boolean fine,boolean coarse,ArchiveRead<T> read) throws IOException
  {
    if((!fine && !coarse) || read==null)
      throw new IllegalArgumentException("Missing archive DEM selection");
    final ArchiveSource a,b;
    synchronized(LOCK)
    {
      mutable();
      if(!production) throw new IOException("Archive requires managed production catalog");
      a=fine?officialArchiveSource(TerrainDownload.Provider.GLO30):null;
      b=coarse?officialArchiveSource(TerrainDownload.Provider.GLO90):null;
      archiveReading=true;
    }
    try {return read.run(a,b);}
    finally {synchronized(LOCK) {archiveReading=false;}}
  }

  private File createDirectory(String id) throws IOException
  {
    File dir=child(id);
    if(entries().length>=MAX_DATASETS || dir.exists() || !dir.mkdir())
      throw new IOException("Cannot create new DEM dataset directory");
    return dir;
  }

  Dataset createHgt(String id,TerrainStore.Description description) throws IOException
  {
    requireLegacyAccess();
    if(description==null) throw new IllegalArgumentException("Missing DEM description");
    synchronized(LOCK)
    {
      mutable();
      File dir=createDirectory(id);
      // A failure leaves a visible directory for review, never overwrites
      // or recursively deletes anything on behalf of the caller.
      TerrainStore.create(dir,description);
      return open(id).describe(id);
    }
  }

  public Dataset createCopernicus(String id,CopernicusStore.Description description) throws IOException
  {
    if(description==null) throw new IllegalArgumentException("Missing DEM description");
    synchronized(LOCK)
    {
      mutable();
      CopernicusStore.create(createDirectory(id),description);
      return open(id).describe(id);
    }
  }

  public Dataset select(String id) throws IOException
  {
    synchronized(LOCK)
    {
      mutable();
      Dataset data=active(id).describe(id);
      selected=id;
      return data;
    }
  }

  public String selectedId()
  { synchronized(LOCK) { return selected; } }

  public void clearSelection()
  { synchronized(LOCK) { mutable();selected=null; } }

  public TerrainCoverage.Plan plan(String id,TerrainRegion region,TerrainCoverage.Purpose purpose)
      throws IOException
  {
    synchronized(LOCK)
    {
      var s=active(id);
      return s.hgt!=null?TerrainCoverage.plan(s.hgt,region,purpose):
          TerrainCoverage.plan(s.cop,region,purpose);
    }
  }

  public TerrainCoverage.Plan plan(String id,List<TerrainRegion> regions,TerrainCoverage.Purpose purpose)
      throws IOException
  {
    synchronized(LOCK)
    {
      var s=active(id);
      if(s.hgt!=null)
      {
        var c=s.hgt.coverage();
        return TerrainCoverage.calculate(regions,false,purpose,c.tiles(),k->s.hgt.tileRecordBytes(),
            c.budget()-c.recordBytes(),c.interruptedImports());
      }
      var c=s.cop.coverage();
      return TerrainCoverage.calculate(regions,
          s.cop.description().layout()==CopernicusStore.Layout.CROPPED_COG,purpose,
          c.tiles(),s.cop::tileRecordBytes,c.budget()-c.recordBytes(),c.interruptedImports());
    }
  }

  boolean importHgt(String id,String name,InputStream data) throws IOException
  {
    requireLegacyAccess();
    synchronized(LOCK)
    {
      mutable();
      var s=open(id);
      if(s.hgt==null) throw new IOException("Selected dataset is not HGT");
      return s.hgt.importTile(name,data);
    }
  }

  public boolean importCopernicus(String id,TerrainTileKey key,File data) throws IOException
  {
    synchronized(LOCK)
    {
      mutable();
      var s=active(id);
      if(s.cop==null) throw new IOException("Selected dataset is not Copernicus");
      return s.cop.importTile(key,data);
    }
  }

  /** Explicit selected ESD4 archive tile. Same cooperative catalog lock
   * and native lease as other DEM mutations; no implicit selection. */
  boolean importArchiveTile(String id,TerrainTileKey key,int fd,String manifestSha256,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    synchronized(LOCK)
    {
      mutable();
      var opened=active(id);
      if(!production || opened.cop==null || !opened.cop.blocked())
        throw new IOException("Archive import requires a managed ESD4 dataset");
      calculating=true;
      try
      {
        return app.organicmaps.sdk.terrain.NativeTerrain.importArchiveTile(child(id),fd,
            key.south(),key.west(),opened.cop.description().product()==CopernicusDged.Product.GLO30,
            manifestSha256,stop);
      }
      finally { calculating=false; }
    }
  }

  /** One explicit batch into a managed destination, under a single
   * catalog lock and native lease. Product is checked by the native model. */
  app.organicmaps.sdk.terrain.NativeTerrain.ArchiveBatchResult importArchiveBatch(String id,
      int[] indices,int fd,String manifestSha256,java.util.function.BooleanSupplier stop) throws IOException
  {
    synchronized(LOCK)
    {
      mutable();
      var opened=active(id);
      if(!production || opened.cop==null || !opened.cop.blocked())
        throw new IOException("Archive import requires a managed ESD4 dataset");
      calculating=true;
      try
      {
        return app.organicmaps.sdk.terrain.NativeTerrain.importArchiveBatch(child(id),fd,indices,
            manifestSha256,stop);
      }
      finally { calculating=false; }
    }
  }

  /** Reviewed provider downloads only. Manual imports retain their exact
   * conflict-comparison contract. Legacy encodings use the legacy importer. */
  boolean importDownloadedCopernicus(String id,TerrainTileKey key,File data,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    synchronized(LOCK)
    {
      mutable();
      TerrainVisibility.check(stop);
      var opened=active(id);
      if(opened.cop==null) throw new IOException("Selected dataset is not Copernicus");
      if(!production || !opened.cop.blocked()) return opened.cop.importTile(key,data);
      if(!TerrainDownload.reservedId(id) ||
          opened.cop.description().layout()!=CopernicusStore.Layout.CROPPED_COG)
        throw new IOException("Not a provider dataset");
      calculating=true;
      try
      {
        return app.organicmaps.sdk.terrain.NativeTerrain.importDownloadedTile(
            child(id),key.south(),key.west(),data,stop);
      }
      finally { calculating=false; }
    }
  }

  public void verify(String id) throws IOException
  {
    synchronized(LOCK)
    {
      var s=open(id);
      if(s.hgt!=null) s.hgt.verifyAll(); else s.cop.verifyAll();
    }
  }

  public int discardInterruptedImports(String id) throws IOException
  {
    synchronized(LOCK)
    {
      mutable();
      var s=open(id);
      return s.hgt!=null?s.hgt.discardInterruptedImports():s.cop.discardInterruptedImports();
    }
  }

  /** Hold the catalog lock across sampling and the conservative absence proof. */
  RouteTerrainProfile.Result routeProfile(long cacheBytes,List<TerrainGeometry.Point> vertices,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    synchronized(LOCK)
    {
      mutable();
      if(selected==null) throw new IOException("No DEM dataset selected");
      if(cacheBytes<0 || cacheBytes>HgtTerrainSource.MAX_CACHE_BYTES)
        throw new IllegalArgumentException("Invalid route cache");
      var opened=active(selected);
      if(opened.cop==null) throw new IOException("Route terrain requires Copernicus");
      var pair=officialPair();
      if(pair!=null)
      {
        calculating=true;
        try
        {
          TerrainVisibility.check(stop);
          var fine=active(pair.fine().getName()).source(0).info();
          var coarse=active(pair.coarse().getName()).source(0).info();
          double step=RouteTerrainProfile.sampleStepMeters(fine);
          if(vertices==null || vertices.size()<2 || vertices.size()>TerrainProfile.MAX_SAMPLES)
            throw new IllegalArgumentException("Invalid route geometry");
          double[] geometry=new double[2*vertices.size()];
          for(int i=0;i<vertices.size();i++)
          {
            geometry[2*i]=vertices.get(i).latitude();geometry[2*i+1]=vertices.get(i).longitude();
          }
          var packet=app.organicmaps.sdk.terrain.NativeTerrain.preferredProfile(pair.fine(),pair.coarse(),
              geometry,step,Math.min(cacheBytes/2,16L*1024*1024),stop);
          return RouteTerrainProfile.preferredPacket(fine,coarse,step,packet);
        }
        finally { calculating=false; }
      }
      // The application-level catalog monitor serializes every catalog
      // mutation, including other instances. A native lease also protects
      // against cooperating native writers until absence proof finishes.
      // Legacy direct store access outside this catalog remains unsupported.
      if(production && opened.cop.blocked())
      {
        calculating=true;
        try(var surface=new NativeCopernicusSurface(child(selected),
            Math.min(cacheBytes,32L*1024*1024)))
        {
          var result=RouteTerrainProfile.calculate(surface,vertices,stop);
          if(result.state()!=RouteTerrainProfile.State.ALL_MISSING) return result;
          return RouteTerrainProfile.confirmAbsence(result,
              new java.util.HashSet<>(opened.cop.coverage().tiles()),stop);
        }
        finally { calculating=false; }
      }
      // Explicit legacy ESD2/3 and standalone Java fixture path only.
      // A failure opening/reading ESD4 never retries via the Java surface.
      var result=calculate(cacheBytes,source->RouteTerrainProfile.calculate(source,vertices,stop));
      if(result.state()!=RouteTerrainProfile.State.ALL_MISSING) return result;
      return RouteTerrainProfile.confirmAbsence(result,new java.util.HashSet<>(opened.cop.coverage().tiles()),stop);
    }
  }

  @FunctionalInterface public interface Calculation<T>
  { T run(TerrainSurface source) throws IOException; }

  /** Fresh source for each operation, with bounded cache. Caller must not
   * retain the source or call catalog mutations from the callback. */
  /** Selected ESD4 only, no implicit download or legacy fallback.
   * The returned tile is an immutable snapshot. The renderer must discard
   * results of obsolete requests after dataset/settings/view changes. */
  private record DemPair(File fine,File coarse) {}
  /** Same official-source rule for every consumer. Caller holds LOCK. */
  private DemPair officialPair() throws IOException
  {
    String fine=TerrainDownload.Provider.GLO30.id(),coarse=TerrainDownload.Provider.GLO90.id();
    if(!production || !(fine.equals(selected) || coarse.equals(selected)) ||
        !child(fine).exists() || !child(coarse).exists())
      return null;
    var a=active(fine);var b=active(coarse);
    if(a.cop==null || b.cop==null || !a.cop.blocked() || !b.cop.blocked() ||
        a.cop.description().product()!=CopernicusDged.Product.GLO30 ||
        b.cop.description().product()!=CopernicusDged.Product.GLO90)
      throw new IOException("Invalid automatic DEM pair");
    return new DemPair(child(fine),child(coarse));
  }

  public app.organicmaps.sdk.terrain.NativeTerrain.MapRaster mapRaster(
      app.organicmaps.sdk.terrain.NativeTerrain.RasterRequest request,
      app.organicmaps.sdk.terrain.NativeTerrain.RasterLayer layer,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    synchronized(LOCK)
    {
      mutable();
      if(selected==null) throw new IOException("No DEM dataset selected");
      var opened=active(selected);
      if(!production || opened.cop==null || !opened.cop.blocked())
        throw new IOException("Map raster requires native ESD4");
      TerrainVisibility.check(stop);
      var pair=officialPair();
      calculating=true;
      try
      {
        if(pair!=null)
          return app.organicmaps.sdk.terrain.NativeTerrain.preferredMapRaster(
              pair.fine(),pair.coarse(),request,layer,stop);
        try(var surface=app.organicmaps.sdk.terrain.NativeTerrain.openSurface(child(selected),32L*1024*1024))
        { return surface.mapRaster(request,layer,stop); }
      }
      finally { calculating=false; }
    }
  }

  public app.organicmaps.sdk.terrain.NativeTerrain.RenderedRaster renderRaster(
      app.organicmaps.sdk.terrain.NativeTerrain.RasterRequest request,
      app.organicmaps.sdk.terrain.NativeTerrain.RasterLayer layer,File cache,long limit,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    synchronized(LOCK)
    {
      mutable();
      TerrainVisibility.check(stop);
      if(selected==null) throw new IOException("No DEM dataset selected");
      var opened=active(selected);
      if(!production || opened.cop==null || !opened.cop.blocked())
        throw new IOException("Map raster requires native ESD4");
      var pair=officialPair();
      calculating=true;
      try
      {
        return app.organicmaps.sdk.terrain.NativeTerrain.cachedRaster(
            pair==null?child(selected):pair.fine(),pair==null?null:pair.coarse(),cache,limit,request,layer,stop);
      }
      finally { calculating=false; }
    }
  }

  public double[] contourFrame(int[] keys,int interval,boolean hachures,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    synchronized(LOCK)
    {
      mutable();
      TerrainVisibility.check(stop);
      if(selected==null) throw new IOException("No DEM dataset selected");
      var opened=active(selected);
      if(!production || opened.cop==null || !opened.cop.blocked())
        throw new IOException("Map contours require native ESD4");
      var pair=officialPair();
      calculating=true;
      try
      {
        if(pair!=null)
          return app.organicmaps.sdk.terrain.NativeTerrain.contourFrame(pair.fine(),pair.coarse(),keys,interval,hachures,stop);
        return app.organicmaps.sdk.terrain.NativeTerrain.contourFrame(child(selected),keys,interval,hachures,stop);
      }
      finally { calculating=false; }
    }
  }

  /** Official downloaded product pair only. A manually selected custom
   * dataset remains explicit. No arbitrary choice among user imports.
   * Both official manifests must be ESD4 and have the expected products.
   * Failure to open/verify either installed dataset is not absence. */
  public app.organicmaps.sdk.terrain.NativeTerrain.SourcedPointSlope preferredPointSlope(
      TerrainGeometry.Point point,java.util.function.BooleanSupplier stop) throws IOException
  {
    synchronized(LOCK)
    {
      mutable();
      TerrainVisibility.check(stop);
      if(selected==null) throw new IOException("No DEM dataset selected");
      var chosen=active(selected);
      if(chosen.cop==null) throw new IOException("No Copernicus source");
      var pair=officialPair();
      if(pair!=null)
      {
        calculating=true;
        try
        {
          var result=app.organicmaps.sdk.terrain.NativeTerrain.preferredPointSlope(
              pair.fine(),pair.coarse(),point.latitude(),point.longitude());
          TerrainVisibility.check(stop);
          return result;
        }
        finally { calculating=false; }
      }
      var result=pointSlope(point,stop);
      int resolution=chosen.cop.description().product()==CopernicusDged.Product.GLO30?30:90;
      return new app.organicmaps.sdk.terrain.NativeTerrain.SourcedPointSlope(result,selected,resolution,null);
    }
  }

  /** One selected point, one immutable DEM lease. New production ESD4
   * uses the common native derivative kernel; older supported formats
   * explicitly retain the legacy derivative path. Never fall back on error. */
  public app.organicmaps.sdk.terrain.NativeTerrain.PointSlope pointSlope(
      TerrainGeometry.Point point,java.util.function.BooleanSupplier stop) throws IOException
  {
    if(point==null || stop==null) throw new IllegalArgumentException("Missing slope request");
    synchronized(LOCK)
    {
      mutable();
      TerrainVisibility.check(stop);
      if(selected==null) throw new IOException("No DEM dataset selected");
      var opened=active(selected);
      if(production && opened.cop!=null && opened.cop.blocked())
      {
        calculating=true;
        try(var surface=app.organicmaps.sdk.terrain.NativeTerrain.openSurface(child(selected),4L*1024*1024))
        {
          TerrainVisibility.check(stop);
          var result=surface.pointSlope(point.latitude(),point.longitude());
          TerrainVisibility.check(stop);
          return result;
        }
        finally { calculating=false; }
      }
      return calculate(32L*1024*1024,source->{
        TerrainVisibility.check(stop);
        var result=TerrainDerivatives.calculate(source,point);
        TerrainVisibility.check(stop);
        double down=result.aspectDegrees();
        return new app.organicmaps.sdk.terrain.NativeTerrain.PointSlope(
            app.organicmaps.sdk.terrain.NativeTerrain.RasterStatus.valueOf(result.status().name()),
            result.slopeDegrees(),result.slopePercent(),down,
            Double.isFinite(down)?(down+180)%360:Double.NaN);
      });
    }
  }

  /** Selected observer calculation, native lease for production ESD4.
   * Keep the whole sweep on one vertical datum/source. No silent retry
   * on damage or mixing of the two official product grids. */
  public <T> T calculateObserver(Calculation<T> calculation) throws IOException
  {
    if(calculation==null) throw new IllegalArgumentException("Missing observer calculation");
    synchronized(LOCK)
    {
      mutable();
      if(selected==null) throw new IOException("No DEM dataset selected");
      var opened=active(selected);
      if(production && opened.cop!=null && opened.cop.blocked())
      {
        calculating=true;
        try(var surface=new NativeCopernicusSurface(child(selected),32L*1024*1024))
        { return calculation.run(surface); }
        finally { calculating=false; }
      }
      return calculate(64L*1024*1024,calculation);
    }
  }

  public <T> T calculate(long cacheBytes,Calculation<T> calculation) throws IOException
  {
    if(calculation==null) throw new IllegalArgumentException("Missing DEM calculation");
    synchronized(LOCK)
    {
      mutable();
      if(selected==null) throw new IOException("No DEM dataset selected");
      var source=active(selected).source(cacheBytes);
      calculating=true;
      try { return calculation.run(source); }
      finally
      {
        if(source instanceof HgtTerrainSource h) h.clearCache();
        if(source instanceof CopernicusTerrainSource c) c.clearCache();
        calculating=false;
      }
    }
  }
}
