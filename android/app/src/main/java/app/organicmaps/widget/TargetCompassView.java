package app.organicmaps.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import android.widget.TextView;
import app.organicmaps.sdk.measurements.Measurement;

/** True-north compass for a selected target; no measurement subscriptions. */
public final class TargetCompassView extends View
{
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path path = new Path();

  private Measurement heading;
  private double target = Double.NaN;
  private int ink;

  public TargetCompassView(Context context, AttributeSet attrs)
  {
    super(context, attrs);
    ink = new TextView(context).getCurrentTextColor();
    // The adjacent bearing/distance/heading text provides the accessible equivalent.
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
  }

  public void setInk(int color) { ink = color; invalidate(); }

  public void update(Measurement sample, double bearing)
  {
    heading = sample;
    target = bearing;

    invalidate();
  }

  @Override protected void onDraw(Canvas canvas)
  {
    super.onDraw(canvas);
    float dp = getResources().getDisplayMetrics().density;
    float radius = Math.min(getWidth(), getHeight()) / 2f - 10 * dp;
    if (radius < 40 * dp) return;
    boolean valid = heading != null && heading.isFresh(SystemClock.elapsedRealtimeNanos());
    double shown = valid ? heading.value : Double.NaN;
    CompassRose.draw(getContext(), canvas, paint, path, ink, getWidth()/2f, getHeight()/2f, radius,
        shown, shown, valid ? target : Double.NaN, true);
  }

  @Override protected void onDetachedFromWindow()
  {
    heading = null;
    target = Double.NaN;
    super.onDetachedFromWindow();
  }
}
