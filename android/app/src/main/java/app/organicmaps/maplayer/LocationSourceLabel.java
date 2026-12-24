package app.organicmaps.maplayer;

import android.content.Context;
import app.organicmaps.R;

/** The fused provider does not reveal whether a particular fix used satellites. */
public final class LocationSourceLabel
{
  private LocationSourceLabel() {}

  public static String describe(Context context, String provider)
  {
    if (provider == null || provider.isEmpty()) return "—";
    return switch (provider)
    {
    case "gps" -> context.getString(R.string.es_source_gnss);
    case "network" -> context.getString(R.string.es_source_network);
    case "fused" -> context.getString(R.string.es_source_fused);
    case "external_gnss" -> context.getString(R.string.es_source_external);
    case "passive" -> context.getString(R.string.es_source_passive);
    default -> provider;
    };
  }
}
