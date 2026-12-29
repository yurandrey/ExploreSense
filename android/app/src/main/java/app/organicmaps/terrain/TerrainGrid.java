package app.organicmaps.terrain;

/**
 * Immutable regular geographic grid with sample nodes at both boundaries.
 * Coordinates are degrees WGS84, rows run north to south, columns west to east.
 * Heights are signed integer metres in the explicitly declared vertical datum.
 * No-data and outside coverage return NaN, never zero or an extrapolated height.
 * This class does not acquire data, choose a source or convert vertical datums.
 */
public final class TerrainGrid implements TerrainContours.Grid
{
  public static final short NO_DATA=Short.MIN_VALUE;
  public static final int MAX_SIDE=3601;
  public enum Datum { UNKNOWN, EGM96, EGM2008, WGS84_ELLIPSOID }

  private final double south,west,north,east;
  private final int rows,columns;
  private final short[] heights;
  private final Datum datum;

  public TerrainGrid(double south,double west,double north,double east,int rows,int columns,
      Datum datum,short[] heights)
  {
    if(!finite(south) || !finite(west) || !finite(north) || !finite(east) ||
        south<-90 || north>90 || west<-180 || east>180 || south>=north || west>=east ||
        rows<2 || rows>MAX_SIDE || columns<2 || columns>MAX_SIDE ||
        datum==null || heights==null || heights.length!=(long)rows*columns)
      throw new IllegalArgumentException("Invalid DEM grid");
    this.south=south; this.west=west; this.north=north; this.east=east;
    this.rows=rows; this.columns=columns; this.datum=datum;
    this.heights=heights.clone();
  }

  private static boolean finite(double value)
  { return !Double.isNaN(value) && !Double.isInfinite(value); }

  public Datum datum() { return datum; }
  public int rows() { return rows; }
  public int columns() { return columns; }
  public double latitudeSpacing() { return (north-south)/(rows-1); }
  public double longitudeSpacing() { return (east-west)/(columns-1); }

  /** Exact node access for contour extraction; retain closed tile endpoints. */
  public double latitudeAt(int row)
  {
    if(row<0 || row>=rows) throw new IndexOutOfBoundsException("DEM row");
    return row==rows-1?south:north-row*latitudeSpacing();
  }

  public double longitudeAt(int column)
  {
    if(column<0 || column>=columns) throw new IndexOutOfBoundsException("DEM column");
    return column==columns-1?east:west+column*longitudeSpacing();
  }

  public short sampleAt(int row,int column)
  {
    if(row<0 || row>=rows || column<0 || column>=columns)
      throw new IndexOutOfBoundsException("DEM node");
    return heights[row*columns+column];
  }


  @Override public double heightAt(int row,int column)
  {
    short value=sampleAt(row,column);
    return value==NO_DATA?Double.NaN:value;
  }

  public boolean contains(double latitude,double longitude)
  {
    return finite(latitude) && finite(longitude) &&
        latitude>=south && latitude<=north && longitude>=west && longitude<=east;
  }

  private static double gridIndex(double coordinate,int size)
  {
    double index=Math.max(0,Math.min(size-1,coordinate));
    double nearest=Math.rint(index);
    // Compensate floating-point coordinate conversion at exact grid nodes.
    return Math.abs(index-nearest)<=1e-9?nearest:index;
  }

  /**
   * Bilinear interpolation. An invalid node with positive weight makes the
   * result unknown. A node with zero weight is not required (edges/vertices).
   */
  public double height(double latitude,double longitude)
  {
    if(!contains(latitude,longitude)) return Double.NaN;
    double y=gridIndex((north-latitude)/(north-south)*(rows-1),rows);
    double x=gridIndex((longitude-west)/(east-west)*(columns-1),columns);
    int r=Math.min((int)Math.floor(y),rows-2);
    int c=Math.min((int)Math.floor(x),columns-2);
    double fy=y-r,fx=x-c;
    double a=weighted(heights[r*columns+c],(1-fy)*(1-fx));
    double b=weighted(heights[r*columns+c+1],(1-fy)*fx);
    double d=weighted(heights[(r+1)*columns+c],fy*(1-fx));
    double e=weighted(heights[(r+1)*columns+c+1],fy*fx);
    return a+b+d+e;
  }

  private static double weighted(short height,double weight)
  {
    if(weight==0) return 0;
    return height==NO_DATA?Double.NaN:height*weight;
  }
}
