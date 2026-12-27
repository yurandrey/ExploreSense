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
    SourceView(Context context) { super(context); }
    void setSelectionListener(Runnable listener) { selectionListener = listener; }
    void setWidthListener(Runnable listener) { widthListener = listener; }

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

  private final SourceView editor;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final Parser parser = Parser.builder().extensions(
      List.of(TablesExtension.create(),StrikethroughExtension.create())).build();
  private final List<CharacterStyle> applied = new ArrayList<>();
  private final Runnable tick = this::start;
  private final Runnable selectionTick = this::refreshMarkers;
  private final List<ReplacementSpan> markers = new ArrayList<>();
  private List<MarkdownInlineBlocks.Block> verifiedBlocks=List.of();
  private java.util.Map<String,Bitmap> bitmaps=java.util.Map.of();
  private int renderedWidth=-1;
  private List<MarkdownInlineStyles.Range> verifiedRanges = List.of();
  private String verifiedSource;
  private int revealedStart = -1, revealedEnd = -1;
  private boolean updatingMarkers;
  private String pending;
  private long generation;
  private boolean active, running, closed;

  MarkdownInlineEditor(SourceView editor)
  {
    this.editor = editor;
    editor.setSelectionListener(this::refreshMarkers);
    editor.setWidthListener(()->main.post(selectionTick));
  }

  void request()
  {
    if (closed) return;
    active = true;
    generation++;
    pending = editor.getText().toString();
    if (!pending.equals(verifiedSource))
    {
      invalidateMarkers();
      clearStyles();
    }
    else
    {
      pending = null;
      refreshMarkers();
    }
    main.removeCallbacks(tick);
    main.postDelayed(tick,250);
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
    bitmaps=java.util.Map.of();
    refreshMarkers();
  }

  private void clearMarkers()
  {
    Editable value = editor.getText();
    for (ReplacementSpan span : markers) value.removeSpan(span);
    markers.clear();
    revealedStart = revealedEnd = renderedWidth = -1;
  }

  private void addMarker(Editable value, int start, int end)
  {
    if (start >= end) return;
    addVisual(value,new HiddenMarker(),start,end);
  }

  private void addVisual(Editable value,ReplacementSpan span,int start,int end)
  {
    if(start<0 || end>value.length() || start>=end) return;
    value.setSpan(span,start,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    markers.add(span);
  }

  private void addBlocks(Editable value,MarkdownInlineStyles.ActiveLines lines,int width)
  {
    if(width<32) return;
    for(var block:verifiedBlocks)
    {
      if(!block.hidden(lines)) continue;
      if(block.image())
      {
        Bitmap bitmap=bitmaps.get(block.reference());
        if(bitmap!=null) addVisual(value,new MarkdownBlockSpans.Photo(bitmap,width),block.start(),block.end());
      }
      else
      {
        var align=block.rows().get(1).cells();
        if(width/align.size()<24) continue;
        for(var row:block.rows())
          addVisual(value,new MarkdownBlockSpans.TableLine(row,align,width),row.start(),row.end());
      }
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
      AccessibilityManager accessibility = (AccessibilityManager) editor.getContext()
          .getSystemService(Context.ACCESSIBILITY_SERVICE);
      boolean composition = composing();
      boolean reveal = composition || accessibility != null && accessibility.isEnabled();
      var lines = MarkdownInlineStyles.activeLines(verifiedSource,
          editor.getSelectionStart(),editor.getSelectionEnd(),editor.hasFocus() && !reveal);
      int width=editor.getWidth()-editor.getCompoundPaddingLeft()-editor.getCompoundPaddingRight();
      if (revealedStart != lines.start || revealedEnd != lines.end || renderedWidth!=width)
      {
        clearMarkers();
        Editable value = editor.getText();
        for (var range : verifiedRanges)
          if (lines.hides(range))
          {
            addMarker(value,range.opening,range.start);
            addMarker(value,range.end,range.closing);
          }
        addBlocks(value,lines,width);
        renderedWidth=width;
        revealedStart = lines.start;
        revealedEnd = lines.end;
      }
      if (composition) main.postDelayed(selectionTick,250);
    }
    finally { updatingMarkers = false; }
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
    if (closed || !active || running || pending == null) return;
    if (composing())
    {
      main.postDelayed(tick,250);
      return;
    }
    String source = pending;
    Context context=editor.getContext().getApplicationContext();
    pending = null;
    long token = generation;
    running = true;
    worker.execute(() -> {
      List<MarkdownInlineStyles.Range> ranges;
      List<MarkdownInlineBlocks.Block> blocks;
      java.util.Map<String,Bitmap> decoded=new java.util.HashMap<>();
      try
      {
        blocks=MarkdownInlineBlocks.prepare(source,parser::parse);
        // Keep image decode work bounded; table previews do not decode images.
        int count=0;
        var seen=new java.util.HashSet<String>();
        for(var block:blocks)
          if(block.image() && seen.add(block.reference()) && count++<4)
          {
            Bitmap bitmap=MarkdownImages.inlineBitmap(context,block.reference());
            if(bitmap!=null) decoded.put(block.reference(),bitmap);
          }
        var exactBlocks=blocks;
        ranges=MarkdownInlineStyles.prepare(source,parser::parse).stream()
            .filter(r->!overlaps(r,exactBlocks)).toList();
      }
      catch (RuntimeException | StackOverflowError ignored) { ranges=List.of(); blocks=List.of(); decoded.clear(); }
      final var result = ranges;
      final var blockResult=blocks;
      final var bitmapResult=java.util.Map.copyOf(decoded);
      main.post(() -> {
        running = false;
        if (closed || !active) return;
        if (generation == token && source.contentEquals(editor.getText()))
        {
          if (composing()) pending = source;
          else
          {
            invalidateMarkers();
            apply(result);
            verifiedSource = source;
            verifiedRanges = result;
            verifiedBlocks=blockResult;
            bitmaps=bitmapResult;
            refreshMarkers();
          }
        }
        if (pending != null)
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
    pending = null;
    main.removeCallbacks(tick);
    main.removeCallbacks(selectionTick);
    invalidateMarkers();
    clearStyles();
  }

  void close()
  {
    closed = true;
    editor.setSelectionListener(null);
    editor.setWidthListener(null);
    hide();
    worker.shutdownNow();
  }
}
