package app.organicmaps.terrain;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;

/** One explicitly selected release in a stable private directory, no network.
 * Canonical local names NddEddd.tif; acquisition/managed import is separate.
 * Fixed computational sampling spacing is not native longitude resolution. */
public final class CopernicusTerrainSource implements TerrainSurface
{
  private final File directory;
  private final CopernicusStore store;
  private final CopernicusDged.Product product;
  private final Info info;
  private final long budget;
  private final LinkedHashMap<TerrainTileKey,CopernicusDged.Tile> cache=
      new LinkedHashMap<>(16,0.75f,true);
  private long bytes;

  public CopernicusTerrainSource(File directory,CopernicusDged.Product product,
      String release,String attribution,long budget) throws IOException
  {
    if(directory==null || product==null || release==null || release.trim().isEmpty() ||
        attribution==null || attribution.trim().isEmpty() ||
        budget<0 || budget>HgtTerrainSource.MAX_CACHE_BYTES)
      throw new IllegalArgumentException("Invalid Copernicus source");
    this.directory=directory.getCanonicalFile();
    this.store=null;
    if(!this.directory.isDirectory()) throw new IOException("DGED directory unavailable");
    this.product=product;this.budget=budget;
    double step=1.0/(product.rows-1);
    info=new Info("Copernicus "+product.name()+" DGED",release,
        TerrainGrid.Datum.EGM2008,attribution,step,step);
  }

  CopernicusTerrainSource(CopernicusStore store,long budget) throws IOException
  {
    if(store==null || budget<0 || budget>HgtTerrainSource.MAX_CACHE_BYTES)
      throw new IllegalArgumentException("Invalid managed Copernicus source");
    this.store=store;this.directory=null;this.budget=budget;
    var description=store.description();
    this.product=description.product();
    double step=1.0/(product.rows-1);
    info=new Info("Copernicus "+product.name()+" DGED",description.release(),
        TerrainGrid.Datum.EGM2008,description.attribution(),step,step);
  }

  @Override public Info info() { return info; }
  public CopernicusDged.Product product() { return product; }
  public double nativeLongitudeSpacing(TerrainTileKey key)
  { return 1.0/(product.columns(key)-1); }
  public synchronized long cachedSampleBytes() { return bytes; }
  public synchronized void clearCache() { cache.clear();bytes=0; }

  private CopernicusDged.Tile load(TerrainTileKey key) throws IOException
  {
    var hit=cache.get(key);
    if(hit!=null) return hit;
    if(store!=null)
    {
      long required=4L*product.rows*product.columns(key);
      var tile=store.readTile(key,()->makeRoom(required));
      if(tile!=null) remember(key,tile,required);
      return tile;
    }
    if(!directory.isDirectory()) throw new IOException("DGED directory unavailable");
    String name=key.fileName().replace(".hgt",".tif");
    File file=new File(directory,name);
    if(!file.getCanonicalFile().equals(file)) throw new IOException("Aliased DGED path");
    if(!file.exists()) return null;
    if(!file.isFile()) throw new IOException("Invalid DGED path");
    long required=4L*product.rows*product.columns(key);
    makeRoom(required);
    var tile=CopernicusDged.read(file,key,product);
    remember(key,tile,required);
    return tile;
  }

  private void makeRoom(long required)
  {
    while(!cache.isEmpty() && (bytes+required>budget || cache.size()>=16))
    {
      var iterator=cache.entrySet().iterator();
      bytes-=iterator.next().getValue().sampleBytes();iterator.remove();
    }
  }

  private void remember(TerrainTileKey key,CopernicusDged.Tile tile,long required)
  {
    if(required<=budget) { cache.put(key,tile);bytes+=required; }
  }

  @Override public synchronized Reading elevation(TerrainGeometry.Point point) throws IOException
  {
    if(point==null) throw new IllegalArgumentException("Missing point");
    for(var key:TerrainTileKey.candidates(point.latitude(),point.longitude()))
    {
      var tile=load(key);
      if(tile==null) continue;
      double height=tile.height(point.latitude(),key.longitudeInside(point.longitude()));
      return new Reading(Double.isNaN(height)?Status.NO_DATA:Status.AVAILABLE,height);
    }
    return new Reading(Status.NO_TILE,Double.NaN);
  }
}
