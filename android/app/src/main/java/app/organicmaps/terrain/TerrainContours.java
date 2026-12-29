package app.organicmaps.terrain;

import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/** Local contour geometry. Each valid cell is split along NW--SE;
 * piecewise planar interpolation is deterministic, not bilinear marching squares.
 * No smoothing, cross-tile stitching, labels or rendering in this class. */
public final class TerrainContours
{
  public static final int MAX_CELLS=262144, MAX_SEGMENTS=200000;
  private static final double A=6378137.0,E2=6.6943799901413165e-3;
  private TerrainContours() {}

  /** Closed tile coordinates; +180 is intentionally not normalized. */
  public record Point(double latitude,double longitude) {}
  /** Oriented with lower terrain on the right, except an ambiguous exact-level edge. */
  public record Segment(int elevationMeters,Point from,Point to,boolean hachureEligible) {}
  public record Hachure(Point from,Point to) {}
  public record Result(TerrainGrid.Datum datum,int intervalMeters,int validCells,int missingCells,
      List<Segment> segments)
  {
    public Result { segments=List.copyOf(segments); }
  }
  /** Read-only regular node grid, NaN represents missing height. */
  public interface Grid
  {
    TerrainGrid.Datum datum();
    int rows();
    int columns();
    double latitudeAt(int row);
    double longitudeAt(int column);
    double heightAt(int row,int column);
  }
  private record Node(Point point,double height) {}
  private record Key(int level,Point a,Point b) {}

  private static int compare(Point a,Point b)
  {
    int c=Double.compare(a.latitude(),b.latitude());
    return c!=0?c:Double.compare(a.longitude(),b.longitude());
  }

  private static Node node(Grid grid,int r,int c)
  { return new Node(new Point(grid.latitudeAt(r),grid.longitudeAt(c)),grid.heightAt(r,c)); }

  private static Point crossing(Node a,Node b,int level)
  {
    if((a.height>=level)==(b.height>=level)) return null;
    // Canonical endpoint order makes shared-edge interpolation identical.
    if(compare(a.point,b.point)>0) { Node t=a;a=b;b=t; }
    if(a.height==level) return a.point;
    if(b.height==level) return b.point;
    double f=(level-a.height)/(b.height-a.height);
    return new Point(a.point.latitude+f*(b.point.latitude-a.point.latitude),
        a.point.longitude+f*(b.point.longitude-a.point.longitude));
  }

  private static void triangle(Node a,Node b,Node c,int level,List<Segment> out,
      HashSet<Key> seen,int limit)
  {
    Point p=crossing(a,b,level),q=crossing(b,c,level),r=crossing(c,a,level);
    if(p==null) { p=q;q=r; }
    else if(q==null) q=r;
    if(p==null || q==null || p.equals(q)) return;
    Point first=compare(p,q)<=0?p:q,second=first==p?q:p;
    Key key=new Key(level,first,second);
    if(seen.contains(key)) return;
    if(out.size()>=limit) throw new IllegalArgumentException("Contour segment limit exceeded");
    seen.add(key);

    Node low=a.height<level?a:b.height<level?b:c;
    double cross=(q.longitude-p.longitude)*(low.point.latitude-p.latitude)-
        (q.latitude-p.latitude)*(low.point.longitude-p.longitude);
    if(cross>0) { Point t=p;p=q;q=t; }
    // An exact-level triangle edge may be a ridge shared by two lower
    // triangles. Draw it once but never attach an ambiguous downhill mark.
    int equal=(a.height==level?1:0)+(b.height==level?1:0)+(c.height==level?1:0);
    out.add(new Segment(level,p,q,equal<2 && cross!=0));
  }

  private static void cancelled(BooleanSupplier stop) throws InterruptedIOException
  {
    if(Thread.currentThread().isInterrupted() || stop.getAsBoolean())
      throw new InterruptedIOException("Contour extraction cancelled");
  }

