package app.organicmaps.terrain;

import java.util.List;

/** Approximate geographic envelope of a local map viewport. Coordinates
 * are sampled by the caller; this is not a projection coverage proof. */
public final class TerrainMapRegion
{
  private TerrainMapRegion() {}
  public static final double MAX_SPAN=60;
  public static final int MAX_SAMPLES=64;

  /** Unwrap longitude around the actual map center, not Greenwich.
   * Reject broad/ambiguous or degenerate envelopes rather than silently
   * interpreting a world view as a small date-line rectangle. */
  public static TerrainRegion envelope(TerrainGeometry.Point center,List<TerrainGeometry.Point> samples)
  {
    if(center==null || samples==null || samples.size()<4 || samples.size()>MAX_SAMPLES)
      throw new IllegalArgumentException("Invalid map region samples");
    double south=center.latitude(),north=south,west=0,east=0;
    double westLon=center.longitude(),eastLon=center.longitude();
    for(var p:samples)
    {
      if(p==null) throw new IllegalArgumentException("Missing map region point");
      double delta=p.longitude()-center.longitude();
      if(delta>=180) delta-=360;
      if(delta< -180) delta+=360;
      if(delta<west) { west=delta;westLon=p.longitude(); }
      if(delta>east) { east=delta;eastLon=p.longitude(); }
      south=Math.min(south,p.latitude());north=Math.max(north,p.latitude());
    }
    if(!(north>south && east>west) || north-south>MAX_SPAN || east-west>MAX_SPAN)
      throw new IllegalArgumentException("Zoom in to select terrain data");
    // Round outward to six decimal places, not inward through a sample.
    south=Math.max(-90,Math.floor(south*1000000)/1000000);
    north=Math.min(90,Math.ceil(north*1000000)/1000000);
    // Round the original extrema, not a longitude reconstructed by
    // adding the unwrapped offset back to the center (round-off at seams).
    double w=Math.floor(westLon*1000000)/1000000;
    double e=Math.ceil(eastLon*1000000)/1000000;
    return new TerrainRegion(south,w,north,e);
  }
}
