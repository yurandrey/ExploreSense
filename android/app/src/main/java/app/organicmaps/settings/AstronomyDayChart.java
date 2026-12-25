package app.organicmaps.settings;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import android.widget.TextView;
import app.organicmaps.sdk.measurements.Astronomy;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Local altitude/time chart, sampled at ten-minute-or-better resolution. No network. */
final class AstronomyDayChart extends View
{
  private static final int SAMPLES = 145;
  private static final int[] CURVES = {0xffffb341,0xff66b9ec,0xffb799ef};
  private static final int[] SKY = {0xff16223c,0xff2b365b,0xff505777,0xff956b74,0xffdfb66a};
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path path = new Path();
  private final int ink;
  private final double[][] altitude = new double[3][SAMPLES];
  private final String[] ticks = new String[5];
  private long start,end,moment;
  private double lat,lon;
  private final Astronomy.Body[] bodies = {Astronomy.Body.SUN,Astronomy.Body.MOON,Astronomy.Body.POLARIS};

  AstronomyDayChart(Context context)
  {
    super(context);
    ink = new TextView(context).getCurrentTextColor();
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
  }

  void setDay(double latitude, double longitude, long first, long last, TimeZone zone)
  {
    lat = latitude; lon = longitude; start = first; end = last;
    SimpleDateFormat format = new SimpleDateFormat("HH:mm", Locale.getDefault());
    format.setTimeZone(zone);
    for (int i=0;i<ticks.length;i++) ticks[i] = format.format(new Date(start+(end-start)*i/4));
    for (int i=0;i<SAMPLES;i++)
    {
      long instant = start+(end-start)*i/(SAMPLES-1);
      for (int body=0;body<bodies.length;body++)
        altitude[body][i] = Astronomy.position(bodies[body],lat,lon,instant).altitudeDeg;
    }
    invalidate();
  }

  void setMoment(long value) { moment = value; invalidate(); }
  private float dp(float value) { return value*getResources().getDisplayMetrics().density; }
  private static float y(double deg,float top,float bottom) { return (float)(top+(90-deg)*(bottom-top)/180); }
  private static int light(double sun)
  {
    if (sun >= Astronomy.SUN_HORIZON) return 4;
    if (sun >= -6) return 3;
    if (sun >= -12) return 2;
    if (sun >= -18) return 1;
    return 0;
  }
  private void style(int color,float width,Paint.Style type)
  {
    paint.setColor(color); paint.setStrokeWidth(width); paint.setStyle(type);
  }

  @Override protected void onDraw(Canvas canvas)
  {
    super.onDraw(canvas);
    if (end <= start) return;
    float l=dp(38),r=getWidth()-dp(12),t=dp(12),b=getHeight()-dp(30);
    if (r<=l || b<=t) return;
    float w=r-l;
    style(SKY[0],1,Paint.Style.FILL);
    for (int i=0;i<SAMPLES-1;i++)
    {
      paint.setColor(SKY[light((altitude[0][i]+altitude[0][i+1])/2)]);
      paint.setAlpha(110);
      canvas.drawRect(l+w*i/(SAMPLES-1),t,l+w*(i+1)/(SAMPLES-1)+0.5f,b,paint);
    }
    paint.setAlpha(255);
    paint.setTextSize(dp(11));
    paint.setTextAlign(Paint.Align.RIGHT);
    for (int deg=-90;deg<=90;deg+=30)
    {
      float y=y(deg,t,b);
      style(ink,dp(deg==0?1.5f:0.6f),Paint.Style.STROKE);
      paint.setAlpha(deg==0?210:65);
      paint.setPathEffect(deg==0?new DashPathEffect(new float[]{dp(4),dp(3)},0):null);
      canvas.drawLine(l,y,r,y,paint);
      paint.setPathEffect(null);
      style(ink,1,Paint.Style.FILL);
      canvas.drawText(deg+"°",l-dp(4),y+dp(4),paint);
    }
    paint.setTextAlign(Paint.Align.CENTER);
    for (int i=0;i<ticks.length;i++)
    {
      float x=l+w*i/4;
      style(ink,dp(0.6f),Paint.Style.STROKE);
      paint.setAlpha(60);
      canvas.drawLine(x,t,x,b,paint);
      style(ink,1,Paint.Style.FILL);
      canvas.drawText(ticks[i],x,b+dp(17),paint);
    }
    canvas.save();
    canvas.clipRect(l,t,r,b);
    for (int body=0;body<bodies.length;body++)
    {
      style(CURVES[body],dp(body==0?2.8f:2),Paint.Style.STROKE);
      path.reset();
      path.moveTo(l,y(altitude[body][0],t,b));
      for (int i=1;i<SAMPLES;i++) path.lineTo(l+w*i/(SAMPLES-1),y(altitude[body][i],t,b));
      canvas.drawPath(path,paint);
    }
    float x=l+w*(float)Math.max(0,Math.min(1,(moment-start)/(double)(end-start)));
    style(ink,dp(1.5f),Paint.Style.STROKE);
    canvas.drawLine(x,t,x,b,paint);
    for (int body=0;body<bodies.length;body++)
    {
      double elevation=Astronomy.position(bodies[body],lat,lon,moment).altitudeDeg;
      float radius=dp(body==0?6:4.5f),cy=y(elevation,t,b);
      style(CURVES[body],1,Paint.Style.FILL);
      canvas.drawCircle(x,cy,radius,paint);
      style(ink,dp(1),Paint.Style.STROKE);
      canvas.drawCircle(x,cy,radius,paint);
    }
    canvas.restore();
  }
}
