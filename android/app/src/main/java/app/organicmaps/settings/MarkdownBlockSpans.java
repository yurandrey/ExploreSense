package app.organicmaps.settings;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.NoCopySpan;
import android.text.TextPaint;
import android.text.Layout;
import android.text.StaticLayout;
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
    private Paint layoutPaint;
    private StaticLayout[] layouts;
    private int measuredHeight;
    TableLine(MarkdownInlineBlocks.Row row,List<String> align,int width)
    { this.row=row; this.align=align; this.width=width; }

    private int padding(Paint paint)
    {
      return Math.max(2,Math.round(paint.getTextSize()*0.25f));
    }

    private String label(int cell)
    {
      return switch(row.cells().get(cell))
      {
        case "[ ]" -> "☐";
        case "[x]","[X]" -> "☑";
        default -> row.cells().get(cell);
      };
    }

    private StaticLayout buildLayout(Paint paint,int cell)
    {
      TextPaint text=new TextPaint(paint);
      if(row.header()) text.setTypeface(Typeface.create(paint.getTypeface(),Typeface.BOLD));
      float cellWidth=(float)width/row.cells().size();
      int pad=Math.min((int)(cellWidth/4),padding(paint));
      String rule=align.get(cell);
      Layout.Alignment alignment=rule.endsWith(":")?
          (rule.startsWith(":")?Layout.Alignment.ALIGN_CENTER:Layout.Alignment.ALIGN_OPPOSITE):
          Layout.Alignment.ALIGN_NORMAL;
      String value=label(cell);
      int available=Math.max(1,(int)cellWidth-2*pad);
      if(android.os.Build.VERSION.SDK_INT>=23)
        return StaticLayout.Builder.obtain(value,0,value.length(),text,available)
            .setAlignment(alignment).setIncludePad(false).build();
      return legacyLayout(value,text,available,alignment);
    }

    @SuppressWarnings("deprecation")
    private StaticLayout legacyLayout(String value,TextPaint paint,int width,Layout.Alignment alignment)
    {
      return new StaticLayout(value,paint,width,alignment,1f,0f,false);
    }

    private boolean matchesPaint(Paint paint)
    {
      if(layoutPaint==null || layoutPaint.getColor()!=paint.getColor() ||
          layoutPaint.getFlags()!=paint.getFlags()) return false;
      // On old Android there is no complete text-measurement comparison.
      // Keep that path conservative instead of reusing potentially stale layout.
      return android.os.Build.VERSION.SDK_INT>=28 && layoutPaint.equalsForTextMeasurement(paint);
    }

    private void prepareLayouts(Paint paint)
    {
      if(matchesPaint(paint)) return;
      layoutPaint=new Paint(paint);
      layouts=new StaticLayout[row.cells().size()];
      int maxHeight=0;
      for(int cell=0;cell<layouts.length;cell++)
      {
        layouts[cell]=buildLayout(paint,cell);
        maxHeight=Math.max(maxHeight,layouts[cell].getHeight());
      }
      measuredHeight=maxHeight+2*padding(paint);
    }

    private int height(Paint paint)
    {
      prepareLayouts(paint);
      return measuredHeight;
    }

    /** Test exactly the painted checkbox inside its wrapped cell. */
    int taskOffset(float x,float y,Paint paint,String source,List<app.organicmaps.workspace.MarkdownTasks.Task> tasks)
    {
      if(row.separator() || x<0 || x>=width) return -1;
      int columns=row.cells().size();
      float cellWidth=(float)width/columns;
      int cell=Math.min(columns-1,(int)(x/cellWidth));
      String raw=row.cells().get(cell);
      if(!raw.equals("[ ]") && !raw.equals("[x]") && !raw.equals("[X]")) return -1;
      prepareLayouts(paint);
      StaticLayout text=layouts[cell];
      int pad=Math.min((int)(cellWidth/4),padding(paint));
      if(text.getLineCount()!=1 || y<padding(paint) ||
          y>=padding(paint)+text.getHeight()) return -1;
      float local=x-cell*cellWidth-pad;
      if(local<text.getLineLeft(0) || local>=text.getLineRight(0)) return -1;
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
        int required=height(paint);
        fm.ascent=Math.min(fm.ascent,fm.descent-required);
        fm.top=Math.min(fm.top,fm.ascent);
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
      prepareLayouts(paint);
      int columns=row.cells().size();
      float cellWidth=(float)width/columns;
      int pad=Math.min((int)(cellWidth/4),padding(paint));
      if(row.header())
      {
        copy.setColor((color&0xffffff)|0x18000000);
        canvas.drawRect(x,top,x+width,bottom,copy);
      }
      for(int i=0;i<columns;i++)
      {
        float left=x+i*cellWidth,right=x+(i+1)*cellWidth;
        copy.setColor((color&0xffffff)|0x55000000);
        canvas.drawLine(left,top,left,bottom,copy);
        canvas.drawLine(left,bottom-1,right,bottom-1,copy);
        int saved=canvas.save();
        canvas.clipRect(left,top,right,bottom);
        canvas.translate(left+pad,top+padding(paint));
        layouts[i].draw(canvas);
        canvas.restoreToCount(saved);
      }
      copy.setColor((color&0xffffff)|0x55000000);
      canvas.drawLine(x+width-1,top,x+width-1,bottom,copy);
    }
  }
}
