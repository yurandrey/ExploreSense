// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.io.IOException;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/** Production observer entry points. Legacy relative-offset kernels remain
 * available for numerical tests. All tools use the SAME sampled observer
 * surface and never change measured or manually entered absolute height. */
public final class TerrainObserverTools
{
  private TerrainObserverTools() {}

  public record Result<T>(TerrainSurface.Info source,TerrainSurface.Reading ground,
      Optional<HeightReference.Observer> observer,T calculation) {}

  private record Prepared(TerrainSurface source,TerrainSurface.Info info,
      TerrainSurface.Reading ground,Optional<HeightReference.Observer> observer)
  {
    double offset()
    {
      // The kernels return UNKNOWN when the cached observer sample is
      // unavailable. This placeholder never becomes an absolute height.
      return observer.map(HeightReference.Observer::offsetMeters)
          .orElse(HeightReference.MIN_OBSERVER_OFFSET);
    }

    <T> Result<T> finish(T value,BooleanSupplier stop) throws IOException
    {
      TerrainVisibility.check(stop);
      if(!info.equals(source.info())) throw new IOException("Terrain source changed during observer calculation");
      return new Result<>(info,ground,observer,value);
    }
  }

  private static Prepared prepare(TerrainSurface source,TerrainGeometry.Point point,
      HeightReference.Height actual,BooleanSupplier stop) throws IOException
  {
    if(source==null || point==null || stop==null)
      throw new IllegalArgumentException("Missing observer calculation input");
    TerrainVisibility.check(stop);
    var info=source.info();
    if(info==null || info.datum()!=TerrainGrid.Datum.EGM2008 ||
        actual!=null && actual.datum()!=TerrainGrid.Datum.EGM2008)
      throw new IOException("Observer calculation requires EGM2008");
    var ground=TerrainVisibility.read(source,point,stop);
    var observer=HeightReference.observer(info,ground,actual);
    if(observer.isPresent()) TerrainVisibility.requireOffset(observer.get().offsetMeters());
    if(!info.equals(source.info())) throw new IOException("Terrain source changed during observer preparation");
    // Prevent a second, possibly different, DSM height for the observer.
    TerrainSurface cached=new TerrainSurface()
    {
      @Override public Info info() { return source.info(); }
      @Override public Spacing spacingAt(TerrainGeometry.Point p) { return source.spacingAt(p); }
      @Override public Reading elevation(TerrainGeometry.Point p) throws IOException
      { return point.equals(p)?ground:source.elevation(p); }
    };
    return new Prepared(cached,info,ground,observer);
  }

  public static Result<TerrainVisibility.Result> visibility(TerrainSurface source,
      TerrainGeometry.Point point,HeightReference.Height actual,TerrainGeometry.Point target,
      double targetOffset,TerrainVisibility.Settings settings,BooleanSupplier stop) throws IOException
  {
    var p=prepare(source,point,actual,stop);
    return p.finish(TerrainVisibility.calculate(p.source(),point,target,p.offset(),targetOffset,settings,stop),stop);
  }

  public static Result<TerrainViewshed.Result> viewshed(TerrainSurface source,
      TerrainGeometry.Point point,HeightReference.Height actual,double targetOffset,
      TerrainViewshed.Settings settings,BooleanSupplier stop) throws IOException
  {
    var p=prepare(source,point,actual,stop);
    return p.finish(TerrainViewshed.calculate(p.source(),point,p.offset(),targetOffset,settings,stop),stop);
  }

  public static Result<TerrainHorizon.Result> horizon(TerrainSurface source,
      TerrainGeometry.Point point,HeightReference.Height actual,TerrainViewshed.Settings settings,
      BooleanSupplier stop) throws IOException
  {
    var p=prepare(source,point,actual,stop);
    return p.finish(TerrainHorizon.calculate(p.source(),point,p.offset(),settings,stop),stop);
  }

  public static Result<TerrainSunEvents.Result> sun(TerrainSurface source,
      TerrainGeometry.Point point,HeightReference.Height actual,TerrainViewshed.Settings settings,
      long start,long end,BooleanSupplier stop) throws IOException
  {
    var p=prepare(source,point,actual,stop);
    var horizon=TerrainHorizon.calculate(p.source(),point,p.offset(),settings,stop);
    return p.finish(TerrainSunEvents.calculate(horizon,start,end,stop),stop);
  }
}
