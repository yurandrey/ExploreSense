package app.organicmaps.terrain;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Horizontal shortest-arc profile. Does not alter routes, tracks or data.
 * All work is synchronous and must run off the UI thread. */
public final class TerrainProfile
{
  public static final int MAX_SAMPLES=20000;
  private TerrainProfile() {}

  public enum Source { UNAVAILABLE, PRIMARY, FALLBACK }
  public record Sample(TerrainGeometry.Point point,double distanceMeters,TerrainSurface.Reading reading,Source source)
  {
    public Sample(TerrainGeometry.Point point,double distanceMeters,TerrainSurface.Reading reading)
    { this(point,distanceMeters,reading,reading.available()?Source.PRIMARY:Source.UNAVAILABLE); }
    public Sample
    {
      if(point==null || reading==null || source==null || !(distanceMeters>=0) ||
          !Double.isFinite(distanceMeters) || reading.available()==(source==Source.UNAVAILABLE))
        throw new IllegalArgumentException("Invalid profile sample");
    }
  }
  public record Statistics(double distanceMeters,double sampledKnownDistanceMeters,
      int availableSamples,int totalSamples,double minimumMeters,double maximumMeters,
      double knownAscentMeters,double knownDescentMeters,int fallbackSamples,int sourceTransitions,
      double transitionDistanceMeters)
  {
    public Statistics(double distanceMeters,double sampledKnownDistanceMeters,int availableSamples,int totalSamples,
        double minimumMeters,double maximumMeters,double knownAscentMeters,double knownDescentMeters)
    { this(distanceMeters,sampledKnownDistanceMeters,availableSamples,totalSamples,minimumMeters,maximumMeters,
        knownAscentMeters,knownDescentMeters,0,0,0); }
    /** Complete sampled coverage, not proof of continuous DEM coverage. */
    public boolean complete() { return availableSamples==totalSamples; }
    public boolean continuous() { return complete() && sourceTransitions==0; }
  }

  public record Result(TerrainSurface.Info source,double requestedMaxStepMeters,
      List<Sample> samples,Statistics statistics,TerrainSurface.Info fallbackSource)
  {
    public Result(TerrainSurface.Info source,double requestedMaxStepMeters,List<Sample> samples,Statistics statistics)
    { this(source,requestedMaxStepMeters,samples,statistics,null); }
    public Result { samples=List.copyOf(samples); }
  }

  private record Segment(TerrainGeometry.Arc arc,int intervals) {}
  public record Position(TerrainGeometry.Point point,double distanceMeters) {}

  private static void checkCancelled(BooleanSupplier cancelled) throws InterruptedIOException
  {
    if(Thread.currentThread().isInterrupted() || cancelled.getAsBoolean())
      throw new InterruptedIOException("Terrain profile cancelled");
  }

  /**
   * Includes the first point and each nonduplicate vertex. Subdivides each
   * segment into equal intervals no longer than maxStepMeters. Rejects
   * excessive work before any elevation lookup, instead of silently reducing
   * sampling density. No complete result is returned on cancellation or IO error.
   */
  public static Result calculate(TerrainSurface surface,List<TerrainGeometry.Point> vertices,
      double maxStepMeters,int sampleLimit,BooleanSupplier cancelled) throws IOException
  {
    if(surface==null) throw new IllegalArgumentException("Missing terrain surface");
    var positions=sampleGeometry(vertices,maxStepMeters,sampleLimit,cancelled);
    var info=surface.info();
    if(info==null) throw new IOException("Missing terrain source information");
    List<Sample> samples=new ArrayList<>(positions.size());
    for(var position:positions)
      append(surface,position.point(),position.distanceMeters(),cancelled,samples);
    checkCancelled(cancelled);
    if(!info.equals(surface.info())) throw new IOException("Terrain source changed during profile");
    return new Result(info,maxStepMeters,samples,statistics(samples));
  }

  /** Exact horizontal sample plan shared by profile computation and local
   * download review. No surface reads, provider discovery or network. */
  public static List<Position> sampleGeometry(List<TerrainGeometry.Point> vertices,
      double maxStepMeters,int sampleLimit,BooleanSupplier cancelled) throws IOException
  {
    if(vertices==null || vertices.isEmpty() || cancelled==null ||
        !(maxStepMeters>0) || Double.isInfinite(maxStepMeters) ||
        sampleLimit<1 || sampleLimit>MAX_SAMPLES || vertices.size()>MAX_SAMPLES)
      throw new IllegalArgumentException("Invalid terrain profile request");

    checkCancelled(cancelled);
    List<TerrainGeometry.Point> points=new ArrayList<>(vertices);
    List<Segment> segments=new ArrayList<>();
    int count=1;
    TerrainGeometry.Point previous=points.get(0);
    if(previous==null) throw new IllegalArgumentException("Missing profile point");
    for(int i=1;i<points.size();i++)
    {
      checkCancelled(cancelled);
      var next=points.get(i);
      var arc=new TerrainGeometry.Arc(previous,next);
      previous=next;
      double length=arc.distanceMeters();
      if(length==0) continue;
      double intervals=Math.max(1,Math.ceil(length/maxStepMeters));
      if(intervals>sampleLimit-count)
        throw new IllegalArgumentException("Terrain profile exceeds sample limit");
      count+=(int)intervals;
      segments.add(new Segment(arc,(int)intervals));
    }
    List<Position> result=new ArrayList<>(count);
    result.add(new Position(points.get(0),0));
    double distance=0;
    for(var segment:segments)
    {
      double length=segment.arc.distanceMeters();
      for(int i=1;i<=segment.intervals;i++)
      {
        checkCancelled(cancelled);
        double fraction=(double)i/segment.intervals;
        result.add(new Position(segment.arc.at(fraction),distance+length*fraction));
      }
      distance+=length;
    }
    checkCancelled(cancelled);
    return List.copyOf(result);
  }

  private static void append(TerrainSurface surface,TerrainGeometry.Point point,double distance,
      BooleanSupplier cancelled,List<Sample> samples) throws IOException
  {
    checkCancelled(cancelled);
    var reading=surface.elevation(point);
    checkCancelled(cancelled);
    if(reading==null) throw new IOException("Missing terrain reading");
    samples.add(new Sample(point,distance,reading));
  }

  private static Statistics statistics(List<Sample> samples) throws IOException
  {
    double min=Double.POSITIVE_INFINITY,max=Double.NEGATIVE_INFINITY;
    double ascent=0,descent=0,knownDistance=0;
    int known=0;
    Sample previous=null;
    for(var sample:samples)
    {
      if(sample.reading.available())
      {
        known++;
        double height=sample.reading.heightMeters();
        min=Math.min(min,height);
        max=Math.max(max,height);
        if(previous!=null && previous.reading.available())
        {
          double delta=height-previous.reading.heightMeters();
          ascent+=Math.max(0,delta);
          descent+=Math.max(0,-delta);
          knownDistance+=sample.distanceMeters-previous.distanceMeters;
        }
      }
      // Never bridge a missing sample with an invented height difference.
      previous=sample;
    }
    if(Double.isInfinite(ascent) || Double.isInfinite(descent))
      throw new IOException("Terrain elevation statistics overflow");
    if(known==0) min=max=Double.NaN;
    // Without a known interval, ascent/descent are undefined rather than zero.
    if(known==0 || knownDistance==0 && samples.size()>1) ascent=descent=Double.NaN;
    return new Statistics(samples.get(samples.size()-1).distanceMeters,knownDistance,
        known,samples.size(),min,max,ascent,descent);
  }
}
