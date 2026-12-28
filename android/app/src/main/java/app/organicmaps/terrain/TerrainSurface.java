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

  /** Nominal spacing in degrees; a future variable-resolution source may
   * need finer local spacing metadata. No datum conversion implied. */
  Info info();
  Reading elevation(TerrainGeometry.Point point) throws IOException;
}
