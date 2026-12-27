package app.organicmaps.settings;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.Spanned;
import android.widget.TextView;
import androidx.annotation.NonNull;
import io.noties.markwon.AbstractMarkwonPlugin;
import io.noties.markwon.Markwon;
import io.noties.markwon.MarkwonConfiguration;
import io.noties.markwon.MarkwonSpansFactory;
import io.noties.markwon.image.ImageProps;
import org.commonmark.node.Image;
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin;
import io.noties.markwon.ext.tables.TablePlugin;
import io.noties.markwon.ext.tasklist.TaskListPlugin;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Native, read-only rendering. All calls except parsing/rendering are on the UI thread.
 * At most one render is running; newer input replaces the pending request. */
final class MarkdownPreview
{
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final Markwon markwon;
  private final TextView view;
  private final Runnable tick = this::start;
  private String pending;
  private long generation;
  private boolean running, closed;

  MarkdownPreview(Context context, TextView view)
  {
    this.view = view;
    MarkdownImages images = new MarkdownImages(context);
    markwon = Markwon.builder(context)
        .usePlugin(StrikethroughPlugin.create())
        .usePlugin(TablePlugin.create(context))
        .usePlugin(TaskListPlugin.create(context))
        .usePlugin(new AbstractMarkwonPlugin()
        {
          @Override public void configureConfiguration(@NonNull MarkwonConfiguration.Builder builder)
          {
            // No implicit intents or navigation, including file/content/custom schemes.
            // No generic image loader or HTML plugin is installed.
            builder.linkResolver((target, link) -> {});
          }

          @Override public void beforeRender(@NonNull org.commonmark.node.Node node)
          {
            images.beginRender();
          }

          @Override public void configureSpansFactory(@NonNull MarkwonSpansFactory.Builder builder)
          {
            builder.setFactory(Image.class, (configuration, props) ->
                images.span(ImageProps.DESTINATION.get(props)));
          }
        })
        .build();
  }

  void request(String text)
  {
    if (closed) return;
    generation++;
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
    running = true;
    worker.execute(() -> {
      Spanned rendered;
      try { rendered = markwon.toMarkdown(source); }
      catch (RuntimeException | StackOverflowError ex) { rendered = null; }
      final Spanned result = rendered;
      main.post(() -> {
        running = false;
        if (closed) return;
        if (generation == token)
        {
          try
          {
            if (result == null) view.setText(source);
            else markwon.setParsedMarkdown(view, result);
          }
          catch (RuntimeException | StackOverflowError ex) { view.setText(source); }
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
