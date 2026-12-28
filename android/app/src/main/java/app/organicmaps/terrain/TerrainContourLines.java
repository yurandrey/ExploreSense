package app.organicmaps.terrain;

import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;

/** Geometry preparation for a renderer. Caller supplies segments from one
 * consistent height surface and contour interval. No snapping across voids,
 * projection seam merging, simplification or screen-space collision tests. */
public final class TerrainContourLines
{
  public static final int MAX_EDGES=TerrainContours.MAX_SEGMENTS;
  public static final int MAX_CANDIDATES=50000;
  private TerrainContourLines() {}

  public record Step(TerrainContours.Segment segment,boolean forward)
  {
    public TerrainContours.Point from() { return forward?segment.from():segment.to(); }
    public TerrainContours.Point to() { return forward?segment.to():segment.from(); }
  }

  public record Path(int elevationMeters,List<Step> steps,boolean closed)
  {
    public Path { steps=List.copyOf(steps); }
  }

  public record Label(int elevationMeters,TerrainContours.Point point,double tangentDegrees) {}
  public record Marks(List<Label> labels,List<TerrainContours.Hachure> hachures)
  {
    public Marks { labels=List.copyOf(labels);hachures=List.copyOf(hachures); }
  }

  private static final Comparator<TerrainContours.Point> POINTS=Comparator
      .comparingDouble(TerrainContours.Point::latitude).thenComparingDouble(TerrainContours.Point::longitude);
  private record Key(int level,TerrainContours.Point a,TerrainContours.Point b) {}
  private static final Comparator<Key> KEYS=Comparator.comparingInt(Key::level)
      .thenComparing(Key::a,POINTS).thenComparing(Key::b,POINTS);
  private record Node(int level,TerrainContours.Point point) {}
  private static final Comparator<Node> NODES=Comparator.comparingInt(Node::level)
      .thenComparing(Node::point,POINTS);

  private static final class Edge
  {
    final TerrainContours.Segment segment;
    final Node a,b;
    boolean used;
    Edge(TerrainContours.Segment s)
    {
      segment=s;a=new Node(s.elevationMeters(),s.from());b=new Node(s.elevationMeters(),s.to());
    }
  }

  private static void check(BooleanSupplier stop) throws InterruptedIOException
  {
    if(Thread.currentThread().isInterrupted() || stop.getAsBoolean())
      throw new InterruptedIOException("Contour geometry preparation cancelled");
  }

  private static TerrainContours.Point checkedPoint(TerrainContours.Point p)
  {
    if(p==null || !(p.latitude()>=-90 && p.latitude()<=90) ||
        !(p.longitude()>=-180 && p.longitude()<=180))
      throw new IllegalArgumentException("Invalid contour endpoint");
    return new TerrainContours.Point(p.latitude()==0?0:p.latitude(),p.longitude()==0?0:p.longitude());
  }

  /** Exact endpoint and elevation matching only. Coincident edges are
   * deduplicated; conflicting downhill directions disable their marks.
   * End at degree != 2 rather than guessing which arm to follow at a junction.
   * Keep +180 and -180 separate for a future projection-aware renderer. */
  public static List<Path> stitch(List<TerrainContours.Segment> segments,BooleanSupplier stop)
      throws InterruptedIOException
  {
    if(segments==null || stop==null || segments.size()>MAX_EDGES)
      throw new IllegalArgumentException("Invalid contour stitching request");
    TreeMap<Key,TerrainContours.Segment> unique=new TreeMap<>(KEYS);
    for(var s:segments)
    {
      check(stop);
      if(s==null) throw new IllegalArgumentException("Missing contour segment");
      var a=checkedPoint(s.from());var b=checkedPoint(s.to());
      if(a.equals(b)) continue;
      if(Math.abs(a.longitude()-b.longitude())>180)
        throw new IllegalArgumentException("Contour segment crosses projection seam");
      boolean forward=POINTS.compare(a,b)<0;
      var key=new Key(s.elevationMeters(),forward?a:b,forward?b:a);
      var candidate=new TerrainContours.Segment(s.elevationMeters(),a,b,s.hachureEligible());
      var previous=unique.get(key);
      if(previous==null) unique.put(key,candidate);
      else if(!previous.hachureEligible() || !candidate.hachureEligible() ||
          !previous.from().equals(candidate.from()))
        unique.put(key,new TerrainContours.Segment(key.level,key.a,key.b,false));
    }
    Map<Node,List<Edge>> graph=new TreeMap<>(NODES);
    List<Edge> edges=new ArrayList<>(unique.size());
    for(var s:unique.values())
    {
      check(stop);
      Edge e=new Edge(s);edges.add(e);
      graph.computeIfAbsent(e.a,k->new ArrayList<>()).add(e);
      graph.computeIfAbsent(e.b,k->new ArrayList<>()).add(e);
    }
    List<Path> paths=new ArrayList<>();
    for(var entry:graph.entrySet())
    {
      check(stop);
      if(entry.getValue().size()==2) continue;
      for(var edge:entry.getValue())
        if(!edge.used) paths.add(walk(entry.getKey(),edge,graph,stop));
    }
    // Remaining components have degree two everywhere: closed rings.
    for(var edge:edges)
    {
      check(stop);
      if(!edge.used)
        paths.add(walk(NODES.compare(edge.a,edge.b)<=0?edge.a:edge.b,edge,graph,stop));
    }
    return List.copyOf(paths);
  }

