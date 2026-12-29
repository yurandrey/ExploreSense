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
  private record BlockKey(TerrainTileKey key,int row,int column) {}
  private final LinkedHashMap<BlockKey,char[]> blocks=new LinkedHashMap<>(16,0.75f,true);
  private final LinkedHashMap<TerrainTileKey,Boolean> present=new LinkedHashMap<>(16,0.75f,true);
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
  public synchronized void clearCache() { cache.clear();blocks.clear();present.clear();bytes=0; }

  private interface Samples
  {
    int columns();
    double sampleAt(int row,int column) throws IOException;
    double height(double latitude,double longitude) throws IOException;
  }

  private Samples load(TerrainTileKey key) throws IOException
  {
    if(store!=null && store.blocked())
    {
      if(!present.containsKey(key))
      {
        if(!store.containsBlocks(key)) return null;
        if(present.size()>=16) present.remove(present.keySet().iterator().next());
        present.put(key,true);
      }
      return new Samples()
      {
        public int columns() { return product.columns(key); }
        public double sampleAt(int row,int col) throws IOException { return blockSample(key,row,col); }
        public double height(double latitude,double longitude) throws IOException
        {
          double y=snap((key.south()+1-latitude)*(product.rows-1));
          double x=snap((longitude-key.west())*(columns()-1));
          int r=Math.min((int)Math.floor(y),product.rows-2),c=Math.min((int)Math.floor(x),columns()-2);
          double fy=y-r,fx=x-c;
          return weighted(this,r,c,(1-fy)*(1-fx))+weighted(this,r,c+1,(1-fy)*fx)+
              weighted(this,r+1,c,fy*(1-fx))+weighted(this,r+1,c+1,fy*fx);
        }
      };
    }
    var tile=loadFloat(key);
    if(tile==null) return null;
    return new Samples()
    {
      public int columns() { return tile.columns(); }
      public double sampleAt(int r,int c) { return tile.sampleAt(r,c); }
      public double height(double lat,double lon) { return tile.height(lat,lon); }
    };
  }

  private static double weighted(Samples samples,int row,int col,double w) throws IOException
  { return w==0?0:samples.sampleAt(row,col)*w; }

  private double blockSample(TerrainTileKey key,int row,int col) throws IOException
  {
    int side=TerrainHeightCodec.BLOCK_SIDE;
    int columns=product.columns(key);
    if(row<0 || row>=product.rows || col<0 || col>=columns)
      throw new IndexOutOfBoundsException("DEM sample");
    if(Thread.currentThread().isInterrupted())
      throw new java.io.InterruptedIOException("DEM sampling cancelled");
    var id=new BlockKey(key,row/side,col/side);
    char[] values=blocks.get(id);
    int width=Math.min(side,columns-id.column()*side);
    if(values==null)
    {
      long required=2L*width*Math.min(side,product.rows-id.row()*side);
      while(!blocks.isEmpty() && (bytes+required>budget || blocks.size()>=2048))
      {
        var iterator=blocks.entrySet().iterator();
        bytes-=2L*iterator.next().getValue().length;iterator.remove();
      }
      values=store.readBlock(key,id.row(),id.column());
      if(required<=budget) { blocks.put(id,values);bytes+=required; }
    }
    return TerrainHeightCodec.decode(values[(row%side)*width+col%side]);
  }

  private CopernicusDged.Tile loadFloat(TerrainTileKey key) throws IOException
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

  /** Actual positive-weight COG node owners, using the same snapping,
   * native row widths and north/west ownership as croppedElevation.
   * The unavailable global south row has no owner. */
  static java.util.Set<TerrainTileKey> croppedOwners(CopernicusDged.Product product,TerrainGeometry.Point point)
  {
    var keys=new java.util.HashSet<TerrainTileKey>();
    double latitude=point.latitude(),longitude=point.longitude();
    if(latitude==-90) return java.util.Set.of();
    int south=(int)Math.ceil(latitude)-1,west=(int)Math.floor(longitude);
    var key=new TerrainTileKey(south,west);
    int n=product.rows-1;
    double y=snap((south+1-latitude)*n);
    if(y==n)
    {
      if(south>-90) rowOwners(product,new TerrainTileKey(south-1,west),longitude,keys);
    }
    else
    {
      int row=(int)Math.floor(y);
      rowOwners(product,key,longitude,keys);
      if(y!=row && row+1==n && south>-90)
        rowOwners(product,new TerrainTileKey(south-1,west),longitude,keys);
    }
    return java.util.Set.copyOf(keys);
  }

  private static void rowOwners(CopernicusDged.Product product,TerrainTileKey key,double longitude,
      java.util.Set<TerrainTileKey> keys)
  {
    int n=product.columns(key)-1;
    double x=snap((key.longitudeInside(longitude)-key.west())*n);
    if(x<0 || x>n) throw new IllegalArgumentException("Invalid COG sampling coordinate");
    if(x<n) keys.add(key);
    if(x>n-1)
      keys.add(new TerrainTileKey(key.south(),key.west()==179?-180:key.west()+1));
  }

  private static Reading missing(Status status) { return new Reading(status,Double.NaN); }

  private static Reading sample(double value)
  { return Double.isNaN(value)?missing(Status.NO_DATA):new Reading(Status.AVAILABLE,value); }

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

  /** Extract native-resolution contours for a bounded half-open cell window.
   * COG edge nodes are filled from their owners; a different south-row
   * width is interpolated onto this tile's grid. Never round float heights.
   * Source must remain stable for the calculation. */
  public synchronized TerrainContours.Result contours(TerrainTileKey key,int rowStart,int rowEnd,
      int colStart,int colEnd,int interval,int limit,java.util.function.BooleanSupplier stop)
      throws IOException
  {
    if(key==null || stop==null || rowStart<0 || rowStart>=rowEnd || rowEnd>=product.rows ||
        colStart<0 || colStart>=colEnd || colEnd>=product.columns(key) ||
        interval<1 || interval>65535 || limit<1 || limit>TerrainContours.MAX_SEGMENTS ||
        (long)(rowEnd-rowStart)*(colEnd-colStart)>TerrainContours.MAX_CELLS)
      throw new IllegalArgumentException("Invalid native contour window");
    TerrainVisibility.check(stop);
    int nr=rowEnd-rowStart+1,nc=colEnd-colStart+1;
    double[] heights=new double[nr*nc];
    java.util.Arrays.fill(heights,Double.NaN);
    boolean present=copyWindow(key,rowStart,colStart,nr,nc,heights,stop);
    boolean cropped=layout==CopernicusStore.Layout.CROPPED_COG;
    int nativeColumns=product.columns(key);
    if(present && cropped)
    {
      if(colEnd==nativeColumns-1)
      {
        var east=new TerrainTileKey(key.south(),key.west()==179?-180:key.west()+1);
        copyEast(east,rowStart,Math.min(rowEnd,product.rows-2),nc,heights,stop);
      }
      if(rowEnd==product.rows-1 && key.south()>-90)
      {
        var south=new TerrainTileKey(key.south()-1,key.west());
        double[] lower=copyNorthRow(south,stop);
        if(lower!=null)
        {
          int n=lower.length;
          // Only read the diagonal when a requested positive-weight node
          // needs its west edge. No full tile is retained while doing so.
          double east=Double.NaN;
          if((double)colEnd*n/(nativeColumns-1)>n-1)
          {
            var diagonal=new TerrainTileKey(south.south(),south.west()==179?-180:south.west()+1);
            east=northWest(diagonal,stop);
          }
          for(int c=0;c<nc;c++)
          {
            TerrainVisibility.check(stop);
            double x=snap((double)(colStart+c)*n/(nativeColumns-1));
            int j=(int)Math.floor(x);
            double frac=x-j;
            double a=j==n?east:lower[j];
            double b=frac==0?a:j+1==n?east:lower[j+1];
            heights[(nr-1)*nc+c]=frac==0?a:a*(1-frac)+b*frac;
          }
        }
        else if(colEnd==nativeColumns-1)
        {
          // The exact southeast corner is owned by the diagonal even
          // if the southern tile itself is absent.
          var diagonal=new TerrainTileKey(south.south(),south.west()==179?-180:south.west()+1);
          heights[nr*nc-1]=northWest(diagonal,stop);
        }
      }
    }
    TerrainVisibility.check(stop);
    TerrainContours.Grid grid=new TerrainContours.Grid()
    {
      public TerrainGrid.Datum datum() { return TerrainGrid.Datum.EGM2008; }
      public int rows() { return nr; }
      public int columns() { return nc; }
      public double latitudeAt(int row) { return key.south()+1-(rowStart+row)/(double)(product.rows-1); }
      public double longitudeAt(int col) { return key.west()+(colStart+col)/(double)(nativeColumns-1); }
      public double heightAt(int row,int col) { return heights[row*nc+col]; }
    };
    return TerrainContours.extract(grid,0,nr-1,0,nc-1,interval,limit,stop);
  }

  private boolean copyWindow(TerrainTileKey key,int r0,int c0,int nr,int nc,double[] values,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    var tile=load(key);
    if(tile==null) return false;
    for(int r=0;r<nr;r++)
    {
      TerrainVisibility.check(stop);
      for(int c=0;c<nc;c++) values[r*nc+c]=tile.sampleAt(r0+r,c0+c);
    }
    return true;
  }

  private void copyEast(TerrainTileKey key,int r0,int r1,int nc,double[] values,
      java.util.function.BooleanSupplier stop) throws IOException
  {
    if(r1<r0) return;
    TerrainVisibility.check(stop);
    var tile=load(key);
    if(tile==null) return;
    for(int r=r0;r<=r1;r++)
    {
      TerrainVisibility.check(stop);
      values[(r-r0)*nc+nc-1]=tile.sampleAt(r,0);
    }
  }

  private double[] copyNorthRow(TerrainTileKey key,java.util.function.BooleanSupplier stop)
      throws IOException
  {
    TerrainVisibility.check(stop);
    var tile=load(key);
    if(tile==null) return null;
    double[] row=new double[tile.columns()-1];
    for(int c=0;c<row.length;c++) row[c]=tile.sampleAt(0,c);
    return row;
  }

  private double northWest(TerrainTileKey key,java.util.function.BooleanSupplier stop) throws IOException
  {
    TerrainVisibility.check(stop);
    var tile=load(key);
    return tile==null?Double.NaN:tile.sampleAt(0,0);
  }

}
