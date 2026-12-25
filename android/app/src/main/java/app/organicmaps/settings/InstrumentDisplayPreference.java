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
      android.util.Log.e("InstrumentDisplayPreference", "Missing diagnostic chart container");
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
    private final float density;
    private final int ink;

    InstrumentView(Context context)
    {
      super(context);
      density = getResources().getDisplayMetrics().density;
      ink = new TextView(context).getCurrentTextColor();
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
      paint.setColor(ink);
      paint.setAlpha(110);
      paint.setStrokeWidth(dp(1));
      paint.setStyle(Paint.Style.STROKE);
      canvas.drawCircle(x, y, radius, paint);
      paint.setAlpha(255);
      paint.setStyle(Paint.Style.FILL);
      // Without a valid heading do not present a stationary compass rose as a measurement.
      if (heading != null)
      {
        for (int angle = 0; angle < 360; angle += 5)
        {
          double a = Math.toRadians(angle - heading.value);
          float dx = (float) Math.sin(a), dy = -(float) Math.cos(a);
          float inner = radius - dp(angle % 30 == 0 ? 11 : 5);
          line(canvas, x + inner * dx, y + inner * dy,
              x + radius * dx, y + radius * dy, angle % 30 == 0 ? 220 : 100);
          if (angle % 90 == 0)
          {
            int id = switch (angle) {
              case 0 -> R.string.es_compass_north;
              case 90 -> R.string.es_compass_east;
              case 180 -> R.string.es_compass_south;
              default -> R.string.es_compass_west;
            };
            float r = radius - dp(22);
            label(canvas, getContext().getString(id), x + r * dx, y + r * dy + dp(4), 12);
          }
        }
        pointer.reset();
        pointer.moveTo(x, y - radius - dp(2));
        pointer.lineTo(x - dp(5), y - radius + dp(8));
        pointer.lineTo(x + dp(5), y - radius + dp(8));
        pointer.close();
        paint.setColor(ink);
        canvas.drawPath(pointer, paint);
      }
      label(canvas, heading(heading), x, y + dp(8), 27);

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
