package app.organicmaps.settings;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import android.widget.TextView;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.core.location.GnssStatusCompat;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;
import app.organicmaps.R;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Local, bounded diagnostic charts. No persistent history. */
@Keep
public final class DiagnosticChartPreference extends Preference
{
  private static final long HISTORY_NS = 60_000_000_000L;
  private static final int CAPACITY = 601;
  private static final int MAX_CHANNELS = 4;
  private static final int MAX_BARS = 16;
  private static final int[] LIGHT_COLORS = {0xff2164ae,0xff18714a,0xffa64a11,0xff7541ac};
  private static final int[] DARK_COLORS = {0xff86bcff,0xff76dca3,0xffffb478,0xffd6b1ff};
  private final ArrayDeque<Sample> samples = new ArrayDeque<>();
  private GnssStatusCompat satellites;
  private long satelliteTime = -1;
  private boolean skyMode;
  private ChartView bound;

  private static final class Sample
  {
    final long time;
    final float[] values;
    Sample(long time, float[] values)
    {
      this.time = time;
      this.values = java.util.Arrays.copyOf(values, Math.min(MAX_CHANNELS, values.length));
    }
  }

  public DiagnosticChartPreference(Context context, AttributeSet attrs)
  {
    super(context, attrs);
    setLayoutResource(R.layout.preference_diagnostic_chart);
    setSelectable(false);
    setPersistent(false);
  }

  public void setSkyMode(boolean sky)
  {
    skyMode = sky;
    if(bound!=null)
    {
      bound.setContentDescription(getContext().getString(skyMode?R.string.es_diag_sky_chart:R.string.es_diag_history_chart));
      bound.requestLayout();
    }
    redraw();
  }

  public void offer(long time, float[] values)
  {
    if (time <= 0 || values.length == 0) return;
    if (!samples.isEmpty())
    {
      long dt = time - samples.peekLast().time;
      if (dt < 100_000_000L) return;
      if (samples.peekLast().values.length != Math.min(MAX_CHANNELS, values.length)) samples.clear();
    }
    int previousChannels=samples.isEmpty()?0:samples.peekLast().values.length;
    samples.addLast(new Sample(time, values));
    if(bound!=null && previousChannels!=samples.peekLast().values.length) bound.requestLayout();
    while (samples.size() > CAPACITY ||
        time - samples.peekFirst().time > HISTORY_NS) samples.removeFirst();
  }

  public void updateSatellites(GnssStatusCompat status, long time)
  {
    satellites = status;
    satelliteTime = time;
    redraw();
  }

  public void clear()
  {
    samples.clear();
    if(bound!=null) bound.requestLayout();
    satellites = null;
    satelliteTime = -1;
    redraw();
  }

  public void redraw()
  {
    if (bound != null) bound.invalidate();
  }

  public void releaseView() { bound = null; }

