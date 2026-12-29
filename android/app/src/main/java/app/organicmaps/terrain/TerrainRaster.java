package app.organicmaps.terrain;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.function.BooleanSupplier;

/** Geographic raster of pixel-center samples at the selected surface's local
 * angular spacing. North-up, west-to-east. No projection or Android dependency.
 * Missing pixels are transparent, not flat terrain or shadow. */
public final class TerrainRaster
{
  public static final int MAX_SIDE=256;
  public enum Layer { SLOPE, ASPECT, HILLSHADE }
  private static final TerrainDerivatives.Status[] STATUSES=TerrainDerivatives.Status.values();

  private final TerrainSurface.Info info;
  private final TerrainSurface.Spacing spacing;
  private final TerrainGeometry.Point origin;
  private final int rows,columns;
  private final double azimuth,elevation;
  private final float[] slope,aspect,shade;
  private final byte[] status;

  private TerrainRaster(TerrainSurface.Info info,TerrainSurface.Spacing spacing,TerrainGeometry.Point origin,int rows,int columns,
      double azimuth,double elevation)
  {
    this.info=info;this.spacing=spacing;this.origin=origin;this.rows=rows;this.columns=columns;
    this.azimuth=azimuth;this.elevation=elevation;
    int count=rows*columns;
    slope=new float[count];aspect=new float[count];shade=new float[count];status=new byte[count];
  }

  public TerrainSurface.Info source() { return info; }
  public TerrainSurface.Spacing spacing() { return spacing; }
  public TerrainGeometry.Point origin() { return origin; }
  public int rows() { return rows; }
  public int columns() { return columns; }
  public double illuminationAzimuth() { return azimuth; }
  public double illuminationElevation() { return elevation; }

  private static double wrap(double lon)
  {
    if(lon>=180) return lon-360;
    if(lon<-180) return lon+360;
    return lon;
  }

  private TerrainGeometry.Point coordinate(int row,int column)
  {
    return new TerrainGeometry.Point(origin.latitude()-row*spacing.latitudeDegrees(),
        wrap(origin.longitude()+column*spacing.longitudeDegrees()));
  }

  private int index(int row,int column)
  {
    if(row<0 || row>=rows || column<0 || column>=columns)
      throw new IndexOutOfBoundsException("Terrain raster pixel");
    return row*columns+column;
  }

  public TerrainGeometry.Point pointAt(int row,int column)
  { index(row,column);return coordinate(row,column); }

  public TerrainDerivatives.Status statusAt(int row,int column)
  { return STATUSES[status[index(row,column)]]; }

  /** Degrees for slope/aspect, normalized 0..1 for hillshade. Flat aspect is NaN
   * with AVAILABLE status. Other NaN values have an explicit missing status. */
  public float valueAt(Layer layer,int row,int column)
  {
    int i=index(row,column);
    return switch(layer)
    {
      case SLOPE -> slope[i];
      case ASPECT -> aspect[i];
      case HILLSHADE -> shade[i];
    };
  }

  private static void check(BooleanSupplier stop) throws InterruptedIOException
  {
    if(Thread.currentThread().isInterrupted() || stop.getAsBoolean())
      throw new InterruptedIOException("Terrain raster cancelled");
  }

  private void readRow(TerrainSurface surface,int row,TerrainSurface.Reading[] buffer,
      BooleanSupplier stop) throws IOException
  {
    double lat=origin.latitude()-row*spacing.latitudeDegrees();
    for(int col=-1;col<=columns;col++)
    {
      check(stop);
      // A halo outside or on the poles is never needed by a supported stencil.
      buffer[col+1]=Math.abs(lat)>=90?null:surface.elevation(coordinate(row,col));
      if(Math.abs(lat)<90 && buffer[col+1]==null) throw new IOException("Missing terrain reading");
    }
  }

