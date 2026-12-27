package app.organicmaps.settings;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Spanned;
import android.text.SpannableString;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.LeadingMarginSpan;
import android.widget.TextView;
import androidx.annotation.NonNull;
import io.noties.markwon.AbstractMarkwonPlugin;
import io.noties.markwon.Markwon;
import io.noties.markwon.MarkwonConfiguration;
import io.noties.markwon.MarkwonSpansFactory;
import io.noties.markwon.MarkwonVisitor;
import io.noties.markwon.core.CoreProps;
import app.organicmaps.workspace.MarkdownTasks;
import app.organicmaps.workspace.MarkdownNoteLinks;
import app.organicmaps.workspace.MarkdownCallouts;
import app.organicmaps.workspace.MarkdownCodeHighlight;
import app.organicmaps.R;
import io.noties.markwon.image.ImageProps;
import org.commonmark.node.Image;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.ListItem;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Text;
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin;
import io.noties.markwon.ext.tables.TablePlugin;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Native rendering with source-verified checkbox actions. All calls except parsing/rendering are on the UI thread.
 * At most one render is running; newer input replaces the pending request. */
final class MarkdownPreview
{
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final Markwon markwon;
  private final TextView view;
  private final MarkdownTaskMovement movement;
  private final TaskToggle toggle;
  private final NoteOpen open;
  // Accessed only by the serialized rendering worker.
  private MarkdownTasks.Plan taskPlan;
  private MarkdownNoteLinks.Plan linkPlan;
  private MarkdownCallouts.Plan calloutPlan;
  private java.util.Map<Integer,Boolean> renderFolds=java.util.Map.of();
  private final MarkdownCallouts.FoldState folds=new MarkdownCallouts.FoldState();
  private final String expandLabel,collapseLabel;
  private final boolean darkBackground;
  private final String[] calloutLabels;
  private String renderSource;
  private long renderGeneration;
  private final Runnable tick = this::start;
  private String pending;
  private long generation;
  private boolean running, closed;

  @FunctionalInterface interface TaskToggle { void toggle(String reviewedSource, int offset); }

  @FunctionalInterface interface NoteOpen { void open(String source, MarkdownNoteLinks.Ref ref); }