  @Override public void onBindViewHolder(@NonNull PreferenceViewHolder holder)
  {
    super.onBindViewHolder(holder);
    // AndroidX owns the item root ID. Find the dedicated child directly.
    View chart = holder.itemView.findViewById(R.id.es_diagnostic_chart);
    if (!(chart instanceof android.widget.FrameLayout container))
    {
      bound = null;
      android.util.Log.e("ESDiagnosticChart", "Missing diagnostic chart container");
      return;
    }
    container.removeAllViews();
    bound = new ChartView(getContext());
    container.addView(bound, new android.widget.FrameLayout.LayoutParams(
        android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
        android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
  }

  private final class ChartView extends View
  {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private final int ink;
    private final int[] colors;

    ChartView(Context context)
    {
      super(context);
      density = getResources().getDisplayMetrics().density;
      ink = new TextView(context).getCurrentTextColor();
      int surface=app.organicmaps.util.ThemeUtils.getColor(context,
          com.google.android.material.R.attr.colorSurfaceContainerLow);
      colors=androidx.core.graphics.ColorUtils.calculateLuminance(surface)<0.5?DARK_COLORS:LIGHT_COLORS;
      android.graphics.drawable.GradientDrawable background=new android.graphics.drawable.GradientDrawable();
      background.setColor(surface);
      background.setCornerRadius(dp(16));
      setBackground(background);
      setContentDescription(context.getString(skyMode ? R.string.es_diag_sky_chart : R.string.es_diag_history_chart));
    }

    private float dp(float value) { return value * density; }

    @Override protected void onMeasure(int widthSpec, int heightSpec)
    {
      int channels=samples.isEmpty()?1:samples.peekLast().values.length;
      setMeasuredDimension(MeasureSpec.getSize(widthSpec),
          resolveSize((int)dp(skyMode?440:Math.max(240,channels*92+50)),heightSpec));
    }

    private void label(Canvas c, String text, float x, float y, float size)
    {
      p.setStyle(Paint.Style.FILL);
      p.setColor(ink);
      p.setTextSize(dp(size));
      c.drawText(text, x, y, p);
    }

    private void grid(Canvas c, float x, float y, float x2, float y2)
    {
      p.setColor(ink);
      p.setAlpha(45);
      p.setStrokeWidth(dp(1));
      c.drawLine(x, y, x2, y2, p);
      p.setAlpha(255);
    }

    @Override protected void onDraw(Canvas c)
    {
      super.onDraw(c);
      if (getWidth() < dp(120)) return;
      long now = SystemClock.elapsedRealtimeNanos();
      if (skyMode) drawSky(c, now);
      else drawHistory(c, now);
    }

    private void drawSky(Canvas c, long now)
    {
      float w = getWidth(), x = w / 2, y = dp(124);
      float r = Math.min(w / 2 - dp(28), dp(96));
      if (r <= 0) return;
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(dp(1));
      p.setColor(ink);
      p.setAlpha(70);
      for (int i = 1; i <= 3; i++) c.drawCircle(x, y, r * i / 3, p);
      p.setAlpha(255);
      p.setStyle(Paint.Style.FILL);
      grid(c, x-r, y, x+r, y);
      grid(c, x, y-r, x, y+r);
      label(c, "N", x-dp(4), y-r-dp(7), 12);
      label(c, "S", x-dp(4), y+r+dp(14), 12);
      label(c, "W", x-r-dp(18), y+dp(4), 12);
      label(c, "E", x+r+dp(7), y+dp(4), 12);
      boolean fresh = satellites != null && satelliteTime > 0 && now >= satelliteTime &&
          now-satelliteTime <= 10_000_000_000L;
      if (!fresh)
      {
        label(c, getContext().getString(R.string.es_diag_chart_wait), dp(12), dp(260), 12);
        return;
      }
      List<Integer> order = new ArrayList<>();
      for (int i = 0; i < satellites.getSatelliteCount(); i++)
      {
        float elevation = satellites.getElevationDegrees(i), azimuth = satellites.getAzimuthDegrees(i);
        if (elevation >= 0 && elevation <= 90 && azimuth >= 0 && azimuth <= 360)
        {
          double a = Math.toRadians(azimuth);
          float d = r * (90-elevation) / 90;
          float sx = x + d * (float) Math.sin(a), sy = y - d * (float) Math.cos(a);
          p.setColor(color(satellites.getConstellationType(i)));
          p.setStrokeWidth(dp(2));
          p.setStyle(satellites.usedInFix(i) ? Paint.Style.FILL : Paint.Style.STROKE);
          c.drawCircle(sx, sy, dp(4), p);
          label(c, svLabel(satellites, i), sx+dp(5), sy-dp(3), 9);
        }
        float cn = satellites.getCn0DbHz(i);
        if (cn >= 0 && !Float.isInfinite(cn)) order.add(i);
      }
      java.util.Collections.sort(order, (a,b) -> Float.compare(satellites.getCn0DbHz(b), satellites.getCn0DbHz(a)));
      int n = Math.min(MAX_BARS, order.size());
      label(c, getContext().getString(R.string.es_diag_chart_cn0, n, order.size()), dp(12), dp(260), 12);
      float left = dp(30), right = w-dp(8), top=dp(278), bottom=dp(395);
      for (int v = 0; v <= 60; v += 20)
      {
        float yy = bottom-(bottom-top)*v/60;
        grid(c,left,yy,right,yy);
        label(c,Integer.toString(v),dp(4),yy-dp(2),10);
      }
      if (n == 0) return;
      float step=(right-left)/n;
      for (int k=0;k<n;k++)
      {
        int i=order.get(k);
        float xx=left+k*step, cn=Math.min(60,satellites.getCn0DbHz(i));
        p.setColor(color(satellites.getConstellationType(i)));
        p.setStyle(satellites.usedInFix(i) ? Paint.Style.FILL : Paint.Style.STROKE);
        c.drawRect(xx+step*.18f,bottom-(bottom-top)*cn/60,xx+step*.82f,bottom,p);
        c.save();
        c.translate(xx+step*.55f,bottom+dp(5));
        c.rotate(70);
        label(c,svLabel(satellites,i),0,0,9);
        c.restore();
      }
    }

    private void drawHistory(Canvas c, long now)
    {
      while (!samples.isEmpty() && (now < samples.peekFirst().time ||
          now-samples.peekFirst().time > HISTORY_NS)) samples.removeFirst();
      label(c,getContext().getString(R.string.es_diag_history_chart),dp(12),dp(18),12);
      if (samples.isEmpty())
      {
        label(c,getContext().getString(R.string.es_diag_chart_wait),dp(12),dp(44),12);
        return;
      }
      int channels=samples.peekLast().values.length;
      float left=dp(60), right=getWidth()-dp(12), section=(getHeight()-dp(50))/channels;
      long start=now-HISTORY_NS;
      for (int axis=0;axis<channels;axis++)
      {
        float top=dp(29)+axis*section, bottom=top+section-dp(12);
        float min=Float.POSITIVE_INFINITY,max=Float.NEGATIVE_INFINITY;
        for (Sample sample:samples)
        {
          float value=sample.values[axis];
          if (Float.isNaN(value)||Float.isInfinite(value)) continue;
          min=Math.min(min,value); max=Math.max(max,value);
        }
        label(c,"#"+(axis+1),dp(5),top+dp(10),10);
        if (min>max) continue;
        label(c,String.format(Locale.getDefault(),"%.3g",max),dp(5),top+dp(22),9);
        label(c,String.format(Locale.getDefault(),"%.3g",min),dp(5),bottom,9);
        grid(c,left,top,right,top);
        grid(c,left,bottom,right,bottom);
        double range=(double)max-min;
        float px=0,py=0;
        long previousTime=0;
        for (Sample sample:samples)
        {
          float value=sample.values[axis];
          if (Float.isNaN(value)||Float.isInfinite(value)) { previousTime=0; continue; }
          float xx=left+(right-left)*(float)((sample.time-start)/(double)HISTORY_NS);
          float yy=range==0?(top+bottom)/2:bottom-(bottom-top)*(float)((value-min)/range);
          p.setColor(colors[axis]); p.setStrokeWidth(dp(2)); p.setStyle(Paint.Style.FILL);
          if (previousTime>0 && sample.time-previousTime<=2_000_000_000L) c.drawLine(px,py,xx,yy,p);
          else c.drawCircle(xx,yy,dp(2),p);
          px=xx; py=yy; previousTime=sample.time;
        }
      }
      label(c,"−60 s",left,getHeight()-dp(9),10);
      label(c,"0 s",right-dp(17),getHeight()-dp(9),10);
    }

    private int color(int constellation)
    {
      return switch (constellation)
      {
        case 1 -> colors[0];
        case 3 -> colors[2];
        case 5 -> colors[3];
        case 6 -> colors[1];
        default -> ink;
      };
    }

    private String svLabel(GnssStatusCompat status,int i)
    {
      String prefix=switch (status.getConstellationType(i))
      {
        case 1 -> "G"; case 2 -> "S"; case 3 -> "R"; case 4 -> "J";
        case 5 -> "C"; case 6 -> "E"; case 7 -> "I"; default -> "?";
      };
      return prefix+status.getSvid(i);
    }
  }
}
