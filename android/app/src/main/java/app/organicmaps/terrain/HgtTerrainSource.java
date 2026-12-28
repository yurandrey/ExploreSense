package app.organicmaps.terrain;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;

/**
 * One explicitly selected dataset/release, in a dedicated local directory.
 * No acquisition, automatic source mixing or implicit datum conversion.
 * Call sample off the UI thread; cache and disk reads are serialized.
 * The directory is a read-only snapshot for the lifetime of this source.
 * Reopen or clear the cache after a separately reviewed data update.
 */
public final class HgtTerrainSource
{
  public static final long MAX_CACHE_BYTES=64L*1024*1024;
  private static final int MAX_CACHED_TILES=16;

  public record Metadata(String dataset,String release,TerrainGrid.Datum datum,int side)
  {
    public Metadata
    {
      if(dataset==null || dataset.trim().isEmpty() || dataset.length()>128 ||
          release==null || release.trim().isEmpty() || release.length()>128 ||
          datum==null || (side!=1201 && side!=3601))
        throw new IllegalArgumentException("Invalid dataset metadata");
    }
  }

  public enum Status { AVAILABLE, NO_DATA, NO_TILE }
  public record Sample(Status status,double heightMeters,TerrainTileKey tile,Metadata metadata) {}

  private final File directory;
  private final TerrainStore store;
  private final Metadata metadata;
  private final long budget;
  private final LinkedHashMap<TerrainTileKey,TerrainGrid> cache=new LinkedHashMap<>(16,0.75f,true);
  private long cachedBytes;

  public HgtTerrainSource(File directory,Metadata metadata,long cacheBytes) throws IOException
  {
    if(directory==null || metadata==null || cacheBytes<0 || cacheBytes>MAX_CACHE_BYTES)
      throw new IllegalArgumentException("Invalid terrain source");
    this.directory=directory.getCanonicalFile();
    this.store=null;
    if(!this.directory.isDirectory()) throw new IOException("DEM directory unavailable");
    this.metadata=metadata;
    this.budget=cacheBytes;
  }

  HgtTerrainSource(TerrainStore store,long cacheBytes) throws IOException
  {
    if(store==null || cacheBytes<0 || cacheBytes>MAX_CACHE_BYTES)
      throw new IllegalArgumentException("Invalid terrain source");
    this.directory=null;
    this.store=store;
    this.metadata=store.description().metadata();
    this.budget=cacheBytes;
  }

  public Metadata metadata() { return metadata; }

  public synchronized long cachedSampleBytes() { return cachedBytes; }
  public synchronized int cachedTiles() { return cache.size(); }
  public synchronized void clearCache()
  {
    cache.clear();
    cachedBytes=0;
  }

  private static long weight(TerrainGrid grid)
  { return 2L*grid.rows()*grid.columns(); }

  private void makeRoom(long bytes)
  {
    while(!cache.isEmpty() && (cachedBytes+bytes>budget || cache.size()>=MAX_CACHED_TILES))
    {
      var iterator=cache.entrySet().iterator();
      cachedBytes-=weight(iterator.next().getValue());
      iterator.remove();
    }
  }

  private TerrainGrid load(TerrainTileKey key) throws IOException
  {
    TerrainGrid hit=cache.get(key);
    if(hit!=null) return hit;

    if(store!=null)
    {
      long bytes=2L*metadata.side()*metadata.side();
      makeRoom(bytes);
      TerrainGrid grid=store.readTile(key);
      if(grid!=null) remember(key,grid,bytes);
      return grid;
    }

    if(!directory.isDirectory()) throw new IOException("DEM directory unavailable");
    File file=new File(directory,key.fileName());
    // Never follow a tile alias to a different file or outside the dataset.
    if(!file.getCanonicalFile().equals(file)) throw new IOException("Aliased DEM tile: "+key.fileName());
    if(!file.exists()) return null;
    if(!file.isFile()) throw new IOException("DEM tile is not a regular file: "+key.fileName());
    long bytes=file.length();
    if(HgtTileReader.side(bytes)!=metadata.side())
      throw new IOException("DEM tile spacing differs from selected dataset: "+key.fileName());
    makeRoom(bytes);
    TerrainGrid grid;
    try(var input=new BufferedInputStream(new FileInputStream(file)))
    {
      grid=HgtTileReader.read(input,bytes,key,metadata.datum());
    }
    remember(key,grid,bytes);
    return grid;
  }

  private void remember(TerrainTileKey key,TerrainGrid grid,long bytes)
  {
    if(bytes<=budget)
    {
      cache.put(key,grid);
      cachedBytes+=bytes;
    }
  }

  /** Missing primary tile may fall back only to a shared edge in the same
   * dataset. A present void or unreadable tile is not silently overridden.
   * Invalid coordinates throw IllegalArgumentException; malformed files throw
   * IOException rather than pretending to be missing terrain. */
  public synchronized Sample sample(double latitude,double longitude) throws IOException
  {
    var candidates=TerrainTileKey.candidates(latitude,longitude);
    for(TerrainTileKey key:candidates)
    {
      TerrainGrid grid=load(key);
      if(grid==null) continue;
      double height=grid.height(latitude,key.longitudeInside(longitude));
      return new Sample(Double.isNaN(height)?Status.NO_DATA:Status.AVAILABLE,height,key,metadata);
    }
    return new Sample(Status.NO_TILE,Double.NaN,candidates.get(0),metadata);
  }
}
