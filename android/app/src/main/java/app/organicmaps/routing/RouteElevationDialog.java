package app.organicmaps.routing;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.measurements.RouteElevation;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.util.PaletteAlertDialogBuilder;

/** Interactive numeric profile from a built route. No DEM extrapolation or fabricated altitude. */
public final class RouteElevationDialog
{
  private RouteElevationDialog() {}

  public static void show(Activity activity)
  {
    RoutingController controller = RoutingController.get();
    if (!controller.isPlanning() || !controller.isBuilt() || controller.isPreviewingTurn() ||
        controller.isRulerRouterType() || controller.isVehicleRouterType() || controller.isTransitType())
    {
      unavailable(activity);
      return;
    }
    final RouteElevation data;
    try { data = new RouteElevation(Framework.nativeGetRouteElevationSamples()); }
    catch (IllegalArgumentException ex) { unavailable(activity); return; }

    ScrollView scroll = new ScrollView(activity);
    LinearLayout body = new LinearLayout(activity);
    body.setOrientation(LinearLayout.VERTICAL);
    int pad = dp(activity, 16);
    body.setPadding(pad, pad, pad, pad);
    scroll.addView(body);
    TextView summary = text(body, activity.getString(R.string.es_profile_summary,
        data.minM, data.maxM, data.ascentM, data.descentM));
    summary.setTextSize(15);
    TextView range = text(body, "");
    Chart chart = new Chart(activity, data);
    body.addView(chart, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 240)));
    chart.setRangeListener(() -> range.setText(activity.getString(R.string.es_profile_range,
        chart.start/1000, chart.end/1000, chart.zoom)));
    text(body, activity.getString(R.string.es_profile_help));
    chart.refresh();
    new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_profile_title)
        .setView(scroll).setPositiveButton(android.R.string.ok, null).show();
  }

  private static void unavailable(Activity activity)
  {
    new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_profile_title)
        .setMessage(R.string.es_profile_unavailable).setPositiveButton(android.R.string.ok, null).show();
  }

  private static int dp(Context context, int value)
  {
    return Math.round(context.getResources().getDisplayMetrics().density*value);
  }
  private static TextView text(LinearLayout body, String value)
  {
    TextView view = new TextView(body.getContext());
    view.setText(value);
    body.addView(view);
    return view;
  }
  private static final class Chart extends View
  {
    final RouteElevation data;
    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Path path = new Path();
    final int ink;
    double zoom = 1, start, end;
    final ScaleGestureDetector scale;
    final GestureDetector gestures;
    Runnable rangeListener;
    boolean multiTouch;
    float lastFocus;

    Chart(Context context, RouteElevation data)
    {
      super(context);
      this.data = data;
      end = data.distanceM;
      ink = new TextView(context).getCurrentTextColor();
      setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
      scale = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
        @Override public boolean onScaleBegin(ScaleGestureDetector d)
        {
          lastFocus = d.getFocusX();
          return true;
        }
        @Override public boolean onScale(ScaleGestureDetector d)
        {
          float width = plotWidth();
          if (width <= 0) return false;
          double oldFocus = fraction(lastFocus), newFocus = fraction(d.getFocusX());
          double[] window = data.gestureWindow(zoom,start,d.getScaleFactor(),oldFocus,newFocus);
          apply(window);
          lastFocus = d.getFocusX();
          return true;
        }
      });
      scale.setQuickScaleEnabled(false);
      gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
        @Override public boolean onDown(MotionEvent e) { return true; }
        @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy)
        {
          if (multiTouch || scale.isInProgress() || plotWidth() <= 0) return false;
          double[] window = data.gestureWindow(zoom,start,1,0, -dx/plotWidth());
          apply(window);
          return true;
        }
        @Override public boolean onDoubleTap(MotionEvent e)
        {
          apply(new double[]{0,data.distanceM});
          return true;
        }
        @Override public boolean onSingleTapConfirmed(MotionEvent e) { return performClick(); }
      });
    }

    private float plotWidth() { return getWidth()-dp(getContext(),48)-dp(getContext(),12); }
    private double fraction(float x) { return Math.max(0,Math.min(1,(x-dp(getContext(),48))/plotWidth())); }

    void setRangeListener(Runnable listener) { rangeListener = listener; }

    void refresh()
    {
      if (rangeListener != null) rangeListener.run();
      setContentDescription(getContext().getString(R.string.es_profile_range,start/1000,end/1000,zoom));
      invalidate();
    }

    private void apply(double[] window)
    {
      start = window[0]; end = window[1];
      zoom = Math.max(1,Math.min(64,data.distanceM/(end-start)));
      refresh();
    }

    @Override public boolean onTouchEvent(MotionEvent event)
    {
      int action = event.getActionMasked();
      if (action == MotionEvent.ACTION_DOWN)
      {
        multiTouch = false;
        getParent().requestDisallowInterceptTouchEvent(true);
      }
      if (event.getPointerCount() > 1) multiTouch = true;
      scale.onTouchEvent(event);
      gestures.onTouchEvent(event);
      if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
        getParent().requestDisallowInterceptTouchEvent(false);
      return true;
    }

    @Override public boolean performClick() { super.performClick(); return true; }

    @Override protected void onDraw(Canvas canvas)
    {
      super.onDraw(canvas);
      float left = dp(getContext(), 48), right = getWidth()-dp(getContext(), 12);
      float top = dp(getContext(), 16), bottom = getHeight()-dp(getContext(), 24);
      if (right <= left || bottom <= top || end <= start) return;
      int first = data.lowerBound(start);
      double z0 = data.altitudeAt(start), z1 = data.altitudeAt(end);
      double min = Math.min(z0,z1), max = Math.max(z0,z1);
      for (int i = first; i < data.size() && data.distance(i) <= end; i++)
      {
        min = Math.min(min, data.altitude(i));
        max = Math.max(max, data.altitude(i));
      }
      if (max-min < 1) { min -= 0.5; max += 0.5; }
      double scale = (bottom-top)/(max-min);
      paint.setColor(ink);
      paint.setAlpha(100);
      paint.setStrokeWidth(1);
      paint.setTextSize(dp(getContext(), 11));
      for (int i = 0; i <= 4; i++)
      {
        float y = top + (bottom-top)*i/4;
        canvas.drawLine(left,y,right,y,paint);
        paint.setAlpha(220);
        canvas.drawText(String.format(java.util.Locale.getDefault(),"%.0f",max-(max-min)*i/4), 0,y+4,paint);
        paint.setAlpha(100);
      }
      paint.setAlpha(255);
      paint.setStrokeWidth(dp(getContext(), 2));
      paint.setStyle(Paint.Style.STROKE);
      path.reset();
      path.moveTo(left, (float)(bottom-(z0-min)*scale));
      // At high density, retain each pixel column's altitude envelope rather than skipping peaks.
      int cursor = first;
      int columns = Math.max(1,(int)(right-left));
      for (int col = 0; col < columns; col++)
      {
        double boundary = col == columns-1 ? end : Math.min(end, start+(end-start)*(col+1)/columns);
        if (cursor >= data.size() || data.distance(cursor) > boundary) continue;
        double low = data.altitude(cursor), high = low, finalZ = low;
        while (cursor < data.size() && data.distance(cursor) <= boundary)
        {
          finalZ = data.altitude(cursor++);
          low = Math.min(low, finalZ);
          high = Math.max(high, finalZ);
        }
        float x = left+(right-left)*(col+1)/columns;
        path.lineTo(x,(float)(bottom-(low-min)*scale));
        path.lineTo(x,(float)(bottom-(high-min)*scale));
        path.lineTo(x,(float)(bottom-(finalZ-min)*scale));
      }
      path.lineTo(right,(float)(bottom-(z1-min)*scale));
      canvas.save();
      canvas.clipRect(left,top,right,bottom);
      canvas.drawPath(path,paint);
      canvas.restore();
      paint.setStyle(Paint.Style.FILL);
    }
  }
}
