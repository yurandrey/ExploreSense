package app.organicmaps.settings;

import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.Spanned;
import android.text.style.CharacterStyle;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.inputmethod.BaseInputConnection;
import android.widget.EditText;
import app.organicmaps.workspace.MarkdownInlineStyles;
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
  private final EditText editor;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final Parser parser = Parser.builder().extensions(
      List.of(TablesExtension.create(),StrikethroughExtension.create())).build();
  private final List<CharacterStyle> applied = new ArrayList<>();
  private final Runnable tick = this::start;
  private String pending;
  private long generation;
  private boolean active, running, closed;

  MarkdownInlineEditor(EditText editor) { this.editor = editor; }

  void request()
  {
    if (closed) return;
    active = true;
    generation++;
    pending = editor.getText().toString();
    main.removeCallbacks(tick);
    main.postDelayed(tick,250);
  }

  private boolean composing()
  {
    Editable value = editor.getText();
    return BaseInputConnection.getComposingSpanStart(value) >= 0 ||
        BaseInputConnection.getComposingSpanEnd(value) >= 0;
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
    pending = null;
    long token = generation;
    running = true;
    worker.execute(() -> {
      List<MarkdownInlineStyles.Range> ranges;
      try { ranges = MarkdownInlineStyles.prepare(source,parser::parse); }
      catch (RuntimeException | StackOverflowError ignored) { ranges = List.of(); }
      final var result = ranges;
      main.post(() -> {
        running = false;
        if (closed || !active) return;
        if (generation == token && source.contentEquals(editor.getText()))
        {
          if (composing()) pending = source;
          else apply(result);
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
    clearStyles();
  }

  void close()
  {
    closed = true;
    hide();
    worker.shutdownNow();
  }
}
