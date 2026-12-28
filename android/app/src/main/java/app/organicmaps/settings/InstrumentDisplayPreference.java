package app.organicmaps.settings;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;
import app.organicmaps.R;
import app.organicmaps.sdk.measurements.Measurement;
import app.organicmaps.sdk.measurements.HeadingAnimation;
import app.organicmaps.widget.CompassRose;
import java.util.Locale;

/** Graphical compass and variometer using the existing foreground readings.
 * No sensor registration, independent data history, or persistent state. */
@Keep
public final class InstrumentDisplayPreference extends Preference
{
  private Measurement magnetic, geographic, verticalSpeed;
  private InstrumentView bound;

  public InstrumentDisplayPreference(Context context, AttributeSet attrs)
  {
    super(context, attrs);
    setLayoutResource(R.layout.preference_diagnostic_chart);
    setPersistent(false);
    setSelectable(false);
  }

  public void update(Measurement magnetic, Measurement geographic, Measurement verticalSpeed)
  {
    this.magnetic = magnetic;
    this.geographic = geographic;
    this.verticalSpeed = verticalSpeed;
    if (bound != null) bound.refresh();
  }

  public void clear()
  {
    update(null, null, null);
  }

  public void releaseView()
  {
    clear();
    bound = null;
  }

  @Override public void onBindViewHolder(@NonNull PreferenceViewHolder holder)
  {
    super.onBindViewHolder(holder);
    // AndroidX owns the item root ID. Find the dedicated child directly.
    View chart = holder.itemView.findViewById(R.id.es_diagnostic_chart);
    if (!(chart instanceof FrameLayout container))
    {
      bound = null;
      android.util.Log.e("ESInstrumentDisplay", "Missing diagnostic chart container");
      return;
    }
    container.removeAllViews();
    bound = new InstrumentView(getContext());
    container.addView(bound, new FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
    bound.refresh();
  }

  private static Measurement fresh(Measurement sample, long now)
  {
    return sample != null && sample.isFresh(now) ? sample : null;
  }

  private final class InstrumentView extends View
  {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path pointer = new Path();
    private final HeadingAnimation animation = new HeadingAnimation();
    private boolean trueNorth;
    private final float density;
    private final int ink;

    InstrumentView(Context context)
    {
      super(context);
      density = getResources().getDisplayMetrics().density;
      ink = new TextView(context).getCurrentTextColor();
      android.graphics.drawable.GradientDrawable surface=new android.graphics.drawable.GradientDrawable();
      surface.setColor(app.organicmaps.util.ThemeUtils.getColor(context,
          com.google.android.material.R.attr.colorSurfaceContainerLow));
      surface.setCornerRadius(dp(16));
      setBackground(surface);
      setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    private float dp(float value) { return value * density; }

    @Override protected void onMeasure(int widthSpec, int heightSpec)
    {
      setMeasuredDimension(MeasureSpec.getSize(widthSpec), resolveSize((int) dp(320), heightSpec));
    }

    private String heading(Measurement sample)
    {
      return sample == null ? "—" : String.format(Locale.getDefault(), "%03d°", Math.round(sample.value) % 360);
    }

    private String rate(Measurement sample)
    {
      return sample == null ? "—" : String.format(Locale.getDefault(), "%+.1f m/s", sample.value);
    }

    void refresh()
    {
      long now = SystemClock.elapsedRealtimeNanos();
      Measurement t = fresh(geographic, now), m = fresh(magnetic, now), v = fresh(verticalSpeed, now);
      Measurement selected = t != null ? t : m;
      if (selected == null || trueNorth != (t != null)) animation.clear();
      trueNorth = t != null;
      if (selected != null) animation.retarget(selected.value, SystemClock.elapsedRealtime());
      String description = getContext().getString(R.string.es_instrument_true) + ": " + heading(t) + "; " +
          getContext().getString(R.string.es_instrument_magnetic) + ": " + heading(m) + "; " +
          getContext().getString(R.string.es_instrument_vertical_speed) + ": " + rate(v);
      if (!android.text.TextUtils.equals(getContentDescription(), description)) setContentDescription(description);
      invalidate();
    }

    private void label(Canvas canvas, String text, float x, float y, float sp)
    {
      paint.setColor(ink);
      paint.setStyle(Paint.Style.FILL);
      paint.setTextAlign(Paint.Align.CENTER);
      paint.setTextSize(dp(sp));
      float maxWidth=Math.max(dp(40),getWidth()-dp(20));
      float measured=paint.measureText(text);
      if(measured>maxWidth) paint.setTextSize(paint.getTextSize()*maxWidth/measured);
      canvas.drawText(text, x, y, paint);
    }

    private void line(Canvas canvas, float x, float y, float x2, float y2, int alpha)
    {
      paint.setColor(ink);
      paint.setAlpha(alpha);
      paint.setStrokeWidth(dp(1));
      canvas.drawLine(x, y, x2, y2, paint);
      paint.setAlpha(255);
    }

    @Override protected void onDraw(Canvas canvas)
    {
      super.onDraw(canvas);
      if (getWidth() < dp(140)) return;
      long now = SystemClock.elapsedRealtimeNanos();
      Measurement t = fresh(geographic, now), m = fresh(magnetic, now);
      Measurement heading = t != null ? t : m;
      Measurement speed = fresh(verticalSpeed, now);
      float x = getWidth() / 2f, y = dp(110), radius = Math.min(x - dp(20), dp(85));
      label(canvas, getContext().getString(t != null ? R.string.es_instrument_true :
          R.string.es_instrument_magnetic), x, dp(18), 14);
      long frameTime = SystemClock.elapsedRealtime();
      if (heading == null || trueNorth != (t != null)) animation.clear();
      if (heading != null)
      {
        trueNorth = t != null;
        animation.retarget(heading.value, frameTime);
      }
      CompassRose.draw(getContext(), canvas, paint, pointer, ink, x, y, radius,
          animation.value(frameTime), heading == null ? Double.NaN : heading.value, Double.NaN, false);
      if (animation.running(frameTime)) postInvalidateOnAnimation();

      label(canvas, getContext().getString(R.string.es_instrument_vertical_speed), x, dp(225), 14);
      label(canvas, rate(speed), x, dp(253), 24);
      // Symmetric scale expands for a larger measured rate instead of clipping it.
      double scale = speed == null ? 5 : Math.max(5, Math.ceil(Math.abs(speed.value) / 5) * 5);
      float left = dp(26), right = getWidth() - dp(26), axisY = dp(274);
      line(canvas, left, axisY, right, axisY, 100);
      for (int i = -2; i <= 2; i++)
      {
        float tick = x + (right-left) * i / 4f;
        line(canvas, tick, axisY-dp(4), tick, axisY+dp(4), 180);
      }
      if (speed != null)
      {
        float end = x + (right-left)/2f * (float)(speed.value/scale);
        paint.setColor(ink);
        paint.setAlpha(210);
        canvas.drawRect(Math.min(x,end),axisY-dp(7),Math.max(x,end),axisY+dp(7),paint);
        paint.setAlpha(255);
        canvas.drawCircle(end,axisY,dp(3),paint);
      }
      label(canvas, String.format(Locale.getDefault(), "−%.0f",scale), left, dp(299), 11);
      label(canvas, "0", x, dp(299), 11);
      label(canvas, String.format(Locale.getDefault(), "+%.0f",scale), right, dp(299), 11);
    }
  }
}
