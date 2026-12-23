package app.organicmaps.maplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.Config;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Overview highlighting based on the shipped country polygons, not rectangular extents. */
public final class DownloadedAreasView extends View
{
  private static final long UPDATE_MS = 150;
  private static final int NO_SUBSCRIPTION = -1;
  private record Ring(Path path, RectF bounds) {}
  private final List<Ring> mRings = new ArrayList<>();
  private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Matrix mTransform = new Matrix();
  private final RectF mViewport = new RectF();
  private final Runnable mRefresh = this::refresh;
  private boolean mActive;
  private boolean mDirty = true;
  private boolean mDraw;
  private double[] mLastProjection;
  private int mStorageSlot = NO_SUBSCRIPTION;
  private final MapManager.StorageCallback mStorage = new MapManager.StorageCallback()
  {
    @Override public void onStatusChanged(List<MapManager.StorageCallbackData> data) { mDirty = true; }
    @Override public void onProgress(String id, long localSize, long remoteSize) {}
  };

  public DownloadedAreasView(Context context, @Nullable AttributeSet attrs)
  {
    super(context, attrs);
    setClickable(false);
    setFocusable(false);
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    mFill.setStyle(Paint.Style.FILL);
    mStroke.setStyle(Paint.Style.STROKE);
    mStroke.setStrokeJoin(Paint.Join.ROUND);
  }

  public void setActive(boolean active)
  {
    removeCallbacks(mRefresh);
    mActive = active;
    if (!active)
    {
      if (mStorageSlot != NO_SUBSCRIPTION)
        MapManager.nativeUnsubscribe(mStorageSlot);
      mStorageSlot = NO_SUBSCRIPTION;
      mRings.clear();
      mDirty = true;
      mDraw = false;
      mLastProjection = null;
      invalidate();
      return;
    }
    refresh();
  }

  private void refresh()
  {
    if (!mActive)
      return;
    if (!Map.isEngineCreated() || !Config.isDownloadedAreasEnabled() || !isShown() ||
        RoutingController.get().isPlanning() || RoutingController.get().isNavigating())
    {
      clearDisplay();
      postDelayed(mRefresh, UPDATE_MS);
      return;
    }
    if (mStorageSlot == NO_SUBSCRIPTION)
      mStorageSlot = MapManager.nativeSubscribe(mStorage);

    double[] projection = Framework.nativeGetDownloadedRegionTransform();
    if (projection == null || projection.length != 10)
      clearDisplay();
    else
    {
      boolean changed = mDirty || !Arrays.equals(projection, mLastProjection);
      if (mDirty)
      {
        mRings.clear();
        float[][] rings = Framework.nativeGetDownloadedRegionBorders();
        if (rings != null)
          for (float[] coords : rings)
          {
            if (coords == null || coords.length < 6 || (coords.length & 1) != 0)
              continue;
            Path path = new Path();
            path.moveTo(coords[0], coords[1]);
            for (int i = 2; i < coords.length; i += 2)
              path.lineTo(coords[i], coords[i + 1]);
            path.close();
            RectF bounds = new RectF();
            path.computeBounds(bounds, true);
            mRings.add(new Ring(path, bounds));
          }
        mDirty = false;
      }
      if (changed || !mDraw)
      {
        mLastProjection = projection;
        mTransform.setValues(new float[] {(float) projection[0], (float) projection[1], (float) projection[2],
            (float) projection[3], (float) projection[4], (float) projection[5], 0, 0, 1});
        mViewport.set((float) projection[6], (float) projection[7],
            (float) projection[8], (float) projection[9]);
        double scale = Math.hypot(projection[0], projection[3]);
        mDraw = scale > 0 && !Double.isInfinite(scale) && !Double.isNaN(scale);
        if (mDraw)
          mStroke.setStrokeWidth((float) (getResources().getDisplayMetrics().density * 1.25 / scale));
        invalidate();
      }
    }
    postDelayed(mRefresh, UPDATE_MS);
  }

  private void clearDisplay()
  {
    if (mDraw)
    {
      mDraw = false;
      invalidate();
    }
  }

  @Override
  protected void onDetachedFromWindow()
  {
    setActive(false);
    super.onDetachedFromWindow();
  }

  @Override
  protected void onDraw(@NonNull Canvas canvas)
  {
    super.onDraw(canvas);
    if (!mDraw)
      return;

    String theme = Config.UiTheme.getCurrent();
    boolean dark = Config.UiTheme.isNight(theme);
    mFill.setColor(dark ? 0x2858F0A0 : 0x2045A46C);
    mStroke.setColor(dark ? 0xBC77EFB1 : 0xBC286B42);
    int save = canvas.save();
    canvas.concat(mTransform);
    for (Ring ring : mRings)
      if (RectF.intersects(mViewport, ring.bounds()))
        canvas.drawPath(ring.path(), mFill);
    for (Ring ring : mRings)
      if (RectF.intersects(mViewport, ring.bounds()))
        canvas.drawPath(ring.path(), mStroke);
    canvas.restoreToCount(save);
  }
}
