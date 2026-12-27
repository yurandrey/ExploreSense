package app.organicmaps.settings;

import android.text.Layout;
import android.text.Spannable;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.TextView;
import androidx.annotation.NonNull;
import io.noties.markwon.ext.tables.TableRowSpan;

/** Touch hit-testing for ordinary text and Markwon's nested table-cell layouts.
 * Never use a nearest-character hit alone: blank cell space must not toggle a task. */
final class MarkdownTaskMovement extends LinkMovementMethod
{
  static final class TaskSpan extends ClickableSpan
  {
    private final Runnable toggle;
    final boolean checkbox;
    TaskSpan(Runnable toggle) { this(toggle,true); }
    TaskSpan(Runnable toggle, boolean checkbox) { this.toggle=toggle; this.checkbox=checkbox; }

    @Override public void onClick(@NonNull View widget) { toggle.run(); }

    @Override public void updateDrawState(@NonNull TextPaint paint)
    {
      if (!checkbox) paint.setColor(paint.linkColor);
      paint.setUnderlineText(!checkbox);
    }
  }

  private final int padding, slop;
  private TaskSpan pressed;
  private boolean tracking;
  private float downX, downY;

  MarkdownTaskMovement(TextView view, int cellPadding)
  {
    padding = cellPadding;
    slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
  }

  private static TaskSpan inText(Layout layout, float x, float y)
  {
    if (layout == null || !(layout.getText() instanceof Spanned text) ||
        x < 0 || y < 0 || y >= layout.getHeight()) return null;
    int line = layout.getLineForVertical((int)y);
    int lineStart = layout.getLineStart(line), lineEnd = layout.getLineEnd(line);
    for (TaskSpan task : text.getSpans(lineStart,lineEnd,TaskSpan.class))
    {
      int start = text.getSpanStart(task), end = text.getSpanEnd(task);
      if (task.checkbox && (start < lineStart || end > lineEnd)) continue;
      start=Math.max(start,lineStart); end=Math.min(end,lineEnd);
      if (end<=start) continue;
      // Do not infer a single rectangle for mixed-direction spans.
      boolean rtl=layout.isRtlCharAt(start), mixed=false;
      for (int p=start+1;p<end;p++)
        if (layout.isRtlCharAt(p)!=rtl) { mixed=true; break; }
      if (mixed) continue;
      float left = layout.getPrimaryHorizontal(start), right = layout.getPrimaryHorizontal(end);
      if (task.checkbox && Math.abs(right-left) > layout.getPaint().getTextSize()*3) continue;
      if (x >= Math.min(left,right) && x < Math.max(left,right) &&
          y >= layout.getLineTop(line) && y < layout.getLineBottom(line))
        return task;
    }
    return null;
  }

  private TaskSpan find(TextView widget, Spannable buffer, MotionEvent event)
  {
    try
    {
      Layout layout = widget.getLayout();
      if (layout == null) return null;
      float x = event.getX() - widget.getTotalPaddingLeft() + widget.getScrollX();
      float y = event.getY() - widget.getTotalPaddingTop() + widget.getScrollY();
      if (x < 0 || y < 0 || y >= layout.getHeight()) return null;
      int line = layout.getLineForVertical((int)y);
      int start = layout.getLineStart(line), end = layout.getLineEnd(line);
      for (TableRowSpan row : buffer.getSpans(start,end,TableRowSpan.class))
      {
        int rowStart = buffer.getSpanStart(row), rowEnd = buffer.getSpanEnd(row);
        if (rowStart < start || rowEnd > end) continue;
        int width = row.getSize(layout.getPaint(),buffer,rowStart,rowEnd,null);
        if (width <= 0) continue; // Layout is not yet measured/drawn.
        int cellWidth = row.cellWidth();
        if (cellWidth <= 0) continue;
        float rowX = x - layout.getPrimaryHorizontal(rowStart);
        if (rowX < 0 || rowX >= width) continue;
        int maxHeight = 0;
        // TableRowSpan draws each cell in a separate Layout. Replicate
        // its public cell geometry and padding, not the outer text offset.
        int cells = 0;
        for (int p = 0; p < width && cells < 512; p += cellWidth, cells++)
        {
          Layout cell = row.findLayoutForHorizontalOffset(p);
          if (cell == null) break;
          maxHeight = Math.max(maxHeight,cell.getHeight());
        }
        if (cells >= 512 || maxHeight <= 0) continue;
        Layout cell = row.findLayoutForHorizontalOffset((int)rowX);
        int heightDiff = (layout.getLineBottom(line)-layout.getLineTop(line)-maxHeight)/4;
        if (cell != null)
          return inText(cell,rowX % cellWidth-padding,
              y-layout.getLineTop(line)-padding-heightDiff);
        return null;
      }
      return inText(layout,x,y);
    }
    catch (RuntimeException ignored) { return null; }
  }

  @Override public boolean onTouchEvent(TextView widget, Spannable buffer, MotionEvent event)
  {
    switch (event.getActionMasked())
    {
      case MotionEvent.ACTION_DOWN:
        pressed = find(widget,buffer,event);
        tracking = pressed != null;
        downX = event.getX(); downY = event.getY();
        return tracking;
      case MotionEvent.ACTION_MOVE:
        if (Math.abs(event.getX()-downX) > slop || Math.abs(event.getY()-downY) > slop)
          pressed = null;
        return tracking;
      case MotionEvent.ACTION_UP:
        boolean consumed = tracking;
        TaskSpan task = pressed;
        pressed = null; tracking = false;
        if (task != null && task == find(widget,buffer,event)) task.onClick(widget);
        return consumed;
      case MotionEvent.ACTION_CANCEL:
      case MotionEvent.ACTION_POINTER_DOWN:
        pressed = null; tracking = false;
        return false;
      default: return tracking;
    }
  }
}