  /** Cell ranges are half-open; e.g. [0,rows-1) covers all cells.
   * Levels are integer multiples of interval, including negative values.
   * Equality belongs to the high side (min < level <= max); all-flat
   * cells emit no lines. Any missing corner skips the whole cell.
   * Budget errors/cancellation return no partial Result. */
  public static Result extract(Grid grid,int rowStart,int rowEnd,int colStart,int colEnd,
      int interval,int segmentLimit,BooleanSupplier stop) throws InterruptedIOException
  {
    if(grid==null || stop==null || interval<1 || interval>65535 ||
        segmentLimit<1 || segmentLimit>MAX_SEGMENTS ||
        rowStart<0 || rowEnd>grid.rows()-1 || rowStart>=rowEnd ||
        colStart<0 || colEnd>grid.columns()-1 || colStart>=colEnd ||
        (long)(rowEnd-rowStart)*(colEnd-colStart)>MAX_CELLS)
      throw new IllegalArgumentException("Invalid contour request");
    List<Segment> segments=new ArrayList<>();
    HashSet<Key> seen=new HashSet<>();
    int valid=0,missing=0;
    for(int row=rowStart;row<rowEnd;row++)
      for(int col=colStart;col<colEnd;col++)
      {
        cancelled(stop);
        Node a=node(grid,row,col),b=node(grid,row,col+1),
            c=node(grid,row+1,col+1),d=node(grid,row+1,col);
        if(Double.isNaN(a.height) || Double.isNaN(b.height) ||
            Double.isNaN(c.height) || Double.isNaN(d.height))
        { missing++;continue; }
        valid++;
        double min=Math.min(Math.min(a.height,b.height),Math.min(c.height,d.height));
        double max=Math.max(Math.max(a.height,b.height),Math.max(c.height,d.height));
        if(min < -100000 || max > 100000)
          throw new IllegalArgumentException("Unsupported contour elevation");
        int start=((int)Math.floor(min/interval)+1)*interval;
        for(int level=start;level<=max;level+=interval)
        {
          cancelled(stop);
          triangle(a,b,c,level,segments,seen,segmentLimit);
          triangle(a,c,d,level,segments,seen,segmentLimit);
        }
      }
    cancelled(stop);
    return new Result(grid.datum(),interval,valid,missing,segments);
  }

  /** Candidate mark at the segment midpoint, perpendicular in the local
   * WGS84 metric and pointing downhill. Renderer must choose spacing,
   * visibility and clipping; do not draw a mark for every small segment.
   * Reject ambiguous exact edges, poles or a mark crossing tile dateline. */
  public static Optional<Hachure> hachure(Segment segment,double lengthMeters)
  {
    return hachureAt(segment,0.5,lengthMeters);
  }

  /** Interior position on the original directed segment. Exact vertices
   * are omitted because adjacent segments may have different downhill normals. */
  public static Optional<Hachure> hachureAt(Segment segment,double fraction,double lengthMeters)
  {
    if(segment==null || !(lengthMeters>0 && lengthMeters<=1000) ||
        !(fraction>=0 && fraction<=1))
      throw new IllegalArgumentException("Invalid hachure");
    if(!segment.hachureEligible || fraction==0 || fraction==1) return Optional.empty();
    Point a=segment.from,b=segment.to;
    double lat=a.latitude+fraction*(b.latitude-a.latitude),
        lon=a.longitude+fraction*(b.longitude-a.longitude);
    double phi=Math.toRadians(lat),sin=Math.sin(phi),w=Math.sqrt(1-E2*sin*sin);
    double east=A/w*Math.cos(phi)*Math.PI/180,north=A*(1-E2)/(w*w*w)*Math.PI/180;
    if(Math.abs(lat)>=90 || !(east>0 && north>0)) return Optional.empty();
    double dx=(b.longitude-a.longitude)*east,dy=(b.latitude-a.latitude)*north;
    double distance=Math.hypot(dx,dy);
    if(!(distance>0) || Double.isInfinite(distance)) return Optional.empty();
    double endLat=lat-dx/distance*lengthMeters/north;
    double endLon=lon+dy/distance*lengthMeters/east;
    if(!(endLat>=-90 && endLat<=90 && endLon>=-180 && endLon<=180))
      return Optional.empty();
    return Optional.of(new Hachure(new Point(lat,lon),new Point(endLat,endLon)));
  }
}