  /** Uses three rolling rows, at most (rows+2)*(columns+2) reads.
   * Each output pixel uses a native-spacing 3x3 stencil including a one-node
   * halo outside the requested window. Caller must hold a stable dataset.
   * Calculation is blocking; no partial raster on cancellation or IO error. */
  public static TerrainRaster calculate(TerrainSurface surface,TerrainGeometry.Point origin,
      int rows,int columns,double azimuth,double elevation,BooleanSupplier stop) throws IOException
  {
    if(surface==null || origin==null || stop==null || rows<1 || rows>MAX_SIDE ||
        columns<1 || columns>MAX_SIDE || !(azimuth>=0 && azimuth<=360) ||
        !(elevation>=0 && elevation<=90))
      throw new IllegalArgumentException("Invalid terrain raster request");
    check(stop);
    var info=surface.info();
    if(info==null) throw new IOException("Missing terrain provenance");
    var spacing=surface.spacingAt(origin);
    double dy=spacing.latitudeDegrees(),dx=spacing.longitudeDegrees();
    if(dy>1 || dx>1 || origin.latitude()-(rows-1)*dy < -90 ||
        (columns+1)*dx>=360 || origin.latitude()-dy==origin.latitude() ||
        origin.longitude()+dx==origin.longitude())
      throw new IllegalArgumentException("Unsupported terrain raster geometry");
    var raster=new TerrainRaster(info,spacing,origin,rows,columns,azimuth,elevation);
    // A regular rolling-row window must have a single stencil spacing.
    // Split windows at native-resolution transitions, rather than silently
    // oversampling a coarse band or mislabelling output geometry.
    for(int r=0;r<rows;r++)
    {
      check(stop);
      for(int c=0;c<columns;c++)
        if(!spacing.equals(surface.spacingAt(raster.coordinate(r,c))))
          throw new IllegalArgumentException("Split terrain raster at spacing transition");
    }
    var top=new TerrainSurface.Reading[columns+2];
    var middle=new TerrainSurface.Reading[columns+2];
    var bottom=new TerrainSurface.Reading[columns+2];
    var stencil=new TerrainSurface.Reading[9];
    var z=new double[9];
    raster.readRow(surface,-1,top,stop);
    raster.readRow(surface,0,middle,stop);
    for(int r=0;r<rows;r++)
    {
      raster.readRow(surface,r+1,bottom,stop);
      for(int c=0;c<columns;c++)
      {
        check(stop);
        System.arraycopy(top,c,stencil,0,3);
        System.arraycopy(middle,c,stencil,3,3);
        System.arraycopy(bottom,c,stencil,6,3);
        int i=r*columns+c;
        // A rounded halo latitude may coincide with a pole even if a
        // separately computed center +/- spacing is a fraction below it.
        if(top[c+1]==null || middle[c+1]==null || bottom[c+1]==null)
        {
          raster.status[i]=(byte)TerrainDerivatives.Status.UNSUPPORTED_GEOMETRY.ordinal();
          raster.slope[i]=raster.aspect[i]=raster.shade[i]=Float.NaN;
          continue;
        }
        var result=TerrainDerivatives.evaluate(info,spacing,raster.coordinate(r,c),stencil,z);
        raster.status[i]=(byte)result.status().ordinal();
        raster.slope[i]=(float)result.slopeDegrees();
        raster.aspect[i]=(float)result.aspectDegrees();
        // Floating-point rounding can turn a bearing just below 360 into 360.
        if(raster.aspect[i]==360) raster.aspect[i]=0;
        raster.shade[i]=(float)result.hillshade(azimuth,elevation);
      }
      var old=top;top=middle;middle=bottom;bottom=old;
    }
    check(stop);
    if(!info.equals(surface.info())) throw new IOException("Terrain source changed during raster");
    return raster;
  }

  /** Provisional opaque preview palette; missing geometry always transparent.
   * Opacity, compositing and style selection are the renderer's responsibility. */
  public int argbAt(Layer layer,int row,int column)
  {
    if(statusAt(row,column)!=TerrainDerivatives.Status.AVAILABLE) return 0;
    float value=valueAt(layer,row,column);
    if(layer==Layer.HILLSHADE)
    {
      int gray=Math.round(value*255);
      return rgb(gray,gray,gray);
    }
    if(layer==Layer.SLOPE)
    {
      // Continuous green -> yellow -> red for 0..90 degrees.
      double t=Math.min(1,Math.max(0,value/90.0))*2;
      if(t<=1) return rgb((int)Math.round(48+207*t),(int)Math.round(150+75*t),64);
      return rgb(255,(int)Math.round(225-180*(t-1)),64);
    }
    if(Float.isNaN(value)) return rgb(160,160,160);
    // Cyclic hue with a continuous seam at true north.
    double h=value/60.0;
    int sector=(int)h%6;
    int x=(int)Math.round(180*(1-Math.abs(h%2-1)));
    return switch(sector)
    {
      case 0 -> rgb(220,40+x,40);
      case 1 -> rgb(40+x,220,40);
      case 2 -> rgb(40,220,40+x);
      case 3 -> rgb(40,40+x,220);
      case 4 -> rgb(40+x,40,220);
      default -> rgb(220,40,40+x);
    };
  }

  private static int rgb(int r,int g,int b)
  { return 0xff000000|(r<<16)|(g<<8)|b; }
}
