package app.organicmaps.settings;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.NoCopySpan;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.style.ReplacementSpan;
import app.organicmaps.workspace.MarkdownInlineBlocks;
import java.util.List;

/** Single-line visual replacements. The Editable retains every source
 * character, including line endings, and never receives bitmap objects. */
final class MarkdownBlockSpans
{
  private MarkdownBlockSpans() {}

  static final class Photo extends ReplacementSpan implements NoCopySpan
  {
    private final Bitmap bitmap;
    private final int width,height;
    Photo(Bitmap bitmap,int available)
    {
      this.bitmap=bitmap;
      double scale=Math.min(1,Math.min((double)Math.min(1200,available)/bitmap.getWidth(),
          900.0/bitmap.getHeight()));
      width=Math.max(1,(int)(bitmap.getWidth()*scale));
      height=Math.max(1,(int)(bitmap.getHeight()*scale));
    }

    @Override public int getSize(Paint paint,CharSequence text,int start,int end,Paint.FontMetricsInt fm)
    {
      if(fm!=null)
      {
        fm.ascent=-height;
        fm.top=fm.ascent;
        fm.descent=0;
        fm.bottom=0;
      }
      return width;
    }

    @Override public void draw(Canvas canvas,CharSequence text,int start,int end,float x,
        int top,int y,int bottom,Paint paint)
    {
      Paint copy=new Paint(paint);
      copy.setFilterBitmap(true);
      canvas.drawBitmap(bitmap,null,new RectF(x,y-height,x+width,y),copy);
    }
  }

  static final class TableLine extends ReplacementSpan implements NoCopySpan
  {
    private final MarkdownInlineBlocks.Row row;
    private final List<String> align;
    private final int width;
    TableLine(MarkdownInlineBlocks.Row row,List<String> align,int width)
    { this.row=row; this.align=align; this.width=width; }

    /** Match the actual glyph rectangle using the same geometry as draw().
     * Only parser-verified, literal checkbox cells can be toggled. */
    int taskOffset(float x,Paint paint,String source,List<app.organicmaps.workspace.MarkdownTasks.Task> tasks)
    {
      if(row.separator() || x<0 || x>=width) return -1;
      int columns=row.cells().size();
      float cellWidth=(float)width/columns;
      int cell=Math.min(columns-1,(int)(x/cellWidth));
      String label=row.cells().get(cell);
      if(!label.equals("[ ]") && !label.equals("[x]") && !label.equals("[X]")) return -1;
      Paint copy=new Paint(paint);
      if(row.header()) copy.setTypeface(Typeface.create(paint.getTypeface(),Typeface.BOLD));
      float pad=Math.min(cellWidth/4,Math.max(3,paint.getTextSize()*0.3f));
      String glyph=label.equals("[ ]")?"☐":"☑";
      float textWidth=copy.measureText(glyph);
      if(textWidth>cellWidth-2*pad) return -1;
      float left=cell*cellWidth,right=left+cellWidth,at=left+pad;
      String rule=align.get(cell);
      if(rule.endsWith(":"))
        at=rule.startsWith(":")?left+(cellWidth-textWidth)/2:right-pad-textWidth;
      if(x<at || x>=at+textWidth) return -1;
      int from=row.start()+1;
      for(int i=0;i<cell;i++)
      {
        int pipe=source.indexOf('|',from);
        if(pipe<0 || pipe>=row.end()) return -1;
        from=pipe+1;
      }
      int to=source.indexOf('|',from);
      if(to<0 || to>=row.end()) return -1;
      for(var task:tasks)
        if(task.table && task.offset-1>=from && task.offset+2<=to) return task.offset;
      return -1;
    }

    @Override public int getSize(Paint paint,CharSequence text,int start,int end,Paint.FontMetricsInt fm)
    {
      if(fm!=null && !row.separator())
      {
        int pad=Math.max(2,Math.round(paint.getTextSize()*0.22f));
        fm.ascent-=pad;
        fm.top=Math.min(fm.top,fm.ascent);
        fm.descent+=pad;
        fm.bottom=Math.max(fm.bottom,fm.descent);
      }
      return width;
    }

    @Override public void draw(Canvas canvas,CharSequence text,int start,int end,float x,
        int top,int y,int bottom,Paint paint)
    {
      Paint copy=new Paint(paint);
      int color=copy.getColor();
      if(row.separator())
      {
        copy.setColor((color&0xffffff)|0x55000000);
        canvas.drawLine(x,(top+bottom)/2f,x+width,(top+bottom)/2f,copy);
        return;
      }
      int columns=row.cells().size();
      float cellWidth=(float)width/columns;
      float pad=Math.min(cellWidth/4,Math.max(3,paint.getTextSize()*0.3f));
      if(row.header())
      {
        copy.setColor((color&0xffffff)|0x18000000);
        canvas.drawRect(x,top,x+width,bottom,copy);
        copy.setTypeface(Typeface.create(paint.getTypeface(),Typeface.BOLD));
      }
      for(int i=0;i<columns;i++)
      {
        float left=x+i*cellWidth,right=x+(i+1)*cellWidth;
        copy.setColor((color&0xffffff)|0x55000000);
        canvas.drawLine(left,top,left,bottom,copy);
        canvas.drawLine(left,bottom-1,right,bottom-1,copy);
        String label=switch(row.cells().get(i))
        {
          case "[ ]" -> "\u2610";
          case "[x]","[X]" -> "\u2611";
          default -> row.cells().get(i);
        };
        copy.setColor(color);
        copy.setTextAlign(Paint.Align.LEFT);
        String visible=TextUtils.ellipsize(label,new TextPaint(copy),
            Math.max(0,cellWidth-2*pad),TextUtils.TruncateAt.END).toString();
        float textWidth=copy.measureText(visible);
        String rule=align.get(i);
        float at=left+pad;
        if(rule.endsWith(":"))
          at=rule.startsWith(":")?left+(cellWidth-textWidth)/2:right-pad-textWidth;
        int saved=canvas.save();
        canvas.clipRect(left,top,right,bottom);
        canvas.drawText(visible,at,y,copy);
        canvas.restoreToCount(saved);
      }
      copy.setColor((color&0xffffff)|0x55000000);
      canvas.drawLine(x+width-1,top,x+width-1,bottom,copy);
    }
  }
}
