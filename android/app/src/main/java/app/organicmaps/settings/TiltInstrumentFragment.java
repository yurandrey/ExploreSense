package app.organicmaps.settings;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.measurements.PhoneTilt;
import app.organicmaps.sdk.measurements.TiltReading;

/** Two standalone instruments with one shared foreground measurement source. */
@Keep
public final class TiltInstrumentFragment extends Fragment
{
  static final String ARG_LEVEL = "level";
  private final Handler handler = new Handler(Looper.getMainLooper());
  private PhoneTilt sensor;
  private PhoneTilt.Subscription subscription;
  private TextView values, status;
  private Gauge gauge;
  private boolean level;
  private final Runnable refresh = new Runnable() {
    @Override public void run()
    {
      if (!isResumed() || sensor == null || gauge == null) return;
      int rotation = requireActivity().getWindowManager().getDefaultDisplay().getRotation();
      TiltReading reading = sensor.latest(rotation, SystemClock.elapsedRealtimeNanos());
      gauge.reading = reading;
      gauge.invalidate();
      String text = reading == null ? getString(R.string.es_diag_chart_wait) :
          level ? getString(R.string.es_tilt_values, reading.rightDeg, reading.topDeg, reading.slopeDeg) :
          getString(R.string.es_tilt_slope_readout,reading.slopeDeg,
              getString(reading.normalDeg > 0.1 ? R.string.es_tilt_face_up :
                  reading.normalDeg < -0.1 ? R.string.es_tilt_face_down : R.string.es_tilt_face_vertical));
      if (!android.text.TextUtils.equals(values.getText(), text)) values.setText(text);
      int source = !sensor.available() ? R.string.es_sensor_unavailable :
          sensor.usesAccelerometer() ? R.string.es_tilt_accelerometer : R.string.es_tilt_gravity;
      String description = getString(source);
      if (!android.text.TextUtils.equals(status.getText(), description)) status.setText(description);
      handler.postDelayed(this, 50);
    }
  };

