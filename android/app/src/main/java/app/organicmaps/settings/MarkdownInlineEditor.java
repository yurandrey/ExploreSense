package app.organicmaps.settings;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Bitmap;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.NoCopySpan;
import android.text.Spanned;
import android.text.style.CharacterStyle;
import android.text.style.RelativeSizeSpan;
import android.text.style.ReplacementSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.accessibility.AccessibilityManager;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import app.organicmaps.workspace.MarkdownTasks;
import app.organicmaps.workspace.MarkdownNoteLinks;
import app.organicmaps.workspace.MarkdownCallouts;
import android.view.inputmethod.BaseInputConnection;
import android.widget.EditText;
import app.organicmaps.workspace.MarkdownInlineStyles;
import app.organicmaps.workspace.MarkdownInlineBlocks;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.parser.Parser;

/** Style the editable source itself, never replace it with a rendered string.
 * Only one parser job is active; a stale result cannot style a newer draft.
 * No span updates during active input-method composition. */
final class MarkdownInlineEditor
{
  /** Selection changes do not require reparsing Markdown. */
  static final class SourceView extends EditText
  {
    private Runnable selectionListener, widthListener;
    private MarkdownInlineEditor inline;
    private VisualHit pressed;
    private boolean tracking;
    private float downX,downY;
    SourceView(Context context) { super(context); }
    void setSelectionListener(Runnable listener) { selectionListener = listener; }
    void setWidthListener(Runnable listener) { widthListener = listener; }

    @Override public boolean onTouchEvent(MotionEvent event)
    {
      switch(event.getActionMasked())
      {
        case MotionEvent.ACTION_DOWN -> {
          pressed=inline==null?null:inline.hit(event);
          tracking=pressed!=null;
          downX=event.getX(); downY=event.getY();
          if(tracking) return true;
        }
        case MotionEvent.ACTION_MOVE -> {
          if(tracking)
          {
            int slop=ViewConfiguration.get(getContext()).getScaledTouchSlop();
            if(Math.abs(event.getX()-downX)>slop || Math.abs(event.getY()-downY)>slop) pressed=null;
            return true;
          }
        }
        case MotionEvent.ACTION_UP -> {
          if(tracking)
          {
            VisualHit hit=pressed;
            tracking=false; pressed=null;
            if(hit!=null && inline!=null && hit.equals(inline.hit(event)))
            {
              MarkdownInlineEditor target=inline;
              performClick();
              if(inline==target) target.activate(hit);
            }
            return true;
          }
        }
        case MotionEvent.ACTION_POINTER_DOWN -> {
          if(tracking) { pressed=null; return true; }
        }
        case MotionEvent.ACTION_CANCEL -> {
          if(tracking) { tracking=false; pressed=null; return true; }
        }
      }
      return super.onTouchEvent(event);
    }

    @Override public boolean performClick() { return super.performClick(); }

    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh)
    {
      super.onSizeChanged(w,h,oldw,oldh);
      if(w!=oldw && widthListener!=null) widthListener.run();
    }

    @Override protected void onSelectionChanged(int start, int end)
    {
      super.onSelectionChanged(start,end);
      if (selectionListener != null) selectionListener.run();
    }

