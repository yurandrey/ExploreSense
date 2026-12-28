package app.organicmaps.terrain;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/**
 * Positive-area geographic rectangle. West > east means crossing the date line.
 * Required tiles are those intersecting its interior with positive area.
 * Shared boundary sampling uses TerrainTileKey.candidates.
 */
public record TerrainRegion(double south,double west,double north,double east)
{
  public TerrainRegion
  {
    TerrainTileKey.at(south,west);
    TerrainTileKey.at(north,east);
    if(south>=north || west==east || west==180 && east==-180)
      throw new IllegalArgumentException("Empty terrain region");
  }

  private static void mark(boolean[] columns,double start,double end)
  {
    if(start>=end) return;
    for(int w=(int)Math.floor(start);w<(int)Math.ceil(end);w++)
      columns[w+180]=true;
  }

  /** At most 64,800 distinct keys, sorted by latitude then longitude. */
  public List<TerrainTileKey> tiles()
  {
    boolean[] columns=new boolean[360];
    if(west<east) mark(columns,west,east);
    else
    {
      mark(columns,west,180);
      mark(columns,-180,east);
    }
    List<TerrainTileKey> keys=new ArrayList<>();
    for(int s=(int)Math.floor(south);s<(int)Math.ceil(north);s++)
      for(int w=-180;w<180;w++)
        if(columns[w+180]) keys.add(new TerrainTileKey(s,w));
    return List.copyOf(keys);
  }

  public record Plan(List<TerrainTileKey> installed,List<TerrainTileKey> missing,
      long missingRecordBytes,long remainingBudget)
  {
    public Plan
    {
      installed=List.copyOf(installed);
      missing=List.copyOf(missing);
    }
    public boolean fitsBudget() { return missingRecordBytes<=remainingBudget; }
  }

  /** Presence only: a missing tile may not exist at the provider, and an
   * installed tile may contain voids. No download is requested. */
  public Plan plan(TerrainStore store) throws java.io.IOException
  {
    if(store==null) throw new IllegalArgumentException("Missing terrain store");
    var coverage=store.coverage();
    var present=new HashSet<>(coverage.tiles());
    List<TerrainTileKey> installed=new ArrayList<>(), missing=new ArrayList<>();
    for(var key:tiles())
      (present.contains(key)?installed:missing).add(key);
    long bytes=store.tileRecordBytes()*missing.size();
    return new Plan(installed,missing,bytes,coverage.budget()-coverage.recordBytes());
  }
}
