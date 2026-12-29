// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.io.IOException;
import java.util.Optional;

/** Absolute heights must carry a vertical reference. Do not mix an
 * unknown MWM elevation, ellipsoid height and EGM2008 silently. */
public final class HeightReference
{
  public static final double MIN_OBSERVER_OFFSET=1.5;
  private HeightReference() {}

  public record Height(double meters,TerrainGrid.Datum datum)
  {
    public Height
    {
      if(!Double.isFinite(meters) || datum==null)
        throw new IllegalArgumentException("Invalid absolute height");
    }
  }

  public static Height normalize(Height input,TerrainGeometry.Point point,Egm2008Grid grid)
      throws IOException
  {
    if(input==null) throw new IllegalArgumentException("Missing height");
    return switch(input.datum())
    {
      case EGM2008 -> input;
      case WGS84_ELLIPSOID ->
      {
        if(grid==null) throw new IOException("EGM2008 model unavailable");
        if(point==null) throw new IllegalArgumentException("Missing GNSS position");
        yield new Height(grid.orthometricHeight(point,input.meters()),TerrainGrid.Datum.EGM2008);
      }
      case EGM96, UNKNOWN -> throw new IOException("Unconfirmed or unsupported vertical datum");
    };
  }

  public record Observer(double surfaceMeters,Double actualMeters,double effectiveMeters)
  {
    public double offsetMeters() { return effectiveMeters-surfaceMeters; }
    public boolean usedSurfaceFallback() { return actualMeters==null; }
    public boolean raised() { return actualMeters!=null && effectiveMeters>actualMeters; }
  }

  /** For terrain calculations only. Null actual means no reliable measured
   * or manually provided height. Do not modify the recorded actual height.
   * Missing DSM cannot provide a reliable terrain-relative observer offset. */
  public static Optional<Observer> observer(TerrainSurface.Info source,TerrainSurface.Reading surface,
      Height actual) throws IOException
  {
    if(source==null || surface==null) throw new IllegalArgumentException("Missing terrain reading");
    if(source.datum()!=TerrainGrid.Datum.EGM2008 ||
        actual!=null && actual.datum()!=TerrainGrid.Datum.EGM2008)
      throw new IOException("Observer heights require EGM2008");
    if(!surface.available()) return Optional.empty();
    double ground=surface.heightMeters();
    double floor=ground+MIN_OBSERVER_OFFSET;
    double effective=actual==null?floor:Math.max(actual.meters(),floor);
    return Optional.of(new Observer(ground,actual==null?null:actual.meters(),effective));
  }
}
