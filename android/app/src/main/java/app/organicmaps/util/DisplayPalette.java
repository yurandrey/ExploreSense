package app.organicmaps.util;

import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import androidx.annotation.NonNull;
import app.organicmaps.R;
import app.organicmaps.sdk.util.Config;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Applies a local display transform to ordinary Android content.
 * SurfaceView/TextureView are never filtered here: the native map has its own pass.
 * Each window owns its state, so no activity or dialog is retained globally.
 */
public final class DisplayPalette
{
  private DisplayPalette() {}

  public static void apply(@NonNull Window window, @NonNull String theme)
  {
    applyToRoot(window.findViewById(android.R.id.content), theme);
  }

  /** Dialog decorations, including their backgrounds, belong to the app window. */
  public static void applyDialog(@NonNull Window window, @NonNull String theme)
  {
    applyToRoot(window.getDecorView(), theme);
  }

  private static void applyToRoot(View root, String theme)
  {
    if (root == null)
      return;
    PaletteState state = (PaletteState) root.getTag(R.id.es_palette_state);
    boolean red = Config.UiTheme.RED_NIGHT.equals(theme);
    boolean contrast = Config.UiTheme.isHighContrast(theme);
    if (!red && !contrast)
    {
      if (state != null)
      {
        state.dispose();
        root.setTag(R.id.es_palette_state, null);
      }
      return;
    }
    if (state == null)
    {
      state = new PaletteState(root);
      root.setTag(R.id.es_palette_state, state);
    }
    state.setMode(red ? 1 : Config.UiTheme.HIGH_CONTRAST_DARK.equals(theme) ? 3 : 2);
  }

  private static Paint paintFor(int mode)
  {
    float[] matrix;
    if (mode == 1)
    {
      matrix = new float[] {
          .70f * .2126f, .70f * .7152f, .70f * .0722f, 0, 0,
          0, 0, 0, 0, 0,
          0, 0, 0, 0, 0,
          0, 0, 0, 1, 0
      };
    }
    else
    {
      float r = .90f * .2126f, g = .90f * .7152f, b = .90f * .0722f;
      float pivot = mode == 3 ? .12f : .90f;
      float offset = -.90f * pivot * 255f;
      matrix = new float[] {
          1 + r, g, b, 0, offset,
          r, 1 + g, b, 0, offset,
          r, g, 1 + b, 0, offset,
          0, 0, 0, 1, 0
      };
    }
    Paint paint = new Paint();
    paint.setColorFilter(new ColorMatrixColorFilter(matrix));
    return paint;
  }

  private static final class PaletteState implements ViewTreeObserver.OnGlobalLayoutListener
  {
    private final View mRoot;
    private final Set<View> mOwned = Collections.newSetFromMap(new IdentityHashMap<>());
    private int mMode;
    private Paint mPaint;

    PaletteState(View root)
    {
      mRoot = root;
      root.getViewTreeObserver().addOnGlobalLayoutListener(this);
    }

    void setMode(int mode)
    {
      if (mMode != mode)
      {
        mMode = mode;
        mPaint = paintFor(mode);
        for (View v : mOwned)
          v.setLayerPaint(mPaint);
      }
      onGlobalLayout();
    }

    private boolean markSurfaceAncestors(View view, Set<View> excluded)
    {
      boolean contains = view instanceof SurfaceView || view instanceof TextureView;
      if (view instanceof ViewGroup group)
        for (int i = 0; i < group.getChildCount(); ++i)
          contains |= markSurfaceAncestors(group.getChildAt(i), excluded);
      if (contains)
        excluded.add(view);
      return contains;
    }

    private void collectTargets(View view, Set<View> excluded, Set<View> targets)
    {
      if (excluded.contains(view))
      {
        if (view instanceof ViewGroup group)
          for (int i = 0; i < group.getChildCount(); ++i)
            collectTargets(group.getChildAt(i), excluded, targets);
      }
      else if (mOwned.contains(view) || view.getLayerType() == View.LAYER_TYPE_NONE)
        targets.add(view);
      else if (view instanceof ViewGroup group)
      {
        // Do not replace an explicitly configured rendering layer.
        for (int i = 0; i < group.getChildCount(); ++i)
          collectTargets(group.getChildAt(i), excluded, targets);
      }
    }

    @Override
    public void onGlobalLayout()
    {
      Set<View> excluded = Collections.newSetFromMap(new IdentityHashMap<>());
      Set<View> targets = Collections.newSetFromMap(new IdentityHashMap<>());
      markSurfaceAncestors(mRoot, excluded);
      collectTargets(mRoot, excluded, targets);
      for (View old : new ArrayList<>(mOwned))
        if (!targets.contains(old))
        {
          old.setLayerType(View.LAYER_TYPE_NONE, null);
          mOwned.remove(old);
        }
      for (View view : targets)
        if (mOwned.add(view))
          view.setLayerType(View.LAYER_TYPE_HARDWARE, mPaint);
    }

    void dispose()
    {
      if (mRoot.getViewTreeObserver().isAlive())
        mRoot.getViewTreeObserver().removeOnGlobalLayoutListener(this);
      for (View view : mOwned)
        view.setLayerType(View.LAYER_TYPE_NONE, null);
      mOwned.clear();
    }
  }
}
