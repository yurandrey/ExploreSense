package app.organicmaps.location;

import android.content.Context;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.location.TrackRecorder;
import app.organicmaps.sdk.location.TrackRestStops;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Shared current/saved track stop list. No location subscriptions or background timers. */
public final class TrackRestPresentation
{
  private static long duration(TrackRestStops.Stop stop,boolean current)
  { return current && stop.isOpen()?TrackRecorder.currentRestDuration(stop.startUtcMs):stop.durationMs; }

  private static boolean estimated(TrackRestStops.Stop stop,boolean current)
  { return current && stop.isOpen()?TrackRecorder.currentRestEstimated(stop.startUtcMs):stop.estimated; }

  private static String time(Context context,long ms)
  {
    if (ms<0) return context.getString(R.string.es_track_rest_unknown);
    long seconds=ms/1000;
    return context.getString(R.string.es_track_rest_duration,seconds/3600,seconds/60%60,seconds%60);
  }

  private static String stopTime(Context context,TrackRestStops.Stop stop,boolean current)
  {
    long ms=duration(stop,current);
    String value=time(context,ms);
    return ms>=0 && estimated(stop,current)?context.getString(R.string.es_track_rest_estimate,value):value;
  }

  public static String summary(Context context,String encoded,boolean current)
  {
    try
    {
      List<TrackRestStops.Stop> stops=TrackRestStops.parse(encoded);
      long known=0; boolean partial=false,approximate=false;
      for (TrackRestStops.Stop stop:stops)
      {
        long ms=duration(stop,current);
        if (ms<0) partial=true;
        else
        {
          known=Long.MAX_VALUE-known<ms?Long.MAX_VALUE:known+ms;
          approximate|=estimated(stop,current);
        }
      }
      String value=time(context,known);
      if (partial && known==0) value=context.getString(R.string.es_track_rest_unknown);
      if (approximate) value=context.getString(R.string.es_track_rest_estimate,value);
      if (partial && known>0) value=context.getString(R.string.es_track_rest_partial,value);
      return context.getString(R.string.es_track_rest_summary,stops.size(),value);
    }
    catch (IllegalArgumentException ex) { return context.getString(R.string.es_track_rest_invalid); }
  }

  public static void show(Context context,String encoded,boolean current)
  {
    try
    {
      List<TrackRestStops.Stop> stops=TrackRestStops.parse(encoded);
      CharSequence[] rows=new CharSequence[stops.size()];
      for (int i=0;i<rows.length;i++)
        rows[i]=context.getString(R.string.es_track_rest_row,i+1,stopTime(context,stops.get(i),current));
      new PaletteAlertDialogBuilder(context).setTitle(summary(context,encoded,current))
          .setItems(rows,(dialog,which)->showStop(context,stops.get(which),which+1,current))
          .setNegativeButton(android.R.string.cancel,null).show();
    }
    catch (IllegalArgumentException ex)
    {
      new PaletteAlertDialogBuilder(context).setMessage(R.string.es_track_rest_invalid)
          .setPositiveButton(android.R.string.ok,null).show();
    }
  }

  private static void showStop(Context context,TrackRestStops.Stop stop,int number,boolean current)
  {
    DateFormat date=DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.MEDIUM);
    String message=context.getString(R.string.es_track_rest_since,date.format(new Date(stop.startUtcMs)));
    if (!stop.isOpen())
      message+="\n"+context.getString(R.string.es_track_rest_until,date.format(new Date(stop.endUtcMs)));
    message+="\n"+(stop.hasPosition()?context.getString(R.string.es_track_rest_anchor,
        String.format(Locale.ROOT,"%.6f, %.6f",stop.lat,stop.lon),date.format(new Date(stop.anchorUtcMs))):
        context.getString(R.string.es_track_rest_no_position));
    var builder=new PaletteAlertDialogBuilder(context)
        .setTitle(context.getString(R.string.es_track_rest_row,number,stopTime(context,stop,current)))
        .setMessage(message).setNegativeButton(android.R.string.cancel,null);
    if (stop.hasPosition())
      builder.setPositiveButton(R.string.es_track_rest_on_map,
          (dialog,which)->Framework.nativeZoomToPoint(stop.lat,stop.lon,17,true));
    builder.show();
  }

  private TrackRestPresentation() {}
}
