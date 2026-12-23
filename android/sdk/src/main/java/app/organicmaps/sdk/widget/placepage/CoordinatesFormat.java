package app.organicmaps.sdk.widget.placepage;

import app.organicmaps.sdk.Framework;

public enum CoordinatesFormat
{
  LatLonDMS(0, "DMS", false), // Latitude, Longitude in degrees minutes seconds format, comma separated
  LatLonDecimal(1, "DD", false), // Latitude, Longitude in decimal format, comma separated
  OLCFull(2, "OLC", false), // Open location code, full format
  OSMLink(3, "osm.org", false), // Link to the OSM. E.g. https://osm.org/go/xcXjyqQlq-?m=
  UTM(4, "UTM", true), // Universal Transverse Mercator
  MGRS(5, "MGRS", true), // Military Grid Reference System
  CoMapsLink(6, "comaps.at", false), // Existing link format, retained for sharing.
  LatLonDDM(7, "DDM", false),
  SK42Decimal(8, "SK-42", true),
  SK42GaussKruger(9, "GK / SK-42", true);

  private final int id;
  private final String label;
  private final boolean showLabel;

  CoordinatesFormat(int id, String label, boolean showLabel)
  {
    this.id = id;
    this.label = label;
    this.showLabel = showLabel;
  }

  public int getId()
  {
    return id;
  }

  public String getLabel()
  {
    return label;
  }

  public boolean showLabel()
  {
    return showLabel;
  }

  public static final String PREFERENCE_KEY = "coordinates_format";

  public boolean isLink()
  {
    return this == OSMLink || this == CoMapsLink;
  }

  /** The selected display format is numeric; links are still available separately. */
  public static CoordinatesFormat displayFromId(int id)
  {
    CoordinatesFormat format = fromId(id);
    return format.isLink() ? LatLonDecimal : format;
  }

  public String format(double lat, double lon, String name)
  {
    if (!ExploreCoordinates.valid(lat, lon))
      return null;
    return switch (this)
    {
      case LatLonDecimal -> ExploreCoordinates.decimal(lat, lon);
      case LatLonDDM -> ExploreCoordinates.decimalMinutes(lat, lon);
      case SK42Decimal -> ExploreCoordinates.sk42Decimal(lat, lon);
      case SK42GaussKruger -> ExploreCoordinates.gaussKrugerText(lat, lon);
      default -> Framework.nativeFormatLatLon(lat, lon, name, id);
    };
  }

  public String labeled(double lat, double lon, String name)
  {
    String value = format(lat, lon, name);
    return value == null ? null : (showLabel ? label + ": " + value : value);
  }

  public static CoordinatesFormat fromId(int id)
  {
    for (CoordinatesFormat cursor : CoordinatesFormat.values())
    {
      if (cursor.id == id)
        return cursor;
    }

    return LatLonDMS; // Default format is DMS
  }
}
