package app.organicmaps.terrain;

/** Spherical WGS84-coordinate geometry, using the IUGG mean Earth radius.
 * Distances are horizontal approximations, not ellipsoidal survey distances. */
public final class TerrainGeometry
{
  public static final double EARTH_RADIUS_METERS=6371008.8;
  private TerrainGeometry() {}

  public record Point(double latitude,double longitude)
  {
    public Point
    {
      TerrainTileKey.at(latitude,longitude);
      longitude=TerrainTileKey.longitude(longitude);
      if(Math.abs(latitude)==90) longitude=0;
      if(latitude==0) latitude=0;
      if(longitude==0) longitude=0;
    }
  }

  private record Vector(double x,double y,double z)
  {
    Vector cross(Vector b)
    { return new Vector(y*b.z-z*b.y,z*b.x-x*b.z,x*b.y-y*b.x); }
    double dot(Vector b) { return x*b.x+y*b.y+z*b.z; }
    double norm() { return Math.hypot(Math.hypot(x,y),z); }
    Vector scale(double n) { return new Vector(x*n,y*n,z*n); }
    Vector plus(Vector b) { return new Vector(x+b.x,y+b.y,z+b.z); }
  }

  private static Vector vector(Point p)
  {
    if(p.latitude()==90) return new Vector(0,0,1);
    if(p.latitude()==-90) return new Vector(0,0,-1);
    double lat=Math.toRadians(p.latitude()),lon=Math.toRadians(p.longitude());
    return new Vector(Math.cos(lat)*Math.cos(lon),Math.cos(lat)*Math.sin(lon),Math.sin(lat));
  }

  public static double distance(Point from,Point to)
  {
    if(from==null || to==null) throw new IllegalArgumentException("Missing point");
    Vector a=vector(from),b=vector(to);
    return EARTH_RADIUS_METERS*Math.atan2(a.cross(b).norm(),a.dot(b));
  }

  /** Destination along a spherical great circle, bearing clockwise from
   * true north. At exact poles a geographic initial bearing is undefined. */
  public static Point destination(Point origin,double bearingDegrees,double distanceMeters)
  {
    if(origin==null || Math.abs(origin.latitude())==90 ||
        !(bearingDegrees>=0 && bearingDegrees<=360) ||
        !(distanceMeters>=0 && distanceMeters<Math.PI*EARTH_RADIUS_METERS))
      throw new IllegalArgumentException("Invalid geographic destination");
    if(distanceMeters==0) return origin;
    double lat=Math.toRadians(origin.latitude()),lon=Math.toRadians(origin.longitude());
    double az=Math.toRadians(bearingDegrees==360?0:bearingDegrees);
    Vector north=new Vector(-Math.sin(lat)*Math.cos(lon),-Math.sin(lat)*Math.sin(lon),Math.cos(lat));
    Vector east=new Vector(-Math.sin(lon),Math.cos(lon),0);
    Vector direction=north.scale(Math.cos(az)).plus(east.scale(Math.sin(az)));
    double theta=distanceMeters/EARTH_RADIUS_METERS;
    Vector p=vector(origin).scale(Math.cos(theta)).plus(direction.scale(Math.sin(theta)));
    return new Point(Math.toDegrees(Math.atan2(p.z,Math.hypot(p.x,p.y))),
        Math.toDegrees(Math.atan2(p.y,p.x)));
  }

  /** Unique shortest arc. Antipodal or numerically ambiguous endpoints
   * require an intermediate point; do not choose an arbitrary hemisphere. */
  public static final class Arc
  {
    private final Point from,to;
    private final Vector start,tangent;
    private final double angle;

    public Arc(Point from,Point to)
    {
      if(from==null || to==null) throw new IllegalArgumentException("Missing point");
      this.from=from;this.to=to;
      start=vector(from);
      Vector end=vector(to),cross=start.cross(end);
      double sine=cross.norm(),cosine=start.dot(end);
      angle=Math.atan2(sine,cosine);
      if(cosine<0 && sine<1e-12)
        throw new IllegalArgumentException("Ambiguous antipodal arc");
      tangent=sine==0?new Vector(0,0,0):cross.scale(1/sine).cross(start);
    }

    public double distanceMeters() { return EARTH_RADIUS_METERS*angle; }

    public Point at(double fraction)
    {
      if(Double.isNaN(fraction) || fraction<0 || fraction>1)
        throw new IllegalArgumentException("Invalid arc fraction");
      if(fraction==0 || angle==0) return from;
      if(fraction==1) return to;
      double theta=angle*fraction;
      Vector p=start.scale(Math.cos(theta)).plus(tangent.scale(Math.sin(theta)));
      double lat=Math.toDegrees(Math.atan2(p.z,Math.hypot(p.x,p.y)));
      double lon=Math.toDegrees(Math.atan2(p.y,p.x));
      return new Point(lat,lon);
    }
  }
}
