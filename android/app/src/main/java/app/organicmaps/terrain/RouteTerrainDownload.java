// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Local-only acquisition plan for the exact sampled route profile. This is
 * not a corridor-wide or continuous surface coverage guarantee. */
public final class RouteTerrainDownload
{
  private RouteTerrainDownload() {}
  public static final int MAX_OWNER_TILES=512;

  public static TerrainDownload.Provider providerForSelection(String selected)
  {
    for(var provider:TerrainDownload.Provider.values())
      if(provider.id().equals(selected)) return provider;
    return null;
  }

  public static TerrainDownload.Review prepare(TerrainCatalog catalog,String selected,
      TerrainDownload.Provider provider,List<TerrainGeometry.Point> vertices,BooleanSupplier stop)
      throws IOException
  {
    if(catalog==null || provider==null || stop==null)
      throw new IllegalArgumentException("Invalid route DEM review");
    if(selected!=null && providerForSelection(selected)!=provider)
      throw new IOException("Selected dataset does not match downloadable Copernicus source");
    var positions=TerrainProfile.sampleGeometry(vertices,provider.routeStepMeters(),
        TerrainProfile.MAX_SAMPLES,stop);
    if(!(positions.get(positions.size()-1).distanceMeters()>0))
      throw new IllegalArgumentException("Empty route geometry");
    var keys=new HashSet<TerrainTileKey>();
    for(var position:positions)
    {
      TerrainVisibility.check(stop);
      keys.addAll(CopernicusTerrainSource.croppedOwners(provider.product(),position.point()));
      if(keys.size()>MAX_OWNER_TILES) throw new IOException("Route DEM tile planning limit");
    }
    if(keys.isEmpty()) throw new IOException("No downloadable route sample owners");
    var sorted=new ArrayList<>(keys);
    sorted.sort(Comparator.comparingInt(TerrainTileKey::south).thenComparingInt(TerrainTileKey::west));
    var regions=new ArrayList<TerrainRegion>(sorted.size());
    for(var key:sorted)
      regions.add(new TerrainRegion(key.south(),key.west(),key.south()+1,key.west()+1));
    TerrainVisibility.check(stop);
    var review=TerrainDownload.prepare(catalog,provider,regions,TerrainDownload.DEFAULT_BUDGET,
        TerrainCoverage.Purpose.INTERIOR);
    // Persisted selected ID must resolve to the original dataset, not a
    // freshly created replacement with the same name.
    if(selected!=null && !review.existing())
      throw new IOException("Selected dataset unavailable");
    TerrainVisibility.check(stop);
    return review;
  }
}