  MarkdownPreview(Context context, TextView view, TaskToggle toggle, NoteOpen open)
  {
    this.view = view;
    this.toggle = toggle;
    this.open = open;
    expandLabel=context.getString(R.string.es_notes_callout_expand);
    collapseLabel=context.getString(R.string.es_notes_callout_collapse);
    int textColor=view.getCurrentTextColor();
    darkBackground=(Color.red(textColor)*299+Color.green(textColor)*587+Color.blue(textColor)*114)>128000;
    calloutLabels=new String[MarkdownCallouts.Kind.values().length];
    for(var type:MarkdownCallouts.Kind.values())
      calloutLabels[type.ordinal()]=calloutLabel(context,type);
    TablePlugin tables = TablePlugin.create(context);
    movement = new MarkdownTaskMovement(view, tables.theme().tableCellPadding());
    MarkdownImages images = new MarkdownImages(context);
    markwon = Markwon.builder(context)
        .usePlugin(StrikethroughPlugin.create())
        .usePlugin(tables)
        .usePlugin(new AbstractMarkwonPlugin()
        {
          @Override public void configureConfiguration(@NonNull MarkwonConfiguration.Builder builder)
          {
            // No implicit intents or navigation, including file/content/custom schemes.
            // No generic image loader or HTML plugin is installed.
            builder.linkResolver((target, link) -> {});
            builder.syntaxHighlight((info,code)->highlightCode(info,code));
          }

          @Override public void beforeRender(@NonNull org.commonmark.node.Node node)
          {
            images.beginRender();
          }

          @Override public void configureVisitor(@NonNull MarkwonVisitor.Builder builder)
          {
            builder.on(Text.class, (visitor, text) -> {
              var task = taskPlan == null ? null : taskPlan.tasks.get(text);
              if (task == null)
              {
                var callout=calloutPlan==null?null:calloutPlan.headers.get(text);
                if (callout==null) appendText(visitor,text,0);
                else
                {
                  if(callout.fold!=MarkdownCallouts.Fold.NONE)
                  {
                    int actionStart=visitor.length();
                    visitor.builder().append(callout.collapsed(renderFolds)?expandLabel:collapseLabel);
                    final String source=renderSource;
                    final long token=renderGeneration;
                    visitor.setSpans(actionStart,new MarkdownTaskMovement.TaskSpan(()->{
                      if(!closed && generation==token && view.isShown() && folds.toggle(source,callout))
                        request(source);
                    },false));
                    visitor.builder().append("  ");
                  }
                  int start=visitor.length();
                  visitor.builder().append(calloutLabels[callout.kind.ordinal()]);
                  visitor.setSpans(start,new StyleSpan(Typeface.BOLD));
                  visitor.setSpans(start,new ForegroundColorSpan(calloutColor(callout.kind)));
                  appendText(visitor,text,callout.markerLength);
                }
                return;
              }
              String literal = text.getLiteral();
              // For the optional "- [ ]" table spelling, omit the dash visually.
              int start = visitor.length();
              visitor.builder().append(task.checked ? "\u2611" : "\u2610");
              final String source = renderSource;
              final long token = renderGeneration;
              visitor.setSpans(start,new MarkdownTaskMovement.TaskSpan(() -> {
                if (!closed && generation == token && view.isShown())
                  toggle.toggle(source,task.offset);
              }));
              appendText(visitor,text,task.textOffset+3);
            });

            builder.on(BlockQuote.class, (visitor, quote) -> {
              visitor.blockStart(quote);
              int start=visitor.length();
              var callout=calloutPlan==null?null:calloutPlan.blocks.get(quote);
              if(callout!=null && callout.collapsed(renderFolds))
              {
                for(Node node:callout.title) node.accept(visitor);
              }
              else visitor.visitChildren(quote);
              visitor.setSpansForNodeOptional(quote,start);
              if (callout!=null && visitor.length()>start)
                visitor.setSpans(start,new BackgroundColorSpan(
                    (calloutColor(callout.kind)&0x00ffffff)|0x18000000));
              visitor.blockEnd(quote);
            });

            builder.on(Link.class, (visitor, link) -> {
              int start=visitor.length();
              visitor.visitChildren(link);
              var ref=linkPlan==null?null:linkPlan.links.get(link);
              if (ref!=null) visitor.setSpans(start,linkSpan(ref));
              else
              {
                // All other links remain inert, even if formatted by Markwon.
                CoreProps.LINK_DESTINATION.set(visitor.renderProps(),link.getDestination());
                visitor.setSpansForNodeOptional(link,start);
              }
            });

            // Preserve list indentation and normal numbering. A mapped task
            // has its own inline checkbox instead of a duplicate bullet.
            builder.on(ListItem.class, (visitor, item) -> {
              int start = visitor.length();
              Node first = item.getFirstChild();
              boolean task = taskPlan != null && first != null &&
                  first.getFirstChild() instanceof Text text && taskPlan.tasks.containsKey(text);
              visitor.visitChildren(item);
              if (item.getParent() instanceof OrderedList ordered)
              {
                int number = ordered.getStartNumber();
                ordered.setStartNumber(number+1);
                CoreProps.LIST_ITEM_TYPE.set(visitor.renderProps(),CoreProps.ListItemType.ORDERED);
                CoreProps.ORDERED_LIST_ITEM_NUMBER.set(visitor.renderProps(),number);
              }
              else
              {
                int level = 0;
                for (Node p = item.getParent(); p != null; p = p.getParent())
                  if (p instanceof ListItem) level++;
                CoreProps.LIST_ITEM_TYPE.set(visitor.renderProps(),CoreProps.ListItemType.BULLET);
                CoreProps.BULLET_LIST_ITEM_LEVEL.set(visitor.renderProps(),level);
              }
              if (task)
                visitor.setSpans(start,new LeadingMarginSpan.Standard(visitor.configuration().theme().getBlockMargin()));
              else visitor.setSpansForNodeOptional(item,start);
              if (visitor.hasNext(item)) visitor.ensureNewLine();
            });
          }

          @Override public void configureSpansFactory(@NonNull MarkwonSpansFactory.Builder builder)
          {
            builder.setFactory(Image.class, (configuration, props) ->
                images.span(ImageProps.DESTINATION.get(props)));
          }
        })
        .build();
  }

  static String calloutLabel(Context context,MarkdownCallouts.Kind kind)
  {
    return context.getString(switch(kind)
    {
      case NOTE -> R.string.es_notes_callout_note;
      case TIP -> R.string.es_notes_callout_tip;
      case INFO -> R.string.es_notes_callout_info;
      case IMPORTANT -> R.string.es_notes_callout_important;
      case WARNING -> R.string.es_notes_callout_warning;
      case CAUTION -> R.string.es_notes_callout_caution;
      case SUCCESS -> R.string.es_notes_callout_success;
      case QUESTION -> R.string.es_notes_callout_question;
      case EXAMPLE -> R.string.es_notes_callout_example;
      case QUOTE -> R.string.es_notes_callout_quote;
    });
  }