    @Override protected void onFocusChanged(boolean focused, int direction, Rect previous)
    {
      super.onFocusChanged(focused,direction,previous);
      if (selectionListener != null) selectionListener.run();
    }
  }

  /** Visual-only zero-width syntax. The original Editable characters and
   * selection coordinates are retained; the span is not copied to clipboard. */
  private static final class HiddenMarker extends ReplacementSpan implements NoCopySpan
  {
    @Override public int getSize(Paint paint, CharSequence text, int start, int end,
        Paint.FontMetricsInt fm) { return 0; }

    @Override public void draw(Canvas canvas, CharSequence text, int start, int end,
        float x, int top, int y, int bottom, Paint paint) {}
  }

  @FunctionalInterface interface Toggle { void toggle(String reviewedSource,int offset); }
  @FunctionalInterface interface LinkAction { void open(String source,MarkdownNoteLinks.Inline link); }
  private record VisualHit(String source,int offset,long generation,MarkdownNoteLinks.Inline link) {}
  private static final class TaskMarker extends ReplacementSpan implements NoCopySpan
  {
    private final String glyph;
    final int offset;
    TaskMarker(MarkdownTasks.Task task) { glyph=task.checked?"☑":"☐"; offset=task.offset; }
    @Override public int getSize(Paint paint,CharSequence text,int start,int end,Paint.FontMetricsInt fm)
    { return (int)Math.ceil(paint.measureText(glyph)); }
    @Override public void draw(Canvas canvas,CharSequence text,int start,int end,float x,
        int top,int y,int bottom,Paint paint)
    { canvas.drawText(glyph,x,y,paint); }
  }

  private final SourceView editor;
  private final AccessibilityManager accessibility;
  private final AccessibilityManager.AccessibilityStateChangeListener accessibilityChanged;
  private final LinkAction linkAction;
  private List<MarkdownNoteLinks.Inline> verifiedLinks=List.of();
  private List<MarkdownCallouts.Callout> verifiedCallouts=List.of();
  private final Toggle toggle;
  private List<MarkdownTasks.Task> verifiedTasks=List.of();
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final Parser parser = Parser.builder().extensions(
      List.of(TablesExtension.create(),StrikethroughExtension.create())).build();
  private final List<CharacterStyle> applied = new ArrayList<>();
  private final Runnable tick = this::start;
  private final Runnable selectionTick = this::refreshMarkers;
  private static final class MarkerSlot
  {
    final ReplacementSpan span;
    final int start,end,revealStart,revealEnd;
    boolean attached;
    MarkerSlot(ReplacementSpan span,int start,int end,int revealStart,int revealEnd)
    {
      this.span=span; this.start=start; this.end=end;
      this.revealStart=revealStart; this.revealEnd=revealEnd;
    }
  }
  private final List<MarkerSlot> markers = new ArrayList<>();
  private List<MarkdownInlineBlocks.Block> verifiedBlocks=List.of();
  private java.util.Map<String,Bitmap> bitmaps=java.util.Map.of();
  private int renderedWidth=-1;
  private List<MarkdownInlineStyles.Range> verifiedRanges = List.of();
  private String verifiedSource;
  private int revealedStart = -1, revealedEnd = -1;
  private boolean updatingMarkers;
  private boolean pending;
  private volatile long generation;
  private boolean active, running, closed;

  MarkdownInlineEditor(SourceView editor,Toggle toggle,LinkAction linkAction)
  {
    this.editor = editor;
    this.toggle=toggle;
    this.linkAction=linkAction;
    editor.inline=this;
    editor.setSelectionListener(this::scheduleMarkers);
    editor.setWidthListener(this::scheduleMarkers);
    accessibility=(AccessibilityManager)editor.getContext().getSystemService(Context.ACCESSIBILITY_SERVICE);
    accessibilityChanged=enabled->scheduleMarkers();
    if(accessibility!=null) accessibility.addAccessibilityStateChangeListener(accessibilityChanged);
  }

  void request()
  {
    if (closed) return;
    active = true;
    generation++;
    pending = true;
    if (verifiedSource!=null && verifiedSource.contentEquals(editor.getText()))
    {
      pending=false;
      scheduleMarkers();
    }
    else if(verifiedSource!=null || !markers.isEmpty() || !applied.isEmpty())
    {
      editor.beginBatchEdit();
      try { invalidateMarkers(); clearStyles(); }
      finally { editor.endBatchEdit(); }
    }
    main.removeCallbacks(tick);
    main.postDelayed(tick,250);
  }

  private void scheduleMarkers()
  {
    main.removeCallbacks(selectionTick);
    main.post(selectionTick);
  }

  private boolean composing()
  {
    Editable value = editor.getText();
    return BaseInputConnection.getComposingSpanStart(value) >= 0 ||
        BaseInputConnection.getComposingSpanEnd(value) >= 0;
  }

  private void invalidateMarkers()
  {
    verifiedSource = null;
    verifiedRanges = List.of();
    verifiedBlocks=List.of();
    verifiedTasks=List.of();
    verifiedLinks=List.of();
    verifiedCallouts=List.of();
    bitmaps=java.util.Map.of();
    refreshMarkers();
  }

  private void clearMarkers()
  {
    Editable value = editor.getText();
    for (MarkerSlot marker : markers) if(marker.attached) value.removeSpan(marker.span);
    markers.clear();
    revealedStart = revealedEnd = renderedWidth = -1;
  }

  private void planVisual(Editable value,ReplacementSpan span,int start,int end,int revealStart,int revealEnd)
  {
    if(start<0 || end>value.length() || start>=end) return;
    markers.add(new MarkerSlot(span,start,end,revealStart,revealEnd));
  }

  private void planMarkers(Editable value,int width)
  {
    for(var range:verifiedRanges)
    {
      planVisual(value,new HiddenMarker(),range.opening,range.start,range.opening,range.closing);
      planVisual(value,new HiddenMarker(),range.end,range.closing,range.opening,range.closing);
    }
    if(width>=32)
      for(var block:verifiedBlocks)
      {
        if(block.image())
        {
          Bitmap bitmap=bitmaps.get(block.reference());
          if(bitmap!=null) planVisual(value,new MarkdownBlockSpans.Photo(bitmap,width),
              block.start(),block.end(),block.start(),block.end());
        }
        else
        {
          var align=block.rows().get(1).cells();
          if(width/align.size()<24) continue;
          for(var row:block.rows())
            planVisual(value,new MarkdownBlockSpans.TableLine(row,align,width),
                row.start(),row.end(),block.start(),block.end());
        }
      }
    for(var task:verifiedTasks)
      if(!task.table) planVisual(value,new TaskMarker(task),task.offset-1,task.offset+2,
          task.offset-1,task.offset+2);
    int accent=app.organicmaps.util.ThemeUtils.getColor(editor.getContext(),
        com.google.android.material.R.attr.colorPrimary);
    for(var link:verifiedLinks)
      if(width>=32) planVisual(value,new LinkMarker(link,accent,width),link.start(),link.end(),
          link.start(),link.end());
    for(var callout:verifiedCallouts)
    {
      int end=callout.offset+callout.markerLength;
      if(width>=32) planVisual(value,new CalloutMarker(MarkdownPreview.calloutLabel(editor.getContext(),
          callout.kind),accent,width),callout.offset,end,callout.offset,end);
    }
  }

  private static boolean overlaps(MarkdownInlineStyles.Range range,List<MarkdownInlineBlocks.Block> blocks)
  {
    for(var block:blocks)
      if(range.opening<block.end() && range.closing>block.start()) return true;
    return false;
  }

  private void refreshMarkers()
  {
    if (updatingMarkers) return;
    updatingMarkers = true;
    try
    {
      main.removeCallbacks(selectionTick);
      if (!active || closed || verifiedSource == null ||
          !verifiedSource.contentEquals(editor.getText()))
      {
        clearMarkers();
        return;
      }
      boolean composition = composing();
      boolean reveal = composition || accessibility != null && accessibility.isEnabled();
      var lines = !editor.hasFocus() && !reveal ? MarkdownInlineStyles.inactiveLines() :
          MarkdownInlineStyles.activeLines(verifiedSource,
              editor.getSelectionStart(),editor.getSelectionEnd(),editor.hasFocus() && !reveal);
      int width=editor.getWidth()-editor.getCompoundPaddingLeft()-editor.getCompoundPaddingRight();
      if (revealedStart != lines.start || revealedEnd != lines.end || renderedWidth!=width)
      {
        Editable value=editor.getText();
        editor.beginBatchEdit();
        try
        {
          if(renderedWidth!=width)
          {
            clearMarkers();
            planMarkers(value,width);
          }
          // Keep unrelated spans attached and retain table layout caches when
          // revealing a different source line. No full-document span churn.
          for(var marker:markers)
          {
            boolean visible=marker.revealEnd<lines.start || marker.revealStart>lines.end;
            if(visible==marker.attached) continue;
            if(visible) value.setSpan(marker.span,marker.start,marker.end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            else value.removeSpan(marker.span);
            marker.attached=visible;
          }
        }
        finally { editor.endBatchEdit(); }
        renderedWidth=width;
        revealedStart = lines.start;
        revealedEnd = lines.end;
      }
      if (composition) main.postDelayed(selectionTick,250);
    }
    finally { updatingMarkers = false; }
  }

  /** Only the actual painted marker is actionable; never infer a task from
   * the nearest character or a stale source position. */
  private VisualHit hit(MotionEvent event)
  {
    try { return findVisual(event); }
    catch(RuntimeException ignored) { return null; } // Layout may be replaced during a text update.
  }

  private VisualHit findVisual(MotionEvent event)
  {
    if(!active || closed || composing() || accessibility!=null && accessibility.isEnabled() || verifiedSource==null ||
        !verifiedSource.contentEquals(editor.getText())) return null;
    var layout=editor.getLayout();
    if(layout==null || !verifiedSource.contentEquals(layout.getText())) return null;
    float x=event.getX()-editor.getTotalPaddingLeft()+editor.getScrollX();
    float y=event.getY()-editor.getTotalPaddingTop()+editor.getScrollY();
    if(x<0 || y<0 || y>=layout.getHeight()) return null;
    int line=layout.getLineForVertical((int)y);
    int lineStart=layout.getLineStart(line),lineEnd=layout.getLineEnd(line);
    Editable value=editor.getText();
    if(lineStart<0 || lineEnd>value.length() || lineStart>=lineEnd) return null;
    for(var marker:value.getSpans(lineStart,lineEnd,LinkMarker.class))
    {
      int start=value.getSpanStart(marker),end=value.getSpanEnd(marker);
      if(start<lineStart || end>lineEnd || start>=end ||
          layout.isRtlCharAt(start) || layout.isRtlCharAt(end-1)) continue;
      float left=layout.getPrimaryHorizontal(start),right=layout.getPrimaryHorizontal(end);
      if(right>left && x>=left && x<right)
        return new VisualHit(verifiedSource,start,generation,marker.link);
    }
    for(var marker:value.getSpans(lineStart,lineEnd,TaskMarker.class))
    {
      int start=value.getSpanStart(marker),end=value.getSpanEnd(marker);
      if(start<lineStart || end>lineEnd || start>=end) continue;
      if(layout.isRtlCharAt(start) || layout.isRtlCharAt(end-1)) continue;
      float left=layout.getPrimaryHorizontal(start),right=layout.getPrimaryHorizontal(end);
      if(right>left && x>=left && x<right)
        return new VisualHit(verifiedSource,marker.offset,generation,null);
    }
    for(var row:value.getSpans(lineStart,lineEnd,MarkdownBlockSpans.TableLine.class))
    {
      int start=value.getSpanStart(row),end=value.getSpanEnd(row);
      if(start<lineStart || end>lineEnd || start>=end || layout.isRtlCharAt(start)) continue;
      int offset=row.taskOffset(x-layout.getPrimaryHorizontal(start),y-layout.getLineTop(line),
          layout.getPaint(),verifiedSource,verifiedTasks);
      if(offset>=0) return new VisualHit(verifiedSource,offset,generation,null);
    }
    return null;
  }

  private void activate(VisualHit hit)
  {
    if(!active || closed || composing() || accessibility!=null && accessibility.isEnabled() ||
        generation!=hit.generation() ||
        !hit.source().contentEquals(editor.getText())) return;
    if(hit.link()!=null) linkAction.open(hit.source(),hit.link());
    else toggle.toggle(hit.source(),hit.offset());
  }

  private static final class LinkMarker extends ReplacementSpan implements NoCopySpan
  {
    final MarkdownNoteLinks.Inline link;
    private final int color,width;
    LinkMarker(MarkdownNoteLinks.Inline link,int color,int width)
    { this.link=link; this.color=color; this.width=width; }
    private String label(Paint paint)
    {
      return android.text.TextUtils.ellipsize(link.label(),new android.text.TextPaint(paint),
          Math.max(1,width),android.text.TextUtils.TruncateAt.END).toString();
    }
    @Override public int getSize(Paint paint,CharSequence text,int start,int end,Paint.FontMetricsInt fm)
    { return (int)Math.ceil(paint.measureText(label(paint))); }
    @Override public void draw(Canvas canvas,CharSequence text,int start,int end,float x,
        int top,int y,int bottom,Paint paint)
    {
      Paint copy=new Paint(paint);
      copy.setColor(color);
      copy.setUnderlineText(true);
      canvas.drawText(label(copy),x,y,copy);
    }
  }

  /** Render the verified header without hiding any body or altering its fold syntax. */
  private static final class CalloutMarker extends ReplacementSpan implements NoCopySpan
  {
    private final String label;
    private final int color,width;
    CalloutMarker(String label,int color,int width) { this.label=label;this.color=color;this.width=width; }
    private Paint bold(Paint paint)
    {
      Paint copy=new Paint(paint);
      copy.setTypeface(Typeface.create(paint.getTypeface(),Typeface.BOLD));
      return copy;
    }
    private String visible(Paint paint)
    {
      return android.text.TextUtils.ellipsize(label,new android.text.TextPaint(paint),width,
          android.text.TextUtils.TruncateAt.END).toString();
    }
    @Override public int getSize(Paint paint,CharSequence text,int start,int end,Paint.FontMetricsInt fm)
    { Paint p=bold(paint); return (int)Math.ceil(p.measureText(visible(p))); }
    @Override public void draw(Canvas canvas,CharSequence text,int start,int end,float x,
        int top,int y,int bottom,Paint paint)
    {
      Paint copy=bold(paint);
      copy.setColor(color);
      canvas.drawText(visible(copy),x,y,copy);
    }
  }

  private void clearStyles()
  {
    Editable value = editor.getText();
    for (CharacterStyle span : applied) value.removeSpan(span);
    applied.clear();
  }

  private void add(Editable value, CharacterStyle span, MarkdownInlineStyles.Range range)
  {
    value.setSpan(span,range.start,range.end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    applied.add(span);
  }

  private void apply(List<MarkdownInlineStyles.Range> ranges)
  {
    clearStyles();
    Editable value = editor.getText();
    for (var range : ranges)
    {
      if (range.start < 0 || range.end > value.length() || range.start >= range.end) continue;
      switch (range.kind)
      {
        case BOLD -> add(value,new StyleSpan(Typeface.BOLD),range);
        case ITALIC -> add(value,new StyleSpan(Typeface.ITALIC),range);
        case STRIKE -> add(value,new StrikethroughSpan(),range);
        case CODE -> add(value,new TypefaceSpan("monospace"),range);
        case HEADING -> {
          add(value,new StyleSpan(Typeface.BOLD),range);
          add(value,new RelativeSizeSpan(Math.max(1.05f,1.55f-0.09f*(range.level-1))),range);
        }
      }
    }
  }

  private void start()
  {
    if (closed || !active || running || !pending) return;
    if (composing())
    {
      main.postDelayed(tick,250);
      return;
    }
    String source = editor.getText().toString();
    Context context=editor.getContext().getApplicationContext();
    pending = false;
    long token = generation;
    running = true;
    worker.execute(() -> {
      List<MarkdownInlineStyles.Range> ranges;
      List<MarkdownInlineBlocks.Block> blocks;
      List<MarkdownTasks.Task> tasks;
      List<MarkdownNoteLinks.Inline> links;
      List<MarkdownCallouts.Callout> callouts;
      java.util.Map<String,Bitmap> decoded=new java.util.HashMap<>();
      try
      {
        // All five proof passes read the original AST without modifying it.
        // Tagged variants still receive independent parses.
        org.commonmark.node.Node[] original={null};
        java.util.function.Function<String,org.commonmark.node.Node> parse=input->{
          if(!source.equals(input)) return parser.parse(input);
          if(original[0]==null) original[0]=parser.parse(source);
          return original[0];
        };
        blocks=MarkdownInlineBlocks.prepare(source,parse);
        tasks=List.copyOf(MarkdownTasks.prepare(source,parse).tasks.values());
        // Keep image decode work bounded; table previews do not decode images.
        int count=0;
        var seen=new java.util.HashSet<String>();
        for(var block:blocks)
          if(generation==token && block.image() && seen.add(block.reference()) && count++<4)
          {
            Bitmap bitmap=MarkdownImages.inlineBitmap(context,block.reference());
            if(bitmap!=null) decoded.put(block.reference(),bitmap);
          }
        var exactBlocks=blocks;
        links=MarkdownNoteLinks.inline(source,parse).stream()
            .filter(l->exactBlocks.stream().noneMatch(b->l.start()<b.end() && l.end()>b.start())).toList();
        var linkRanges=links;
        callouts=List.copyOf(MarkdownCallouts.prepare(source,parse.apply(source),parse).blocks.values());
        var calloutRanges=callouts;
        ranges=MarkdownInlineStyles.prepare(source,parse).stream()
            .filter(r->!overlaps(r,exactBlocks))
            .filter(r->linkRanges.stream().noneMatch(l->r.opening<l.end() && r.closing>l.start()))
            .filter(r->calloutRanges.stream().noneMatch(c->r.opening<c.offset+c.markerLength && r.closing>c.offset))
            .toList();
      }
      catch (RuntimeException | StackOverflowError ignored) { ranges=List.of(); blocks=List.of(); tasks=List.of(); links=List.of(); callouts=List.of(); decoded.clear(); }
      final var result = ranges;
      final var blockResult=blocks;
      final var taskResult=tasks;
      final var linkResult=links;
      final var calloutResult=callouts;
      final var bitmapResult=java.util.Map.copyOf(decoded);
      main.post(() -> {
        running = false;
        if (closed || !active) return;
        if (generation == token && source.contentEquals(editor.getText()))
        {
          if (composing()) pending = true;
          else
          {
            editor.beginBatchEdit();
            try {
            invalidateMarkers();
            apply(result);
            verifiedSource = source;
            verifiedRanges = result;
            verifiedBlocks=blockResult;
            verifiedTasks=taskResult;
            verifiedLinks=linkResult;
            verifiedCallouts=calloutResult;
            bitmaps=bitmapResult;
            refreshMarkers();
            } finally { editor.endBatchEdit(); }
          }
        }
        if (pending)
        {
          main.removeCallbacks(tick);
          main.postDelayed(tick,250);
        }
      });
    });
  }

  void hide()
  {
    active = false;
    generation++;
    pending = false;
    main.removeCallbacks(tick);
    main.removeCallbacks(selectionTick);
    invalidateMarkers();
    clearStyles();
  }

  void close()
  {
    closed = true;
    if(accessibility!=null) accessibility.removeAccessibilityStateChangeListener(accessibilityChanged);
    editor.inline=null;
    editor.setSelectionListener(null);
    editor.setWidthListener(null);
    hide();
    worker.shutdownNow();
  }
}
