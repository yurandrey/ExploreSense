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
  private final CopernicusStore.Layout layout;
  private final long budget;
  private final LinkedHashMap<TerrainTileKey,CopernicusDged.Tile> cache=
      new LinkedHashMap<>(16,0.75f,true);
  private long bytes;

  public CopernicusTerrainSource(File directory,CopernicusDged.Product product,
      String release,String attribution,long budget) throws IOException
  { this(directory,product,release,attribution,budget,CopernicusStore.Layout.CLOSED_DGED); }

  public CopernicusTerrainSource(File directory,CopernicusDged.Product product,
      String release,String attribution,long budget,CopernicusStore.Layout layout) throws IOException
  {
    if(layout==null || directory==null || product==null || release==null || release.trim().isEmpty() ||
        attribution==null || attribution.trim().isEmpty() ||
        budget<0 || budget>HgtTerrainSource.MAX_CACHE_BYTES)
      throw new IllegalArgumentException("Invalid Copernicus source");
    this.directory=directory.getCanonicalFile();
    this.store=null;
    if(!this.directory.isDirectory()) throw new IOException("DGED directory unavailable");
    this.product=product;this.budget=budget;this.layout=layout;
    double step=1.0/(product.rows-1);
    info=new Info("Copernicus "+product.name()+(layout==CopernicusStore.Layout.CROPPED_COG?" COG":" DGED"),release,
        TerrainGrid.Datum.EGM2008,attribution,step,step);
  }

  CopernicusTerrainSource(CopernicusStore store,long budget) throws IOException
  {
    if(store==null || budget<0 || budget>HgtTerrainSource.MAX_CACHE_BYTES)
      throw new IllegalArgumentException("Invalid managed Copernicus source");
    this.store=store;this.directory=null;this.budget=budget;
    var description=store.description();
    this.product=description.product();this.layout=description.layout();
    double step=1.0/(product.rows-1);
    info=new Info("Copernicus "+product.name()+(layout==CopernicusStore.Layout.CROPPED_COG?" COG":" DGED"),description.release(),
        TerrainGrid.Datum.EGM2008,description.attribution(),step,step);
  }

  @Override public Info info() { return info; }
  public CopernicusDged.Product product() { return product; }
  public CopernicusStore.Layout layout() { return layout; }
  public double nativeLongitudeSpacing(TerrainTileKey key)
  { return 1.0/(product.columns(key)-1); }
  @Override public Spacing spacingAt(TerrainGeometry.Point point)
  {
    if(point==null) throw new IllegalArgumentException("Missing terrain point");
    double dy=1.0/(product.rows-1);
    // Use the coarsest native longitude interval touched by the stencil,
    // including both owners of an exact integer latitude boundary.
    double lo=Math.max(-90,point.latitude()-dy),hi=Math.min(90,point.latitude()+dy);
    int first=Math.max(-90,(int)Math.ceil(lo)-1);
    int last=Math.min(89,(int)Math.floor(hi));
    double dx=0;
    for(int south=first;south<=last;south++)
      dx=Math.max(dx,nativeLongitudeSpacing(new TerrainTileKey(south,0)));
    return new Spacing(dy,dx);
  }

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
    var tile=layout==CopernicusStore.Layout.CROPPED_COG?CopernicusDged.readCog(file,key,product):
        CopernicusDged.read(file,key,product);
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
    if(layout==CopernicusStore.Layout.CROPPED_COG) return croppedElevation(point);
    for(var key:TerrainTileKey.candidates(point.latitude(),point.longitude()))
    {
      var tile=load(key);
      if(tile==null) continue;
      double height=tile.height(point.latitude(),key.longitudeInside(point.longitude()));
      return new Reading(Double.isNaN(height)?Status.NO_DATA:Status.AVAILABLE,height);
    }
    return new Reading(Status.NO_TILE,Double.NaN);
  }
  private static double snap(double value)
  {
    double nearest=Math.rint(value);
    return Math.abs(value-nearest)<1e-9?nearest:value;
  }

  private static Reading missing(Status status) { return new Reading(status,Double.NaN); }

  private static Reading sample(float value)
  { return Float.isNaN(value)?missing(Status.NO_DATA):new Reading(Status.AVAILABLE,value); }

  private static Reading blend(Reading a,Reading b,double fraction)
  {
    if(fraction==0) return a;
    if(fraction==1) return b;
    if(a.status()==Status.NO_TILE || b.status()==Status.NO_TILE) return missing(Status.NO_TILE);
    if(!a.available() || !b.available()) return missing(Status.NO_DATA);
    return new Reading(Status.AVAILABLE,a.heightMeters()*(1-fraction)+b.heightMeters()*fraction);
  }

  /** Interpolate horizontally on one actual owned row. At the east edge
   * the next sample belongs to the neighbor, including across the dateline.
   * The south neighbor may have a different native horizontal spacing. */
  private Reading ownedRow(TerrainTileKey key,int row,double longitude) throws IOException
  {
    if(Thread.currentThread().isInterrupted())
      throw new java.io.InterruptedIOException("COG sampling cancelled");
    int n=product.columns(key)-1;
    double x=snap((key.longitudeInside(longitude)-key.west())*n);
    if(x<0 || x>n || row<0 || row>=product.rows-1)
      throw new IOException("Invalid COG sampling coordinate");
    if(x==n)
    {
      var east=load(new TerrainTileKey(key.south(),key.west()==179?-180:key.west()+1));
      return east==null?missing(Status.NO_TILE):sample(east.sampleAt(row,0));
    }
    int column=(int)Math.floor(x);
    double fraction=x-column;
    Reading a,b;
    {
      var tile=load(key);
      if(tile==null) return missing(Status.NO_TILE);
      a=sample(tile.sampleAt(row,column));
      if(fraction==0) return a;
      b=column+1<n?sample(tile.sampleAt(row,column+1)):null;
    }
    if(b==null)
    {
      var east=load(new TerrainTileKey(key.south(),key.west()==179?-180:key.west()+1));
      b=east==null?missing(Status.NO_TILE):sample(east.sampleAt(row,0));
    }
    return blend(a,b,fraction);
  }

  private Reading croppedElevation(TerrainGeometry.Point point) throws IOException
  {
    double latitude=point.latitude(),longitude=point.longitude();
    // COG owns its north and west nodes, not its south/east nodes.
    // The global southernmost row is not represented by this layout.
    if(latitude==-90) return missing(Status.NO_DATA);
    int south=(int)Math.ceil(latitude)-1;
    int west=(int)Math.floor(longitude);
    var key=new TerrainTileKey(south,west);
    int n=product.rows-1;
    double y=snap((south+1-latitude)*n);
    if(y==n)
    {
      if(south==-90) return missing(Status.NO_DATA);
      return ownedRow(new TerrainTileKey(south-1,west),0,longitude);
    }
    int row=(int)Math.floor(y);
    double fraction=y-row;
    Reading a=ownedRow(key,row,longitude);
    if(fraction==0) return a;
    Reading b=row+1<n?ownedRow(key,row+1,longitude):
        south==-90?missing(Status.NO_DATA):ownedRow(new TerrainTileKey(south-1,west),0,longitude);
    return blend(a,b,fraction);
  }

}