  @Nullable @Override public View onCreateView(@NonNull LayoutInflater inflater,
      @Nullable ViewGroup parent, @Nullable Bundle state)
  {
    Context context = requireContext();
    level = getArguments() != null && getArguments().getBoolean(ARG_LEVEL);
    InstrumentPage page=new InstrumentPage(context);
    LinearLayout instrument=page.card(page.body);
    values=page.readout(instrument,24,false);
    values.setText(R.string.es_diag_chart_wait);
    gauge=new Gauge(context);
    instrument.addView(gauge,new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,page.dp(level?240:380)));
    status=page.text(instrument,14,true);
    page.description(page.body,level?R.string.es_level_help:R.string.es_inclinometer_help);
    page.description(page.body,R.string.es_tilt_motion_warning);
    return page.root;
  }

  @Override public void onResume()
  {
    super.onResume();
    sensor = MwmApplication.from(requireContext()).getPhoneMeasurements().tilt();
    subscription = sensor.subscribe();
    refresh.run();
  }

  @Override public void onPause()
  {
    handler.removeCallbacks(refresh);
    if (subscription != null) subscription.close();
    subscription = null;
    sensor = null;
    if (gauge != null) { gauge.reading = null; gauge.invalidate(); }
    super.onPause();
  }

  @Override public void onDestroyView()
  {
    gauge = null;
    values = null;
    status = null;
    super.onDestroyView();
  }

  private static int dp(Context context, float value)
  {
    return Math.round(context.getResources().getDisplayMetrics().density * value);
  }

  private final class Gauge extends View
  {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int ink;
    private TiltReading reading;

    Gauge(Context context)
    {
      super(context);
      ink = new TextView(context).getCurrentTextColor();
      setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    private float d(float value) { return dp(getContext(), value); }

    private void style(int alpha, float width, Paint.Style style)
    {
      paint.setColor(ink);
      paint.setAlpha(alpha);
      paint.setStrokeWidth(d(width));
      paint.setStyle(style);
    }

    @Override protected void onDraw(Canvas canvas)
    {
      super.onDraw(canvas);
      float x = getWidth() / 2f, y = getHeight() / 2f;
      if (x < d(35) || y < d(35)) return;
      if (level)
      {
        float r = Math.min(x, y) - d(16);
        float bubble = d(10), travel = Math.max(0, r - bubble - d(2));
        style(155, 1.5f, Paint.Style.STROKE);
        canvas.drawCircle(x, y, r, paint);
        canvas.drawCircle(x, y, Math.max(d(1), travel * 0.1f), paint);
        canvas.drawLine(x - r, y, x + r, y, paint);
        canvas.drawLine(x, y - r, x, y + r, paint);
        if (reading != null)
        {
          double scale = Math.sin(Math.toRadians(10));
          double vx = reading.rightComponent / scale, vy = reading.topComponent / scale;
          double norm = Math.max(1, Math.hypot(vx, vy));
          float bx = x + travel * (float) (vx / norm), by = y - travel * (float) (vy / norm);
          style(255, 2, Paint.Style.STROKE);
          canvas.drawCircle(bx, by, bubble, paint);
          style(255, 1, Paint.Style.FILL);
          canvas.drawCircle(bx, by, d(3), paint);
        }
      }
      else
      {
        float row = getHeight()/3f;
        drawPhoneEdge(canvas,x,row/2,R.string.es_tilt_lateral,
            R.string.es_tilt_left_edge,R.string.es_tilt_right_edge,
            reading == null ? Double.NaN : reading.rightDeg,false);
        drawPhoneEdge(canvas,x,row*1.5f,R.string.es_tilt_longitudinal,
            R.string.es_tilt_bottom_edge,R.string.es_tilt_top_edge,
            reading == null ? Double.NaN : reading.topDeg,false);
        drawPhoneEdge(canvas,x,row*2.5f,R.string.es_tilt_screen_normal,
            R.string.es_tilt_screen_plane,R.string.es_tilt_screen_out,
            reading == null ? Double.NaN : reading.normalDeg,true);
      }
    }

    /** Side-view directed edge versus a fixed horizontal reference. */
    private void drawPhoneEdge(Canvas canvas,float x,float y,int label,int negative,int positive,
                               double angle,boolean normal)
    {
      float r=Math.min(x-d(22),d(44));
      style(100,1,Paint.Style.STROKE);
      canvas.drawLine(x-r-d(10),y,x+r+d(10),y,paint);
      style(255,1,Paint.Style.FILL);
      paint.setTextAlign(Paint.Align.CENTER);
      paint.setTextSize(d(13));
      canvas.drawText(getContext().getString(label),x,y-d(53),paint);
      if (Double.isFinite(angle))
      {
        canvas.save();
        canvas.rotate((float)-angle,x,y);
        if (normal)
        {
          style(230,2,Paint.Style.STROKE);
          canvas.drawLine(x,y-r*.55f,x,y+r*.55f,paint);
          canvas.drawLine(x,y,x+r,y,paint);
          canvas.drawLine(x+r,y,x+r-d(8),y-d(5),paint);
          canvas.drawLine(x+r,y,x+r-d(8),y+d(5),paint);
        }
        else
        {
          style(255,2,Paint.Style.STROKE);
          canvas.drawRoundRect(x-r,y-d(5),x+r,y+d(5),d(3),d(3),paint);
          // Highlight the positive end (right edge or top edge).
          style(255,1,Paint.Style.FILL);
          canvas.drawCircle(x+r-d(5),y,d(2.5f),paint);
        }
        canvas.restore();
      }
      style(255,1,Paint.Style.FILL);
      paint.setTextAlign(Paint.Align.LEFT);
      paint.setTextSize(d(11));
      canvas.drawText(getContext().getString(negative),d(2),y+d(14),paint);
      paint.setTextAlign(Paint.Align.RIGHT);
      canvas.drawText(getContext().getString(positive),getWidth()-d(2),y+d(14),paint);
      paint.setTextAlign(Paint.Align.CENTER);
      paint.setTextSize(d(20));
      canvas.drawText(Double.isFinite(angle) ?
          String.format(java.util.Locale.getDefault(),"%+.1f°",angle) : "—",x,y+d(51),paint);
    }
  }
}
