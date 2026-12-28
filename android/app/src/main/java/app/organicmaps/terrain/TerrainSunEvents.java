package app.organicmaps.terrain;

import app.organicmaps.sdk.measurements.Astronomy;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Offline solar events against a sampled skyline. Keeps ordinary astronomy
 * unchanged. The fixed standard solar upper-limb/refraction offset is an
 * approximation, especially for elevated horizons or unusual atmosphere. */
public final class TerrainSunEvents
{
  private static final long MAX_DAY_MS=27*3600000L;
  private static final long STEP_MS=60000;
  private TerrainSunEvents() {}

  public enum State { ABOVE, BELOW, UNKNOWN }

  public record Result(TerrainHorizon.Result horizon,long startUtcMs,long endUtcMs,
      List<Long> rises,List<Long> sets,boolean complete,long aboveMs,int unknownEvaluations)
  {
    public Result { rises=List.copyOf(rises);sets=List.copyOf(sets); }
  }

  /** Approximate upper-limb visibility: geometric solar center altitude
   * minus terrain angle minus the ordinary SUN_HORIZON (-0.833 degrees).
   * Unknown azimuth or missing skyline is never treated as zero horizon. */
  public static State at(TerrainHorizon.Result horizon,long utcMs)
  {
    if(horizon==null) throw new IllegalArgumentException("Missing terrain horizon");
    var p=horizon.observer();
    var sun=Astronomy.position(Astronomy.Body.SUN,p.latitude(),p.longitude(),utcMs);
    if(Double.isNaN(sun.azimuthDeg)) return State.UNKNOWN;
    double angle=horizon.angleAt(sun.azimuthDeg);
    if(Double.isNaN(angle)) return State.UNKNOWN;
    return sun.altitudeDeg>=angle+Astronomy.SUN_HORIZON?State.ABOVE:State.BELOW;
  }

  private static final class Evaluator
  {
    final TerrainHorizon.Result horizon;
    final BooleanSupplier stop;
    int unknown;
    Evaluator(TerrainHorizon.Result horizon,BooleanSupplier stop)
    { this.horizon=horizon;this.stop=stop; }
    State read(long time) throws InterruptedIOException
    {
      TerrainVisibility.check(stop);
      State s=at(horizon,time);
      if(s==State.UNKNOWN) unknown++;
      return s;
    }
  }

  /** Minute brackets, crossings refined to one second. Multiple crossings
   * are retained. Events are only reported inside a known bracket; no
   * crossing is inferred across unknown samples. If any evaluated sample
   * is unknown, the daily total is undefined (-1) and the event list is
   * partial. The caller supplies local-day boundaries as UTC milliseconds.
   * Very short/grazing events between temporal samples may be missed. */
  public static Result calculate(TerrainHorizon.Result horizon,long start,long end,
      BooleanSupplier stop) throws InterruptedIOException
  {
    if(horizon==null || stop==null || end<=start || end-start<0 || end-start>MAX_DAY_MS)
      throw new IllegalArgumentException("Invalid solar event request");
    // Validate both ephemeris boundaries before searching.
    var p=horizon.observer();
    Astronomy.position(Astronomy.Body.SUN,p.latitude(),p.longitude(),start);
    Astronomy.position(Astronomy.Body.SUN,p.latitude(),p.longitude(),end);
    var eval=new Evaluator(horizon,stop);
    List<Long> rises=new ArrayList<>(),sets=new ArrayList<>();
    State previous=eval.read(start);
    long duration=0;
    for(long left=start;left<end;)
    {
      long right=Math.min(end,left+STEP_MS);
      State next=eval.read(right);
      if(previous!=State.UNKNOWN && next!=State.UNKNOWN)
      {
        if(previous==next)
        {
          if(previous==State.ABOVE) duration+=right-left;
        }
        else
        {
          long lo=left,hi=right;
          boolean valid=true;
          while(hi-lo>1000)
          {
            long mid=lo+(hi-lo)/2;
            State state=eval.read(mid);
            if(state==State.UNKNOWN) { valid=false;break; }
            if(state==previous) lo=mid;
            else hi=mid;
          }
          if(valid)
          {
            if(next==State.ABOVE)
            {
              if(hi<end) rises.add(hi);
              duration+=right-hi;
            }
            else
            {
              if(hi<end) sets.add(hi);
              duration+=hi-left;
            }
          }
        }
      }
      previous=next;
      left=right;
    }
    TerrainVisibility.check(stop);
    boolean complete=eval.unknown==0;
    return new Result(horizon,start,end,rises,sets,complete,complete?duration:-1,eval.unknown);
  }
}
