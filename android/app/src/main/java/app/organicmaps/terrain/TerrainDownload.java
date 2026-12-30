package app.organicmaps.terrain;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Explicit public Copernicus 2021 AWS COG acquisition. No fallback between
 * products, no arbitrary URL, no assumptions about absent ocean tiles. */
public final class TerrainDownload
{
  public static final int MAX_TILES=256;
  public static final long DEFAULT_BUDGET=4L*1024*1024*1024;
  public static final long MAX_FILE=128L*1024*1024;
  private static final long MAX_INDEX=4L*1024*1024;
  private TerrainDownload() {}

  public enum Provider
  {
    GLO30("30","10",CopernicusDged.Product.GLO30),
    GLO90("90","30",CopernicusDged.Product.GLO90);

    private final String resolution,code;
    private final CopernicusDged.Product product;
    Provider(String resolution,String code,CopernicusDged.Product product)
    { this.resolution=resolution;this.code=code;this.product=product; }

    public String id() { return "copernicus-aws-"+resolution; }
    public String host() { return "copernicus-dem-"+resolution+"m.s3.amazonaws.com"; }
    public String attribution()
    {
      return "produced using Copernicus WorldDEM-"+resolution+
          " © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 "+
          "provided under COPERNICUS by the European Union and ESA; all rights reserved. "+
          "Source: https://registry.opendata.aws/copernicus-dem/";
    }
    public CopernicusStore.Description description(long budget)
    { return new CopernicusStore.Description(product,"2021 AWS",attribution(),budget,
        CopernicusStore.Layout.CROPPED_COG,CopernicusStore.Encoding.UINT16_BLOCKS); }
    public String name(TerrainTileKey key)
    {
      return String.format(Locale.ROOT,"Copernicus_DSM_COG_%s_%c%02d_00_%c%03d_00_DEM",
          code,key.south()<0?'S':'N',Math.abs(key.south()),
          key.west()<0?'W':'E',Math.abs(key.west()));
    }
    public URL index() throws IOException { return java.net.URI.create("https://"+host()+"/tileList.txt").toURL(); }
    public URL tile(TerrainTileKey key) throws IOException
    { String name=name(key);return java.net.URI.create("https://"+host()+"/"+name+"/"+name+".tif").toURL(); }
    public CopernicusDged.Product product() { return product; }
    public double routeStepMeters() { return this==GLO30?30:90; }
    public long recordBytes(TerrainTileKey key)
    { return CopernicusStore.maximumRecordBytes(product,key,CopernicusStore.Encoding.UINT16_BLOCKS); }
  }

  public static boolean reservedId(String id)
  {
    for(var provider:Provider.values()) if(provider.id().equals(id)) return true;
    return false;
  }

  public record Review(Provider provider,List<TerrainRegion> regions,TerrainCoverage.Plan coverage,
      long budget,boolean existing,TerrainCoverage.Purpose purpose)
  {
    public Review
    {
      regions=List.copyOf(regions);
      if(purpose==null) throw new IllegalArgumentException("Missing coverage purpose");
    }
    public Review(Provider provider,List<TerrainRegion> regions,TerrainCoverage.Plan coverage,
        long budget,boolean existing)
    { this(provider,regions,coverage,budget,existing,TerrainCoverage.Purpose.DERIVATIVES); }
    public int missingCount() { return coverage.missingPrimary().size()+coverage.missingHalo().size(); }
    public boolean allowed()
    { return missingCount()<=MAX_TILES && coverage.canImport(); }
  }

  /** Local-only generic region review, including the derivative halo.
   * The exact set is revalidated before sending a network request. */
  public static Review prepare(TerrainCatalog catalog,Provider provider,TerrainRegion region,
      long budget) throws IOException
  {
    if(region==null) throw new IllegalArgumentException("Missing download region");
    return prepare(catalog,provider,List.of(region),budget);
  }

  public static Review prepare(TerrainCatalog catalog,Provider provider,List<TerrainRegion> regions,
      long budget) throws IOException
  {
    return prepare(catalog,provider,regions,budget,TerrainCoverage.Purpose.DERIVATIVES);
  }

  /** Explicit route request supplies exact interpolation-owner tile rectangles,
   * so no extra derivative halo is required. Existing region reviews remain unchanged. */
  static Review prepare(TerrainCatalog catalog,Provider provider,List<TerrainRegion> regions,
      long budget,TerrainCoverage.Purpose purpose) throws IOException
  {
    if(catalog==null || provider==null || regions==null || regions.isEmpty() || regions.size()>512 ||
        purpose==null)
      throw new IllegalArgumentException("Missing or excessive download regions");
    regions=List.copyOf(regions);
    provider.description(budget);
    for(var entry:catalog.list())
      if(entry.id().equals(provider.id()))
      {
        if(!entry.available()) throw new IOException("Built-in DEM dataset is damaged");
        var d=entry.dataset();
        if(d.format()!=TerrainCatalog.Format.COG ||
            !d.info().dataset().equals("Copernicus "+provider.product.name()+" COG") ||
            !d.info().release().equals("2021 AWS") || !d.info().attribution().equals(provider.attribution()) ||
            d.info().datum()!=TerrainGrid.Datum.EGM2008)
          throw new IOException("Built-in DEM dataset identity conflict");
        return new Review(provider,regions,catalog.plan(d.id(),regions,purpose),
            d.budget(),true,purpose);
      }
    return new Review(provider,regions,TerrainCoverage.calculate(regions,true,purpose,
        List.of(),provider::recordBytes,budget,0),budget,false,purpose);
  }

