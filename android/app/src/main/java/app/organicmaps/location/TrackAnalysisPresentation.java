package app.organicmaps.location;

import android.content.Context;
import app.organicmaps.R;
import app.organicmaps.sdk.location.TrackRecorder;
import app.organicmaps.sdk.util.StringUtils;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import java.text.NumberFormat;

/** Derived from stored geometry; explicit rest metadata stays independent. */
public final class TrackAnalysisPresentation
{
  private static String time(Context c,double seconds)
  {
    if (!(seconds >= 0) || !Double.isFinite(seconds)) return c.getString(R.string.es_track_rest_unknown);
    long s = (long)seconds;
    return c.getString(R.string.es_track_rest_duration,s/3600,s/60%60,s%60);
  }

  private static String speed(Context c,double mps)
  {
    if (!(mps >= 0) || !Double.isFinite(mps)) return c.getString(R.string.es_track_analysis_unknown);
    var f = NumberFormat.getNumberInstance();
    f.setMaximumFractionDigits(2);
    return c.getString(R.string.es_track_analysis_kmh,f.format(mps*3.6));
  }

  public static void show(Context c,long trackId)
  {
    double[] a = TrackRecorder.nativeSavedTrackAnalysis(trackId);
    var dialog = new PaletteAlertDialogBuilder(c).setTitle(R.string.es_track_analysis)
        .setPositiveButton(android.R.string.ok,null);
    if (a == null || a.length != 12)
    {
      dialog.setMessage(R.string.es_track_analysis_unknown).show();
      return;
    }
    StringBuilder body = new StringBuilder(c.getString(R.string.es_track_analysis_geometry,
        (long)a[0],(long)a[1],StringUtils.nativeFormatDistance(a[4]).toString(c)));
    body.append("\n\n").append(c.getString(R.string.es_track_analysis_span,time(c,a[10])))
        .append("\n").append(c.getString(R.string.es_track_analysis_gaps,time(c,a[11])));
    boolean timed = a[3] > 0;
    body.append("\n\n").append(c.getString(R.string.es_track_analysis_coverage,(long)a[3],(long)a[2]))
        .append("\n").append(c.getString(R.string.es_track_analysis_recorded,time(c,timed?a[6]:-1)))
        .append("\n").append(c.getString(R.string.es_track_analysis_moving,time(c,timed?a[7]:-1)))
        .append("\n").append(c.getString(R.string.es_track_analysis_slow,time(c,timed?Math.max(0,a[6]-a[7]):-1)))
        .append("\n").append(c.getString(R.string.es_track_analysis_avg,speed(c,a[6]>0?a[5]/a[6]:-1)))
        .append("\n").append(c.getString(R.string.es_track_analysis_moving_avg,speed(c,a[7]>0?a[8]/a[7]:-1)))
        .append("\n").append(c.getString(R.string.es_track_analysis_max,speed(c,timed?a[9]:-1)));
    String rests = TrackRecorder.nativeSavedRestInfo(trackId);
    if (!rests.isEmpty())
      body.append("\n\n").append(TrackRestPresentation.summary(c,rests,false));
    body.append("\n\n").append(c.getString(R.string.es_track_analysis_help));
    dialog.setMessage(body.toString()).show();
  }

  private TrackAnalysisPresentation() {}
}
