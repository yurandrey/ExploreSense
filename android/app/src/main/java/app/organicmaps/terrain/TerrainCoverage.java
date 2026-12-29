package app.organicmaps.terrain;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.ToLongFunction;

/** Presence-only inventory planning, never provider discovery or a download.
 * Conservative tile-level halos can overestimate the data needed by a query. */
public final class TerrainCoverage
{
  private TerrainCoverage() {}
  public enum Purpose { INTERIOR, INTERPOLATION, DERIVATIVES }

  public record Plan(List<TerrainTileKey> primary,List<TerrainTileKey> halo,
      List<TerrainTileKey> missingPrimary,List<TerrainTileKey> missingHalo,
      long missingRecordBytes,long remainingBudget,int interruptedImports)
  {
    public Plan
    {
      primary=List.copyOf(primary);halo=List.copyOf(halo);
      missingPrimary=List.copyOf(missingPrimary);missingHalo=List.copyOf(missingHalo);
    }
    public boolean fitsBudget() { return missingRecordBytes<=remainingBudget; }
    public boolean recordsPresent() { return missingPrimary.isEmpty() && missingHalo.isEmpty(); }
    public boolean canImport() { return fitsBudget() && interruptedImports==0; }
  }

  private static void add(Set<TerrainTileKey> set,int s,int w)
  {
    if(s>=-90 && s<=89)
      set.add(new TerrainTileKey(s,Math.floorMod(w+180,360)-180));
  }

  static Plan calculate(TerrainRegion region,boolean cropped,Purpose purpose,
      List<TerrainTileKey> installed,ToLongFunction<TerrainTileKey> recordBytes,
      long remainingBudget,int interrupted)
  {
    if(region==null) throw new IllegalArgumentException("Missing terrain region");
    return calculate(List.of(region),cropped,purpose,installed,recordBytes,remainingBudget,interrupted);
  }

  /** Union independent map-leaf envelopes before adding halos. No giant
   * bounding rectangle across disjoint regions, no duplicated records. */
  static Plan calculate(List<TerrainRegion> regions,boolean cropped,Purpose purpose,
      List<TerrainTileKey> installed,ToLongFunction<TerrainTileKey> recordBytes,
      long remainingBudget,int interrupted)
  {
    if(regions==null || regions.isEmpty() || regions.size()>512 ||
        purpose==null || installed==null || recordBytes==null || remainingBudget<0 || interrupted<0)
      throw new IllegalArgumentException("Invalid coverage request");
    Set<TerrainTileKey> unique=new HashSet<>();
    boolean northPole=false,southPole=false;
    for(var region:regions)
    {
      if(region==null) throw new IllegalArgumentException("Missing terrain region");
      unique.addAll(region.tiles());
      northPole|=region.north()==90;southPole|=region.south()==-90;
    }
    List<TerrainTileKey> primary=new ArrayList<>(unique);
    primary.sort(java.util.Comparator.comparingInt(TerrainTileKey::south)
        .thenComparingInt(TerrainTileKey::west));
    Set<TerrainTileKey> required=new HashSet<>(primary);
    if(purpose!=Purpose.INTERIOR)
    {
      for(var key:primary)
      {
        if(purpose==Purpose.DERIVATIVES)
        {
          for(int ds=-1;ds<=1;ds++)
            for(int dw=-1;dw<=1;dw++)
              add(required,key.south()+ds,key.west()+dw);
        }
        else if(cropped)
        {
          add(required,key.south(),key.west()+1);
          add(required,key.south()-1,key.west());
          add(required,key.south()-1,key.west()+1);
        }
      }
      // Exact polar points use canonical longitude zero. The cropped
      // global south row is absent regardless of installed records.
      if(northPole) add(required,89,0);
      if(southPole && !cropped) add(required,-90,0);
    }
    required.removeAll(primary);
    List<TerrainTileKey> halo=new ArrayList<>(required);
    halo.sort(java.util.Comparator.comparingInt(TerrainTileKey::south)
        .thenComparingInt(TerrainTileKey::west));
    Set<TerrainTileKey> present=new HashSet<>(installed);
    List<TerrainTileKey> missingPrimary=new ArrayList<>(),missingHalo=new ArrayList<>();
    long bytes=0;
    for(var key:primary)
      if(!present.contains(key)) { missingPrimary.add(key);bytes+=recordBytes.applyAsLong(key); }
    for(var key:halo)
      if(!present.contains(key)) { missingHalo.add(key);bytes+=recordBytes.applyAsLong(key); }
    return new Plan(primary,halo,missingPrimary,missingHalo,bytes,remainingBudget,interrupted);
  }

  public static Plan plan(TerrainStore store,TerrainRegion region,Purpose purpose)
      throws java.io.IOException
  {
    if(store==null) throw new IllegalArgumentException("Missing terrain store");
    var c=store.coverage();
    return calculate(region,false,purpose,c.tiles(),k->store.tileRecordBytes(),
        c.budget()-c.recordBytes(),c.interruptedImports());
  }

  public static Plan plan(CopernicusStore store,TerrainRegion region,Purpose purpose)
      throws java.io.IOException
  {
    if(store==null) throw new IllegalArgumentException("Missing terrain store");
    var c=store.coverage();
    return calculate(region,store.description().layout()==CopernicusStore.Layout.CROPPED_COG,
        purpose,c.tiles(),store::tileRecordBytes,c.budget()-c.recordBytes(),c.interruptedImports());
  }
}
