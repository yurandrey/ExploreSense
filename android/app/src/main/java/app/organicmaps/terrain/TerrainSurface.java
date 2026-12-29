package app.organicmaps.terrain;

import java.io.IOException;

/** One selected height surface with fixed provenance for a calculation.
 * Call off the UI thread. Implementations must not acquire data implicitly.
 * A caller must keep the selected dataset unchanged for a calculation. */
public interface TerrainSurface
{
  record Info(String dataset,String release,TerrainGrid.Datum datum,String attribution,
      double latitudeSpacingDegrees,double longitudeSpacingDegrees)
  {
    public Info
    {
      if(dataset==null || dataset.trim().isEmpty() || release==null || release.trim().isEmpty() ||
          datum==null || attribution==null || !validSpacing(latitudeSpacingDegrees) ||
          !validSpacing(longitudeSpacingDegrees))
        throw new IllegalArgumentException("Invalid terrain provenance");
    }

    private static boolean validSpacing(double value)
    { return value>0 && value<=180; }
  }

  enum Status { AVAILABLE, NO_DATA, NO_TILE }

  record Reading(Status status,double heightMeters)
  {
    public Reading
    {
      if(status==null || (status==Status.AVAILABLE?
          Double.isNaN(heightMeters) || Double.isInfinite(heightMeters):
          !Double.isNaN(heightMeters)))
        throw new IllegalArgumentException("Invalid terrain reading");
    }
    public boolean available() { return status==Status.AVAILABLE; }
  }

  record Spacing(double latitudeDegrees,double longitudeDegrees)
  {
    public Spacing
    {
      if(!(latitudeDegrees>0 && latitudeDegrees<=180) ||
          !(longitudeDegrees>0 && longitudeDegrees<=180))
        throw new IllegalArgumentException("Invalid terrain spacing");
    }
  }

  /** Nominal source metadata, not necessarily native spacing everywhere. */
  Info info();

  /** Angular stencil spacing at a point. Variable-width sources may use
   * a conservative coarser spacing across a latitude-band boundary. */
  default Spacing spacingAt(TerrainGeometry.Point point)
  {
    if(point==null) throw new IllegalArgumentException("Missing terrain point");
    var info=info();
    return new Spacing(info.latitudeSpacingDegrees(),info.longitudeSpacingDegrees());
  }
  Reading elevation(TerrainGeometry.Point point) throws IOException;
}