  private int calloutColor(MarkdownCallouts.Kind kind)
  {
    return switch(kind)
    {
      case TIP,SUCCESS -> darkBackground?0xff86d7a4:0xff176c38;
      case WARNING -> darkBackground?0xffffcc80:0xff925500;
      case CAUTION -> darkBackground?0xffff9a9a:0xffa12626;
      case IMPORTANT,EXAMPLE -> darkBackground?0xffd0b4ff:0xff6542a0;
      default -> darkBackground?0xff9ecbff:0xff245b9b;
    };
  }

  private CharSequence highlightCode(String info,String code)
  {
    var tokens=MarkdownCodeHighlight.tokens(info,code);
    if(tokens.isEmpty()) return code;
    SpannableString styled=new SpannableString(code);
    for(var token:tokens)
    {
      int color=switch(token.kind())
      {
        case KEYWORD -> darkBackground?0xffd0b4ff:0xff6542a0;
        case STRING -> darkBackground?0xff86d7a4:0xff176c38;
        case COMMENT -> darkBackground?0xffb0b8c2:0xff5d6670;
        case NUMBER -> darkBackground?0xffffcc80:0xff925500;
      };
      styled.setSpan(new ForegroundColorSpan(color),token.start(),token.end(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
    return styled;
  }

  private MarkdownTaskMovement.TaskSpan linkSpan(MarkdownNoteLinks.Ref ref)
  {
    String source=renderSource;
    long token=renderGeneration;
    return new MarkdownTaskMovement.TaskSpan(() -> {
      if (!closed && generation==token && view.isShown()) open.open(source,ref);
    },false);
  }

  private void appendText(MarkwonVisitor visitor, Text text, int from)
  {
    String literal=text.getLiteral();
    var pieces=linkPlan==null?null:linkPlan.wiki.get(text);
    if (pieces!=null)
      for (var piece:pieces)
      {
        if (piece.start<from) continue;
        visitor.builder().append(literal.substring(from,piece.start));
        int start=visitor.length();
        visitor.builder().append(piece.ref.label);
        visitor.setSpans(start,linkSpan(piece.ref));
        from=piece.end;
      }
    visitor.builder().append(literal.substring(from));
  }

  void request(String text)
  {
    if (closed) return;
    generation++;
    folds.select(text);
    pending = text;
    main.removeCallbacks(tick);
    main.postDelayed(tick, 250);
  }

  void hide()
  {
    generation++;
    pending = null;
    main.removeCallbacks(tick);
  }

  private void start()
  {
    if (closed || running || pending == null) return;
    String source = pending;
    pending = null;
    long token = generation;
    var foldSnapshot=folds.snapshot();
    running = true;
    worker.execute(() -> {
      Spanned rendered;
      boolean interactive = false;
      try
      {
        taskPlan = MarkdownTasks.prepare(source,markwon::parse);
        linkPlan = MarkdownNoteLinks.prepare(source,taskPlan.document,markwon::parse);
        calloutPlan = MarkdownCallouts.prepare(source,taskPlan.document,markwon::parse);
        renderFolds=foldSnapshot;
        renderSource = source;
        renderGeneration = token;
        rendered = markwon.render(taskPlan.document);
        interactive = !taskPlan.tasks.isEmpty() || !linkPlan.wiki.isEmpty() || !linkPlan.links.isEmpty() ||
            calloutPlan.blocks.values().stream().anyMatch(c->c.fold!=MarkdownCallouts.Fold.NONE);
        if (rendered.length() == 0 && !source.isEmpty()) rendered = null;
      }
      catch (RuntimeException | StackOverflowError ex) { rendered = null; }
      finally { taskPlan = null; linkPlan = null; calloutPlan = null; renderFolds=java.util.Map.of(); renderSource = null; }
      final Spanned result = rendered;
      final boolean clickable = result != null && interactive;
      main.post(() -> {
        running = false;
        if (closed) return;
        if (generation == token)
        {
          try
          {
            // Retain the reader's existing text selection for documents
            // without interactive tasks. Checkbox documents use exact tap
            // handling; the existing Copy action still exposes raw text.
            if (view.isTextSelectable() == clickable) view.setTextIsSelectable(!clickable);
            if (result == null) view.setText(source);
            else markwon.setParsedMarkdown(view, result);
            if (clickable) view.setMovementMethod(movement);
          }
          catch (RuntimeException | StackOverflowError ex)
          {
            view.setTextIsSelectable(true);
            view.setText(source);
          }
        }
        if (pending != null)
        {
          main.removeCallbacks(tick);
          main.postDelayed(tick, 250);
        }
      });
    });
  }

  void close()
  {
    closed = true;
    hide();
    worker.shutdownNow();
  }
}