  private static Path walk(Node start,Edge edge,Map<Node,List<Edge>> graph,BooleanSupplier stop)
      throws InterruptedIOException
  {
    Node at=start;
    List<Step> steps=new ArrayList<>();
    while(true)
    {
      check(stop);
      boolean forward=edge.a.equals(at);
      steps.add(new Step(edge.segment,forward));
      edge.used=true;
      at=forward?edge.b:edge.a;
      if(at.equals(start)) break;
      var incident=graph.get(at);
      if(incident.size()!=2) break;
      edge=incident.get(0).used?incident.get(1):incident.get(0);
      if(edge.used) break;
    }
    return new Path(start.level,steps,at.equals(start));
  }

  private static double distance(TerrainContours.Point a,TerrainContours.Point b)
  {
    return TerrainGeometry.distance(new TerrainGeometry.Point(a.latitude(),a.longitude()),
        new TerrainGeometry.Point(b.latitude(),b.longitude()));
  }

  private static TerrainContours.Point interpolate(Step step,double f)
  {
    var a=step.from();var b=step.to();
    return new TerrainContours.Point(a.latitude()+f*(b.latitude()-a.latitude()),
        a.longitude()+f*(b.longitude()-a.longitude()));
  }

  private static double tangent(Step step,TerrainContours.Point p)
  {
    double phi=Math.toRadians(p.latitude()),sin=Math.sin(phi),e2=6.6943799901413165e-3;
    double w=Math.sqrt(1-e2*sin*sin);
    double east=(step.to().longitude()-step.from().longitude())*Math.cos(phi)/w;
    double north=(step.to().latitude()-step.from().latitude())*(1-e2)/(w*w*w);
    return (Math.toDegrees(Math.atan2(east,north))+360)%180;
  }

  private static int count(double length,double spacing,int remaining)
  {
    double n=Math.floor(length/spacing);
    if(n>remaining) throw new IllegalArgumentException("Contour mark budget exceeded");
    return (int)n;
  }

  /** Candidates equally spaced by approximate horizontal arc length, per
   * path, with half an interval at either end (also avoids ring seam crowding).
   * Label only elevations divisible by majorInterval; downhill marks may be
   * on every contour. Spacing is in metres, not screen pixels. Candidates
   * exactly at vertices are omitted. No collision/visibility guarantee.
   * Both candidate attempts and total input edges are bounded. */
  public static Marks place(List<Path> paths,int majorInterval,double labelSpacing,
      double markSpacing,double markLength,int limit,BooleanSupplier stop) throws InterruptedIOException
  {
    if(paths==null || stop==null || paths.size()>MAX_EDGES || majorInterval<1 ||
        !(labelSpacing>=1 && Double.isFinite(labelSpacing)) ||
        !(markSpacing>=1 && Double.isFinite(markSpacing)) ||
        !(markLength>0 && markLength<=1000) || limit<1 || limit>MAX_CANDIDATES)
      throw new IllegalArgumentException("Invalid contour mark request");
    List<Label> labels=new ArrayList<>();
    List<TerrainContours.Hachure> marks=new ArrayList<>();
    int edges=0,attempts=0;
    for(var path:paths)
    {
      check(stop);
      if(path==null || path.steps().isEmpty() || path.steps().size()>MAX_EDGES-edges)
        throw new IllegalArgumentException("Invalid contour path");
      int n=path.steps().size();edges+=n;
      double[] cumulative=new double[n+1];
      TerrainContours.Point previous=null;
      for(int i=0;i<n;i++)
      {
        check(stop);
        Step step=path.steps().get(i);
        if(step==null || step.segment()==null || step.segment().elevationMeters()!=path.elevationMeters())
          throw new IllegalArgumentException("Invalid contour step");
        var a=checkedPoint(step.from());var b=checkedPoint(step.to());
        if(previous!=null && !previous.equals(a) || Math.abs(a.longitude()-b.longitude())>180)
          throw new IllegalArgumentException("Disconnected contour path");
        double length=distance(a,b);
        if(!(length>0)) throw new IllegalArgumentException("Degenerate contour step");
        cumulative[i+1]=cumulative[i]+length;previous=b;
      }
      if(path.closed()!=previous.equals(path.steps().get(0).from()))
        throw new IllegalArgumentException("Invalid contour closure");
      double length=cumulative[n];
      int labelCount=path.elevationMeters()%majorInterval==0?count(length,labelSpacing,limit-attempts):0;
      attempts+=labelCount;
      int markCount=count(length,markSpacing,limit-attempts);
      attempts+=markCount;
      for(int kind=0;kind<2;kind++)
      {
        int count=kind==0?labelCount:markCount;
        int edge=0;
        for(int i=0;i<count;i++)
        {
          check(stop);
          double d=length*((i+.5)/count);
          while(edge+1<n && cumulative[edge+1]<=d) edge++;
          double f=(d-cumulative[edge])/(cumulative[edge+1]-cumulative[edge]);
          if(!(f>1e-10 && f<1-1e-10)) continue;
          Step step=path.steps().get(edge);
          if(kind==0)
          {
            var p=interpolate(step,f);
            if(Math.abs(p.latitude())<90)
              labels.add(new Label(path.elevationMeters(),p,tangent(step,p)));
          }
          else TerrainContours.hachureAt(step.segment(),step.forward()?f:1-f,markLength)
              .ifPresent(marks::add);
        }
      }
    }
    check(stop);
    return new Marks(labels,marks);
  }
}