  @FunctionalInterface public interface Transport
  { InputStream open(URL url) throws IOException; }

  @FunctionalInterface public interface Progress
  { void update(int completed,int total,TerrainTileKey key); }

  public record Result(int imported,int alreadyPresent,List<TerrainTileKey> unavailable)
  { public Result { unavailable=List.copyOf(unavailable); } }

  private static void copy(InputStream input,java.io.OutputStream output,long limit,
      BooleanSupplier stop) throws IOException
  {
    byte[] buffer=new byte[32768];
    long total=0;
    while(true)
    {
      TerrainVisibility.check(stop);
      int n=input.read(buffer);
      if(n<0) break;
      if(n==0 || n>limit-total) throw new IOException("Invalid DEM download length");
      output.write(buffer,0,n);total+=n;
    }
    TerrainVisibility.check(stop);
    if(total==0) throw new IOException("Empty DEM download");
  }

  private static Set<String> index(Provider provider,Transport transport,BooleanSupplier stop)
      throws IOException
  {
    var bytes=new ByteArrayOutputStream();
    try(var input=transport.open(provider.index()))
    { copy(input,bytes,MAX_INDEX,stop); }
    Set<String> names=new HashSet<>();
    String prefix="Copernicus_DSM_COG_"+provider.code+"_";
    for(String line:new String(bytes.toByteArray(),StandardCharsets.US_ASCII).split("\\r?\\n"))
    {
      TerrainVisibility.check(stop);
      if(!line.matches(prefix+"[NS][0-9]{2}_00_[EW][0-9]{3}_00_DEM") ||
          !names.add(line) || names.size()>64800)
        throw new IOException("Invalid Copernicus tile index");
    }
    if(names.isEmpty()) throw new IOException("Empty Copernicus tile index");
    return names;
  }

  /** Download only reviewed missing tiles. One scratch file at a time,
   * immutable verified import per tile. A failed/cancelled batch retains
   * previously committed tiles; rerun prepare to skip them. */
  public static Result download(TerrainCatalog catalog,Review review,File scratch,Transport transport,
      Progress progress,BooleanSupplier stop) throws IOException
  {
    if(catalog==null || review==null || scratch==null || !scratch.isDirectory() ||
        transport==null || progress==null || stop==null)
      throw new IllegalArgumentException("Invalid DEM download");
    TerrainVisibility.check(stop);
    if(!review.equals(prepare(catalog,review.provider(),review.regions(),review.budget(),review.purpose())))
      throw new IOException("DEM coverage changed; review again");
    if(!review.allowed()) throw new IOException("DEM download exceeds budget or tile limit");
    if(review.missingCount()==0) return new Result(0,0,List.of());
    Provider provider=review.provider();
    Set<String> available=index(provider,transport,stop);
    List<TerrainTileKey> keys=new ArrayList<>(review.coverage().missingPrimary());
    keys.addAll(review.coverage().missingHalo());
    List<TerrainTileKey> unavailable=new ArrayList<>();
    int imported=0,present=0,done=0;
    boolean created=review.existing();
    for(var key:keys)
    {
      TerrainVisibility.check(stop);
      if(!available.contains(provider.name(key))) unavailable.add(key);
      else
      {
        // Conservative space preflight: scratch plus committed record.
        long recordLimit=review.existing()?Math.max(provider.recordBytes(key),
            CopernicusStore.maximumRecordBytes(provider.product,key,CopernicusStore.Encoding.FLOAT32)):
            provider.recordBytes(key);
        if(scratch.getUsableSpace()<MAX_FILE+recordLimit)
          throw new IOException("Insufficient free space for DEM tile");
        File stage=File.createTempFile("dem-download-",".tif",scratch);
        try
        {
          try(var input=transport.open(provider.tile(key));var out=new FileOutputStream(stage))
          { copy(input,out,MAX_FILE,stop); }
          TerrainVisibility.check(stop);
          if(!created)
          { catalog.createCopernicus(provider.id(),provider.description(review.budget()));created=true; }
          if(catalog.importDownloadedCopernicus(provider.id(),key,stage,stop)) imported++;
          else present++;
        }
        finally
        {
          if(stage.exists() && !stage.delete()) throw new IOException("Cannot remove DEM download scratch");
        }
      }
      progress.update(++done,keys.size(),key);
    }
    return new Result(imported,present,unavailable);
  }
}
