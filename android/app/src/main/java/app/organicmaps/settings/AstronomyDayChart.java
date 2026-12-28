package app.organicmaps.settings;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.os.Bundle;
import app.organicmaps.R;
import java.util.ArrayList;
import java.util.List;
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
  private final int[] curves;
  private static final int[] SKY = {0xff16223c,0xff2b365b,0xff505777,0xff956b74,0xffdfb66a};
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path path = new Path();
  private final int ink;
  private final double[][] altitude = new double[2][SAMPLES];
  private final String[] ticks = new String[5];
  private long start,end,moment;
  private final List<Long> solarEvents = new ArrayList<>();
  private final List<String> solarLabels = new ArrayList<>();
  private java.util.function.DoubleConsumer selection;
  private boolean dragging;

  void setSelectionListener(java.util.function.DoubleConsumer listener) { selection = listener; }
  private double lat,lon;
  private final Astronomy.Body[] bodies = {Astronomy.Body.SUN,Astronomy.Body.MOON};

  AstronomyDayChart(Context context)
  {
    super(context);
    ink = new TextView(context).getCurrentTextColor();
    int surface=app.organicmaps.util.ThemeUtils.getColor(context,
        com.google.android.material.R.attr.colorSurfaceContainerLow);
    curves=androidx.core.graphics.ColorUtils.calculateLuminance(surface)<0.5?
        new int[]{0xffffc05b,0xff85c9ff}:new int[]{0xffa65e00,0xff125d9d};
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    setContentDescription(context.getString(R.string.es_astro_timeline));
    setFocusable(true);
    setClickable(true);
  }

  void setDay(double latitude, double longitude, long first, long last, TimeZone zone, Astronomy.DayEvents solar)
  {
    lat = latitude; lon = longitude; start = first; end = last;
    SimpleDateFormat format = new SimpleDateFormat("HH:mm", Locale.getDefault());
    format.setTimeZone(zone);
    solarEvents.clear();
    solarLabels.clear();
    for (long event : solar.rises)
    {
      solarEvents.add(event);
      solarLabels.add(getContext().getString(R.string.es_astro_chart_rise,format.format(new Date(event))));
    }
    for (long event : solar.sets)
    {
      solarEvents.add(event);
      solarLabels.add(getContext().getString(R.string.es_astro_chart_set,format.format(new Date(event))));
    }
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

  private void select(float x)
  {
    float left=dp(38),right=getWidth()-dp(12);
    if (selection != null && right > left && end > start)
      selection.accept((double)Math.max(0,Math.min(1,(x-left)/(right-left))));
  }

  @Override public boolean onTouchEvent(MotionEvent event)
  {
    switch (event.getActionMasked())
    {
      case MotionEvent.ACTION_DOWN:
        if (end <= start) return false;
        dragging=true;
        getParent().requestDisallowInterceptTouchEvent(true);
        select(event.getX());
        return true;
      case MotionEvent.ACTION_MOVE:
        if (!dragging) return false;
        select(event.getX());
        return true;
      case MotionEvent.ACTION_UP:
        if (!dragging) return false;
        select(event.getX());
        dragging=false;
        getParent().requestDisallowInterceptTouchEvent(false);
        performClick();
        return true;
      case MotionEvent.ACTION_CANCEL:
        dragging=false;
        getParent().requestDisallowInterceptTouchEvent(false);
        return true;
      default: return dragging;
    }
  }

  @Override public boolean performClick() { super.performClick(); return true; }

  @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info)
  {
    super.onInitializeAccessibilityNodeInfo(info);
    info.setScrollable(end > start);
    if (end > start)
    {
      info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
      info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
    }
  }

  @Override public boolean performAccessibilityAction(int action,Bundle args)
  {
    if (selection != null && end > start &&
        (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD))
    {
      selection.accept(Math.max(0,Math.min(1,(moment-start+
          (action==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD?3600000L:-3600000L))/(double)(end-start))));
      return true;
    }
    return super.performAccessibilityAction(action,args);
  }

  @Override protected void onDraw(Canvas canvas)
  {
    super.onDraw(canvas);
    if (end <= start) return;
    float l=dp(38),r=getWidth()-dp(12),t=dp(50),b=getHeight()-dp(30);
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
    // Event labels occupy separate rows; keep their text inside the chart.
    paint.setTextSize(dp(11));
    for (int i=0;i<solarEvents.size();i++)
    {
      float eventX=l+w*(solarEvents.get(i)-start)/(float)(end-start);
      if (eventX<l || eventX>r) continue;
      style(curves[0],dp(1),Paint.Style.STROKE);
      paint.setPathEffect(new DashPathEffect(new float[]{dp(3),dp(3)},0));
      canvas.drawLine(eventX,t,eventX,b,paint);
      paint.setPathEffect(null);
      style(ink,1,Paint.Style.FILL);
      String label=solarLabels.get(i);
      float half=Math.min(w/2,paint.measureText(label)/2);
      float labelX=Math.max(l+half,Math.min(r-half,eventX));
      canvas.drawText(label,labelX,dp(15+18*(i%2)),paint);
    }
    canvas.save();
    canvas.clipRect(l,t,r,b);
    for (int body=0;body<bodies.length;body++)
    {
      style(curves[body],dp(body==0?2.8f:2),Paint.Style.STROKE);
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
      style(curves[body],1,Paint.Style.FILL);
      canvas.drawCircle(x,cy,radius,paint);
      style(ink,dp(1),Paint.Style.STROKE);
      canvas.drawCircle(x,cy,radius,paint);
    }
    canvas.restore();
  }
}
