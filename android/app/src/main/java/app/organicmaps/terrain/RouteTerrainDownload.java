// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Local-only acquisition plans for either the exact sampled route profile
 * or a conservative continuous corridor. No provider discovery or network. */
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
    return prepare(catalog,selected,provider,vertices,0,stop);
  }

  /** Radius zero is the existing profile-only plan. Positive radius covers
   * every point of the continuous shortest-arc route, not just vertices. */
  public static TerrainDownload.Review prepare(TerrainCatalog catalog,String selected,
      TerrainDownload.Provider provider,List<TerrainGeometry.Point> vertices,double radiusMeters,
      BooleanSupplier stop) throws IOException
  {
    if(catalog==null || provider==null || stop==null ||
        !(radiusMeters>=0 && radiusMeters<=TerrainVisibility.MAX_DISTANCE_METERS))
      throw new IllegalArgumentException("Invalid route DEM review");
    if(selected!=null && providerForSelection(selected)!=provider)
      throw new IOException("Selected dataset does not match downloadable Copernicus source");
    if(radiusMeters>0)
      return review(catalog,selected,provider,RouteTerrainCorridor.tiles(vertices,radiusMeters,stop),
          TerrainCoverage.Purpose.INTERPOLATION,stop);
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
    return review(catalog,selected,provider,keys,TerrainCoverage.Purpose.INTERIOR,stop);
  }

  private static TerrainDownload.Review review(TerrainCatalog catalog,String selected,
      TerrainDownload.Provider provider,java.util.Collection<TerrainTileKey> keys,
      TerrainCoverage.Purpose purpose,BooleanSupplier stop) throws IOException
  {
    if(keys.isEmpty()) throw new IOException("No downloadable route tile owners");
    var sorted=new ArrayList<>(keys);
    sorted.sort(Comparator.comparingInt(TerrainTileKey::south).thenComparingInt(TerrainTileKey::west));
    var regions=new ArrayList<TerrainRegion>(sorted.size());
    for(var key:sorted)
      regions.add(new TerrainRegion(key.south(),key.west(),key.south()+1,key.west()+1));
    TerrainVisibility.check(stop);
    var review=TerrainDownload.prepare(catalog,provider,regions,TerrainDownload.DEFAULT_BUDGET,
        purpose);
    // Persisted selected ID must resolve to the original dataset, not a
    // freshly created replacement with the same name.
    if(selected!=null && !review.existing())
      throw new IOException("Selected dataset unavailable");
    TerrainVisibility.check(stop);
    return review;
  }
}
