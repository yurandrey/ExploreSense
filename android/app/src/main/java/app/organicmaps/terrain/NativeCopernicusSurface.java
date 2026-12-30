// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import app.organicmaps.sdk.terrain.NativeTerrain;
import java.io.File;
import java.io.IOException;

/** Explicit native-backed TerrainSurface for worker calculations. Do not
 * open a dataset while legacy Java mutation is possible. Production catalog
 * selection is deliberately unchanged until ownership is unified. */
public final class NativeCopernicusSurface implements TerrainSurface,AutoCloseable
{
  private final NativeTerrain.Surface nativeSurface;
  private final Info info;
  public NativeCopernicusSurface(File root,long cacheBytes) throws IOException
  {
    var opened=NativeTerrain.openSurface(root,cacheBytes);
    try
    {
      var m=opened.info();
      var s=m.nominalSpacing();
      info=new Info(m.dataset(),m.release(),TerrainGrid.Datum.EGM2008,m.attribution(),
          s.latitudeDegrees(),s.longitudeDegrees());
      nativeSurface=opened;
    }
    catch(RuntimeException | Error failure)
    {
      opened.close();
      throw failure;
    }
  }
  @Override public Info info() { return info; }
  @Override public Spacing spacingAt(TerrainGeometry.Point point)
  {
    if(point==null) throw new IllegalArgumentException("Missing point");
    try
    {
      var s=nativeSurface.spacingAt(point.latitude(),point.longitude());
      return new Spacing(s.latitudeDegrees(),s.longitudeDegrees());
    }
    catch(IOException failure)
    {
      // Existing TerrainSurface spacing contract does not declare IOException.
      throw new java.io.UncheckedIOException(failure);
    }
  }
  @Override public Reading elevation(TerrainGeometry.Point point) throws IOException
  {
    if(point==null) throw new IllegalArgumentException("Missing point");
    var value=nativeSurface.elevation(point.latitude(),point.longitude());
    return new Reading(switch(value.status())
    {
      case AVAILABLE -> Status.AVAILABLE;
      case NO_DATA -> Status.NO_DATA;
      case NO_TILE -> Status.NO_TILE;
    },value.heightMeters());
  }
  public void verifyAll() throws IOException { nativeSurface.verifyAll(); }
  @Override public void close() { nativeSurface.close(); }
}
