package app.organicmaps.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import app.organicmaps.R;
import java.util.Locale;

/** Common compass scale for live instruments and direction-to-target. */
public final class CompassRose
{
  private CompassRose() {}

  public static void draw(Context context, Canvas canvas, Paint paint, Path path, int ink,
                          float x, float y, float radius, double displayed, double measured, double target, boolean targetMode)
  {
    float dp = context.getResources().getDisplayMetrics().density;
    paint.setColor(ink);
    paint.setAlpha(110);
    paint.setStrokeWidth(dp);
    paint.setStyle(Paint.Style.STROKE);
    canvas.drawCircle(x, y, radius, paint);
    paint.setAlpha(255);
    paint.setStyle(Paint.Style.FILL);
    if (finite(displayed))
    {
      for (int angle = 0; angle < 360; angle += 5)
      {
        double a = Math.toRadians(angle - displayed);
        float dx = (float) Math.sin(a), dy = -(float) Math.cos(a);
        float inner = radius - dp * (angle % 30 == 0 ? 11 : 5);
        paint.setAlpha(targetMode && angle == 0 ? 145 : angle % 30 == 0 ? 220 : 100);
        canvas.drawLine(x + inner * dx, y + inner * dy, x + radius * dx, y + radius * dy, paint);
        paint.setAlpha(255);
        if (angle % 90 == 0)
        {
          int id = switch (angle) {
            case 0 -> R.string.es_compass_north;
            case 90 -> R.string.es_compass_east;
            case 180 -> R.string.es_compass_south;
            default -> R.string.es_compass_west;
          };
          float r = radius - 22 * dp;
          if (targetMode && angle == 0) paint.setAlpha(170);
          label(canvas, paint, context.getString(id), x + r * dx, y + r * dy + 4 * dp, 12 * dp);
          paint.setAlpha(255);
        }
      }
      if (targetMode)
      {
        // Small fixed forward index. North itself is the subdued rotating N on the scale.
        paint.setAlpha(145);
        paint.setStrokeWidth(2 * dp);
        canvas.drawLine(x, y - radius - 4 * dp, x, y - radius + 2 * dp, paint);
        paint.setAlpha(255);
      }
      else
      {
        path.reset();
        path.moveTo(x, y - radius - 2 * dp);
        path.lineTo(x - 5 * dp, y - radius + 8 * dp);
        path.lineTo(x + 5 * dp, y - radius + 8 * dp);
        path.close();
        canvas.drawPath(path, paint);
      }
      if (targetMode && finite(target))
      {
        // One prominent center-mounted target needle. Keep its tip inside the cardinal labels.
        // Scale and needle share the interpolated true-heading frame.
        canvas.save();
        canvas.rotate((float) (target - displayed), x, y);
        float length = Math.max(radius * 0.35f, radius - 36 * dp);
        float halfHead = Math.min(12 * dp, radius * 0.16f);
        float halfShaft = halfHead * 0.30f;
        float shoulder = length * 0.57f;
        path.reset();
        path.moveTo(x, y - length);
        path.lineTo(x - halfHead, y - shoulder);
        path.lineTo(x - halfShaft, y - shoulder);
        path.lineTo(x - halfShaft, y + 3 * dp);
        path.lineTo(x + halfShaft, y + 3 * dp);
        path.lineTo(x + halfShaft, y - shoulder);
        path.lineTo(x + halfHead, y - shoulder);
        path.close();
        canvas.drawPath(path, paint);
        canvas.drawCircle(x, y, 4 * dp, paint);
        canvas.restore();
        // The target screen already shows the exact bearing and measured heading in adjacent text.
        return;
      }
    }
    String number = finite(measured) ?
        String.format(Locale.getDefault(), "%03d°", Math.round(measured) % 360) : "—";
    label(canvas, paint, number, x, y + 8 * dp, 27 * dp);
  }

  private static boolean finite(double value)
  {
    return !Double.isNaN(value) && !Double.isInfinite(value);
  }

  private static void label(Canvas canvas, Paint paint, String label, float x, float y, float size)
  {
    paint.setTextAlign(Paint.Align.CENTER);
    paint.setTextSize(size);
    canvas.drawText(label, x, y, paint);
  }
}
