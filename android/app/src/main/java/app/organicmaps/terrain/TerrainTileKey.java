package app.organicmaps.terrain;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Integer south-west corner of a closed one-degree grid. */
public record TerrainTileKey(int south,int west)
{
  private static final Pattern NAME=Pattern.compile("[NS][0-9]{2}[EW][0-9]{3}\\.HGT");

  public TerrainTileKey
  {
    if(south<-90 || south>89 || west<-180 || west>179)
      throw new IllegalArgumentException("Invalid tile corner");
  }

  public static double longitude(double longitude)
  {
    if(Double.isNaN(longitude) || Double.isInfinite(longitude) || longitude<-180 || longitude>180)
      throw new IllegalArgumentException("Invalid longitude");
    return longitude==180?-180:longitude;
  }

  public static TerrainTileKey at(double latitude,double longitude)
  {
    if(Double.isNaN(latitude) || Double.isInfinite(latitude) || latitude<-90 || latitude>90)
      throw new IllegalArgumentException("Invalid latitude");
    return new TerrainTileKey(Math.min(89,(int)Math.floor(latitude)),(int)Math.floor(longitude(longitude)));
  }

  public String fileName()
  {
    return String.format(Locale.ROOT,"%c%02d%c%03d.hgt",
        south<0?'S':'N',Math.abs(south),west<0?'W':'E',Math.abs(west));
  }

  /** Geographic tile identifier, independent of the stored raster format.
   * Keep the legacy canonical file-name parser strict. */
  public static TerrainTileKey parseCoordinateId(String id)
  {
    if(id==null || !id.toUpperCase(Locale.ROOT).matches("[NS][0-9]{2}[EW][0-9]{3}"))
      throw new IllegalArgumentException("Invalid tile coordinate ID");
    return parse(id+".hgt");
  }

  /** Accept letter case only; no paths or alternative zero coordinates. */
  public static TerrainTileKey parse(String name)
  {
    if(name==null) throw new IllegalArgumentException("Missing tile name");
    String upper=name.toUpperCase(Locale.ROOT);
    if(!NAME.matcher(upper).matches()) throw new IllegalArgumentException("Invalid HGT tile name");
    int lat=Integer.parseInt(upper.substring(1,3));
    int lon=Integer.parseInt(upper.substring(4,7));
    TerrainTileKey key=new TerrainTileKey(upper.charAt(0)=='S'?-lat:lat,upper.charAt(3)=='W'?-lon:lon);
    if(!key.fileName().toUpperCase(Locale.ROOT).equals(upper))
      throw new IllegalArgumentException("Noncanonical tile name");
    return key;
  }

  /** Primary first. Only exact shared edges/vertices have alternate owners.
   * The west alternate wraps at the date line; no latitude wraps at poles. */
  public static List<TerrainTileKey> candidates(double latitude,double longitude)
  {
    TerrainTileKey primary=at(latitude,longitude);
    int s=primary.south,w=primary.west;
    boolean southEdge=latitude==s && s>-90;
    boolean westEdge=longitude(longitude)==w;
    int previousWest=w==-180?179:w-1;
    List<TerrainTileKey> result=new ArrayList<>(4);
    result.add(primary);
    if(southEdge) result.add(new TerrainTileKey(s-1,w));
    if(westEdge) result.add(new TerrainTileKey(s,previousWest));
    if(southEdge && westEdge) result.add(new TerrainTileKey(s-1,previousWest));
    return List.copyOf(result);
  }

  public double longitudeInside(double longitude)
  {
    double normalized=longitude(longitude);
    return west==179 && normalized==-180?180:normalized;
  }
}
