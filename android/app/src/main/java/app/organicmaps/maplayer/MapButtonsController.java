package app.organicmaps.maplayer;

import static app.organicmaps.leftbutton.LeftButtonsHolder.DISABLE_BUTTON_CODE;

import android.animation.ArgbEvaluator;
import android.animation.ObjectAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import android.widget.RelativeLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import app.organicmaps.MwmActivity;
import app.organicmaps.R;
import app.organicmaps.leftbutton.LeftButton;
import app.organicmaps.leftbutton.LeftToggleButton;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.downloader.UpdateInfo;
import app.organicmaps.sdk.location.TrackRecorder;
import app.organicmaps.sdk.maplayer.isolines.IsolinesManager;
import app.organicmaps.sdk.maplayer.traffic.TrafficManager;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.util.ThemeUtils;
import app.organicmaps.util.UiUtils;
import app.organicmaps.util.WindowInsetUtils;
import app.organicmaps.widget.menu.MyPositionButton;
import app.organicmaps.widget.placepage.PlacePageViewModel;
import com.google.android.material.badge.BadgeDrawable;
import com.google.android.material.badge.BadgeUtils;
import com.google.android.material.badge.ExperimentalBadgeUtils;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import java.util.HashMap;
import java.util.Map;

public class MapButtonsController extends Fragment
{
  Map<MapButtons, View> mButtonsMap;
  private View mFrame;
  private View mInnerLeftButtonsFrame;
  private View mInnerRightButtonsFrame;
  @Nullable
  private View mRoutePreviewButtonsFrame;
  @Nullable
  private View mRoutePreviewPreviousButton;
  @Nullable
  private View mRoutePreviewNextButton;
  @Nullable
  private View mRoutePreviewCancelButton;
  @Nullable
  private TextView mRoutePreviewPosition;
  @Nullable
  private View mBottomButtonsFrame;
  @Nullable
  private LayersButton mToggleMapLayerButton;
  @Nullable
  FloatingActionButton mTrackRecordingStatusButton;

  @Nullable
  private MyPositionButton mNavMyPosition;
  private SearchWheel mSearchWheel;
  private BadgeDrawable mBadgeDrawable;
  private float mContentHeight;
  private float mContentWidth;

  private MapButtonClickListener mMapButtonClickListener;
  private PlacePageViewModel mPlacePageViewModel;
  private MapButtonsViewModel mMapButtonsViewModel;

  private final Observer<Integer> mPlacePageDistanceToTopObserver = this::move;
  private final Observer<Boolean> mButtonHiddenObserver = this::setButtonsHidden;
  private final Observer<Integer> mMyPositionModeObserver = this::updateNavMyPositionButton;
  private final Observer<SearchWheel.SearchOption> mSearchOptionObserver = this::onSearchOptionChange;
  private final Observer<Boolean> mTrackRecorderObserver = (enable) ->
  {
    updateMenuBadge(enable);
    showButton(enable, MapButtons.trackRecordingStatus);
    boolean suspended=enable && !TrackRecorder.isActiveOrStarting();
    boolean resting=suspended && TrackRecorder.isResting();
    if (mTrackRecordingStatusButton != null)
    {
      mTrackRecordingStatusButton.setImageResource(resting ? R.drawable.ic_es_track_rest :
          suspended ? R.drawable.ic_es_track_paused : R.drawable.ic_track_recording_status);
      mTrackRecordingStatusButton.setContentDescription(getString(resting ? R.string.es_track_rest_active :
          suspended ? R.string.es_track_paused : R.string.track_recording));
    }
    updateLeftButtonToggleState(enable && !suspended);
  };
  private final Observer<Integer> mTopButtonMarginObserver = this::updateTopButtonsMargin;
  private final Observer<MapButtonsViewModel.RoutePreviewControlsState> mRoutePreviewControlsObserver =
      this::updateRoutePreviewControls;

  private LeftButton mLeftButton;
  @Nullable
  private MapDataPanel mDataPanel;

  @Nullable
  @Override
  public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                           @Nullable Bundle savedInstanceState)
  {
    final FragmentActivity activity = requireActivity();
    mMapButtonClickListener = (MwmActivity) activity;
    mPlacePageViewModel = new ViewModelProvider(activity).get(PlacePageViewModel.class);
    mMapButtonsViewModel = new ViewModelProvider(activity).get(MapButtonsViewModel.class);
    final LayoutMode layoutMode = mMapButtonsViewModel.getLayoutMode().getValue();
    if (layoutMode == LayoutMode.navigation)
      mFrame = inflater.inflate(R.layout.map_buttons_layout_navigation, container, false);
    else if (layoutMode == LayoutMode.planning)
      mFrame = inflater.inflate(R.layout.map_buttons_layout_planning, container, false);
    else
      mFrame = inflater.inflate(R.layout.map_buttons_layout_regular, container, false);

    mInnerLeftButtonsFrame = mFrame.findViewById(R.id.map_buttons_inner_left);
    mInnerRightButtonsFrame = mFrame.findViewById(R.id.map_buttons_inner_right);
    mBottomButtonsFrame = mFrame.findViewById(R.id.map_buttons_bottom);
    mRoutePreviewButtonsFrame = mFrame.findViewById(R.id.route_preview_buttons_container);
    mRoutePreviewCancelButton = mFrame.findViewById(R.id.nav_route_preview_cancel);
    mRoutePreviewPreviousButton = mFrame.findViewById(R.id.nav_route_preview_prev);
    mRoutePreviewNextButton = mFrame.findViewById(R.id.nav_route_preview_next);
    mRoutePreviewPosition = mFrame.findViewById(R.id.nav_route_preview_text);

    if (mRoutePreviewCancelButton != null)
      mRoutePreviewCancelButton.setOnClickListener(
          v -> mMapButtonClickListener.onMapButtonClick(MapButtons.routePreviewCancel));
    if (mRoutePreviewPreviousButton != null)
      mRoutePreviewPreviousButton.setOnClickListener(
          v -> mMapButtonClickListener.onMapButtonClick(MapButtons.routePreviewPrevious));
    if (mRoutePreviewNextButton != null)
      mRoutePreviewNextButton.setOnClickListener(
          v -> mMapButtonClickListener.onMapButtonClick(MapButtons.routePreviewNext));

    mButtonsMap = new HashMap<>();

    initBottomButtons();

    final View zoomFrame = mFrame.findViewById(R.id.zoom_buttons_container);
    mFrame.findViewById(R.id.nav_zoom_in)
        .setOnClickListener((v) -> mMapButtonClickListener.onMapButtonClick(MapButtons.zoomIn));
    mFrame.findViewById(R.id.nav_zoom_out)
        .setOnClickListener((v) -> mMapButtonClickListener.onMapButtonClick(MapButtons.zoomOut));
    final View myPosition = mFrame.findViewById(R.id.my_position);
    mNavMyPosition =
        new MyPositionButton(myPosition, (v) -> mMapButtonClickListener.onMapButtonClick(MapButtons.myPosition));

    // Some buttons do not exist in navigation mode
    mToggleMapLayerButton = mFrame.findViewById(R.id.layers_button);
    if (mToggleMapLayerButton != null)
    {
      mToggleMapLayerButton.setOnClickListener(
          view -> mMapButtonClickListener.onMapButtonClick(MapButtons.toggleMapLayer));
      mToggleMapLayerButton.setVisibility(View.VISIBLE);
    }
    mMapButtonsViewModel.setTopButtonsMarginTop(-1);
    mTrackRecordingStatusButton = mFrame.findViewById(R.id.track_recording_status);
    if (mTrackRecordingStatusButton != null)
      mTrackRecordingStatusButton.setOnClickListener(
          view -> mMapButtonClickListener.onMapButtonClick(MapButtons.trackRecordingStatus));

    mSearchWheel = new SearchWheel(mFrame,
                                   (v)
                                       -> mMapButtonClickListener.onMapButtonClick(MapButtons.search),
                                   (v) -> mMapButtonClickListener.onSearchCanceled(), mMapButtonsViewModel);

    // Used to get the maximum height the buttons will evolve in
    mFrame.addOnLayoutChangeListener(new MapButtonsController.ContentViewLayoutChangeListener(mFrame));
    mFrame.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
      if (v == mFrame && right - left != oldRight - oldLeft) fitBottomButtons();
    });
    final View bottomRow = mFrame.findViewById(R.id.es_map_bottom_row);
    if (bottomRow != null)
      bottomRow.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
        if (mFrame != null && v == mFrame.findViewById(R.id.es_map_bottom_row) &&
            right - left != oldRight - oldLeft) fitBottomButtons();
      });

    mButtonsMap.put(MapButtons.zoom, zoomFrame);
    mButtonsMap.put(MapButtons.myPosition, myPosition);

    if (mToggleMapLayerButton != null)
      mButtonsMap.put(MapButtons.toggleMapLayer, mToggleMapLayerButton);
    if (mTrackRecordingStatusButton != null)
      mButtonsMap.put(MapButtons.trackRecordingStatus, mTrackRecordingStatusButton);
    showButton(false, MapButtons.trackRecordingStatus);
    fitBottomButtons();
    mDataPanel = layoutMode != LayoutMode.navigation && layoutMode != LayoutMode.planning &&
        mFrame instanceof RelativeLayout relative ?
        new MapDataPanel(relative, ((MwmActivity) activity)::configureMapDataPanel) : null;
    return mFrame;
  }

  /** Keep standard button sizes, compact only the regular bottom row when necessary. */
  private void fitBottomButtons()
  {
    if (mFrame == null) return;
    if (mFrame.findViewById(R.id.es_map_bottom_row) != null && !isInNavigationMode())
    {
      int[] ids = {R.id.left_button, R.id.btn_search, R.id.btn_route_planner,
                   R.id.btn_bookmarks, R.id.menu_button, R.id.my_position};
      int count = 0;
      for (int id : ids)
      {
        View view = mFrame.findViewById(id);
        if (view != null && view.getVisibility() != View.GONE) ++count;
      }
      int width = getResources().getConfiguration().screenWidthDp;
      View row = mFrame.findViewById(R.id.es_map_bottom_row);
      View available = row != null ? row : mBottomButtonsFrame;
      if (available != null && available.getWidth() > 0)
        width = Math.min(width, Math.round((available.getWidth() - available.getPaddingLeft() -
            available.getPaddingRight()) / getResources().getDisplayMetrics().density));
      else if (mFrame.getWidth() > 0)
        width = Math.min(width, Math.round((mFrame.getWidth() - mFrame.getPaddingLeft() -
            mFrame.getPaddingRight()) / getResources().getDisplayMetrics().density)) - 16;
      else
        width -= 16;
      int margin = row != null ? 4 : 8;
      // Use the entire available row, not the former fixed 300 dp constraint.
      // Keep a small rounding reserve when fitting the last button.
      int size = Math.max(24, Math.min(48, (width - 4) / Math.max(1, count) - margin));
      for (int id : ids)
      {
        View view = mFrame.findViewById(id);
        if (view instanceof FloatingActionButton button)
        {
          if (button.shouldEnsureMinTouchTargetSize() != (size >= 48))
            button.setEnsureMinTouchTargetSize(size >= 48);
          int target = dpToPx(size, requireContext());
          if (button.getCustomSize() != target) button.setCustomSize(target);
        }
      }
    }
    final View position = mFrame.findViewById(R.id.my_position);
    if (position != null)
    {
      position.setOnLongClickListener(view -> {
        ((MwmActivity) requireActivity()).lockMapTouches();
        return true;
      });
      position.setLongClickable(true);
      position.setContentDescription(getString(R.string.es_glove_position_hint));
    }
  }

  private void initBottomButtons()
  {
    // universal button
    applyLeftButton();

    // bookmarks button
    View bookmarksButton = mFrame.findViewById(R.id.btn_bookmarks);
    if (bookmarksButton != null)
    {
      bookmarksButton.setOnClickListener((v) -> mMapButtonClickListener.onMapButtonClick(MapButtons.bookmarks));
      mButtonsMap.put(MapButtons.bookmarks, bookmarksButton);
    }

    // search button
    View searchButton = mFrame.findViewById(R.id.btn_search);
    if (searchButton != null)
    {
      // SearchWheel installs the search callback after this registration.
      mButtonsMap.put(MapButtons.search, searchButton);
    }

    View weatherButton = mFrame.findViewById(R.id.btn_weather);
    if (weatherButton != null)
    {
      weatherButton.setOnClickListener(v -> mMapButtonClickListener.onMapButtonClick(MapButtons.weather));
      mButtonsMap.put(MapButtons.weather, weatherButton);
    }

    View instrumentsButton = mFrame.findViewById(R.id.btn_instruments);
    if (instrumentsButton != null)
    {
      instrumentsButton.setOnClickListener(v -> mMapButtonClickListener.onMapButtonClick(MapButtons.instruments));
      mButtonsMap.put(MapButtons.instruments, instrumentsButton);
    }

    View routePlanner = mFrame.findViewById(R.id.btn_route_planner);
    if (routePlanner != null)
    {
      routePlanner.setOnClickListener(v -> mMapButtonClickListener.onMapButtonClick(MapButtons.routePlanner));
      mButtonsMap.put(MapButtons.routePlanner, routePlanner);
    }
    View routeAppend = mFrame.findViewById(R.id.btn_route_append);
    if (routeAppend != null)
    {
      routeAppend.setOnClickListener(v -> mMapButtonClickListener.onMapButtonClick(MapButtons.routeAppend));
      mButtonsMap.put(MapButtons.routeAppend, routeAppend);
    }

    // menu button
    View menuButton = mFrame.findViewById(R.id.menu_button);
    if (menuButton != null)
    {
      menuButton.setOnClickListener((v) -> mMapButtonClickListener.onMapButtonClick(MapButtons.menu));
      // This hack is needed to show the badge on the initial startup. For some reason, updateMenuBadge does not work
      // from onResume() there.
      menuButton.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
        @Override
        public void onGlobalLayout()
        {
          updateMenuBadge();
          menuButton.getViewTreeObserver().removeOnGlobalLayoutListener(this);
        }
      });
      mButtonsMap.put(MapButtons.menu, menuButton);
    }
  }

  private void applyLeftButton()
  {
    FloatingActionButton leftButtonView = mFrame.findViewById(R.id.left_button);
    if (leftButtonView != null && mLeftButton != null && !mLeftButton.getCode().equals(DISABLE_BUTTON_CODE))
    {
      UiUtils.show(leftButtonView);

      Context context = getContext();
      if (context == null)
        return;

      leftButtonView.setImageTintList(ColorStateList.valueOf(ThemeUtils.getColor(context, R.attr.iconTint)));

      mLeftButton.drawIcon(leftButtonView);
      leftButtonView.setContentDescription(mLeftButton.getPrefsName());
      leftButtonView.setOnClickListener((v) -> mLeftButton.onClick(leftButtonView));
      //      else
      //      {
      //        helpButton.setImageResource(R.drawable.ic_launcher);
      //      }
      //      // Keep this button colorful in normal theme.
      //      if (!ThemeUtils.isNightTheme())
      //        helpButton.getDrawable().setTintList(null);
    }
    else if (leftButtonView != null)
    {
      UiUtils.hide(leftButtonView);
    }
  }

  public void showButton(boolean show, MapButtonsController.MapButtons button)
  {
    // TODO(AB): Why do we need this check? Isn't it better to crash and fix the wrong logic ASAP?
    final View buttonView = mButtonsMap.get(button);
    if (buttonView == null)
      return;
    switch (button)
    {
    case zoom: UiUtils.showIf(show && Config.showZoomButtons(), buttonView); break;
    case toggleMapLayer:
      if (mToggleMapLayerButton != null)
        UiUtils.showIf(show && !isInNavigationMode(), mToggleMapLayerButton);
      break;
    case myPosition:
      if (mNavMyPosition != null)
        mNavMyPosition.showButton(show);
      break;
    case search: mSearchWheel.show(show);
    case bookmarks:
    case weather:
    case instruments:
    case routePlanner:
    case menu: UiUtils.showIf(show, buttonView); break;
    case routeAppend:
      UiUtils.showIf(show && RoutingController.get().isPlanning() &&
          !RoutingController.get().isMixedJourney() && !RoutingController.get().isPreviewingTurn(), buttonView);
      break;
    case trackRecordingStatus:
      UiUtils.showIf(show, buttonView);
      animateIconBlinking(show, (FloatingActionButton) buttonView);
    }
  }

  void animateIconBlinking(boolean show, @NonNull FloatingActionButton button)
  {
    if (show)
    {
      Drawable drawable = button.getDrawable();
      ObjectAnimator colorAnimator = ObjectAnimator.ofArgb(drawable, "tint", 0xFF757575, 0xFFFF0000);
      colorAnimator.setDuration(2500);
      colorAnimator.setEvaluator(new ArgbEvaluator());
      colorAnimator.setRepeatCount(ObjectAnimator.INFINITE);
      colorAnimator.setRepeatMode(ObjectAnimator.REVERSE);
      colorAnimator.start();
    }
  }

  private static int dpToPx(float dp, Context context)
  {
    return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, context.getResources().getDisplayMetrics());
  }

  private void updateTopButtonsMargin(int margin)
  {
    if (margin == -1 || mTrackRecordingStatusButton == null)
      return;
    ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) mTrackRecordingStatusButton.getLayoutParams();
    params.topMargin = margin;
    mTrackRecordingStatusButton.setLayoutParams(params);
  }

  @OptIn(markerClass = ExperimentalBadgeUtils.class)
  private void updateMenuBadge(Boolean enable)
  {
    final View menuButton = mButtonsMap.get(MapButtons.menu);
    final Context context = getContext();
    // Sometimes the global layout listener fires when the fragment is not attached to a context
    if (menuButton == null || context == null)
      return;
    final UpdateInfo info = MapManager.nativeGetUpdateInfo(null);
    final int count = (info == null ? 0 : info.filesCount);
    final int verticalOffset = dpToPx(8, context) + dpToPx(Integer.toString(0).length() * 5, context);

    if (count == 0)
    {
      BadgeUtils.detachBadgeDrawable(mBadgeDrawable, menuButton);
      mBadgeDrawable = BadgeDrawable.create(context);
      mBadgeDrawable.setMaxCharacterCount(0);
      mBadgeDrawable.setHorizontalOffset(verticalOffset);
      mBadgeDrawable.setVerticalOffset(dpToPx(9, context));
      mBadgeDrawable.setBackgroundColor(ContextCompat.getColor(context, R.color.active_track_recording));
      mBadgeDrawable.setVisible(enable);
      BadgeUtils.attachBadgeDrawable(mBadgeDrawable, menuButton);
    }
  }

  @OptIn(markerClass = com.google.android.material.badge.ExperimentalBadgeUtils.class)
  public void updateMenuBadge()
  {
    final View menuButton = mButtonsMap.get(MapButtons.menu);
    final Context context = getContext();
    // Sometimes the global layout listener fires when the fragment is not attached to a context
    if (menuButton == null || context == null)
      return;
    final UpdateInfo info = MapManager.nativeGetUpdateInfo(null);
    final int count = (info == null ? 0 : info.filesCount);
    final int verticalOffset = dpToPx(8, context) + dpToPx(Integer.toString(0).length() * 5, context);
    BadgeUtils.detachBadgeDrawable(mBadgeDrawable, menuButton);
    mBadgeDrawable = BadgeDrawable.create(context);
    mBadgeDrawable.setMaxCharacterCount(3);
    mBadgeDrawable.setHorizontalOffset(verticalOffset);
    mBadgeDrawable.setVerticalOffset(dpToPx(9, context));
    mBadgeDrawable.setNumber(count);
    mBadgeDrawable.setVisible(count > 0);
    BadgeUtils.attachBadgeDrawable(mBadgeDrawable, menuButton);

    updateMenuBadge(TrackRecorder.nativeIsTrackRecordingEnabled());
  }

  public void updateLayerButton()
  {
    if (mToggleMapLayerButton == null)
      return;
    final boolean buttonSelected = TrafficManager.INSTANCE.isEnabled() || IsolinesManager.isEnabled()
                                || Framework.nativeIsOutdoorsLayerEnabled()
                                || app.organicmaps.terrain.TerrainRasterController.layer(requireContext())!=null
                                || app.organicmaps.terrain.TerrainContourController.enabled(requireContext());
    mToggleMapLayerButton.setHasActiveLayers(buttonSelected);
  }

  private boolean isBehindPlacePage(View v)
  {
    if (mPlacePageViewModel == null)
      return false;
    final Integer placePageWidth = mPlacePageViewModel.getPlacePageWidth().getValue();
    if (placePageWidth != null)
      return !(mContentWidth / 2 > (placePageWidth.floatValue() / 2.0) + v.getWidth());
    return true;
  }

  private boolean isMoving(View v)
  {
    return v.getTranslationY() < 0;
  }

  public void move(float translationY)
  {
    if (mContentHeight == 0)
      return;

    // Move the buttons containers to follow the place page
    if (mInnerRightButtonsFrame != null
        && (isBehindPlacePage(mInnerRightButtonsFrame) || isMoving(mInnerRightButtonsFrame)))
      applyMove(mInnerRightButtonsFrame, translationY);
    if (mInnerLeftButtonsFrame != null
        && (isBehindPlacePage(mInnerLeftButtonsFrame) || isMoving(mInnerLeftButtonsFrame)))
      applyMove(mInnerLeftButtonsFrame, translationY);
  }

  private void applyMove(View frame, float translationY)
  {
    final float rightTranslation = translationY - frame.getBottom();
    final float appliedTranslation = rightTranslation <= 0 ? rightTranslation : 0;
    frame.setTranslationY(appliedTranslation);
    updateButtonsVisibility(appliedTranslation, frame);
  }

  public void updateButtonsVisibility()
  {
    if (mInnerLeftButtonsFrame != null)
      updateButtonsVisibility(mInnerLeftButtonsFrame.getTranslationY(), mInnerLeftButtonsFrame);
    if (mInnerRightButtonsFrame != null)
      updateButtonsVisibility(mInnerRightButtonsFrame.getTranslationY(), mInnerRightButtonsFrame);
  }

  private void updateButtonsVisibility(final float translation, @Nullable View parent)
  {
    if (parent == null)
      return;
    for (Map.Entry<MapButtons, View> entry : mButtonsMap.entrySet())
    {
      final View button = entry.getValue();
      if (button.getParent() == parent)
      {
        int toleranceOffset = switch (entry.getKey())
        {
          case zoomIn, zoomOut, zoom -> -140;
          default ->
            0;
            // Allow offset tolerance for zoom buttons
        };
        showButton(getViewTopOffset(translation, button) >= toleranceOffset, entry.getKey());
      }
    }
  }

  private float getBottomButtonsHeight()
  {
    if (mBottomButtonsFrame != null && mFrame != null && UiUtils.isVisible(mFrame))
      return mBottomButtonsFrame.getMeasuredHeight();
    else
      return 0;
  }

  public void setButtonsHidden(boolean buttonHidden)
  {
    UiUtils.showIf(!buttonHidden, mFrame);
    if (!buttonHidden)
      updateButtonsVisibility();
    mMapButtonsViewModel.setBottomButtonsHeight(getBottomButtonsHeight());
    refreshDataPanel();
  }

  public void refreshDataPanel()
  {
    if (mDataPanel != null)
      mDataPanel.setActive(isResumed() && mFrame.getVisibility() == View.VISIBLE);
  }

  private boolean isInNavigationMode()
  {
    return RoutingController.get().isPlanning() || RoutingController.get().isNavigating();
  }

  public void updateNavMyPositionButton(int newMode)
  {
    if (mNavMyPosition != null)
      mNavMyPosition.update(newMode);
  }

  private int getViewTopOffset(float translation, View v)
  {
    return (int) (translation + v.getTop());
  }

  @Override
  public void onStart()
  {
    super.onStart();
    final FragmentActivity activity = requireActivity();
    mPlacePageViewModel.getPlacePageDistanceToTop().observe(activity, mPlacePageDistanceToTopObserver);
    mMapButtonsViewModel.getButtonsHidden().observe(activity, mButtonHiddenObserver);
    mMapButtonsViewModel.getMyPositionMode().observe(activity, mMyPositionModeObserver);
    mMapButtonsViewModel.getSearchOption().observe(activity, mSearchOptionObserver);
    mMapButtonsViewModel.getTrackRecorderState().observe(activity, mTrackRecorderObserver);
    mMapButtonsViewModel.getTopButtonsMarginTop().observe(activity, mTopButtonMarginObserver);
    mMapButtonsViewModel.getRoutePreviewControlsState().observe(activity, mRoutePreviewControlsObserver);
  }

  public void onResume()
  {
    super.onResume();
    refreshDataPanel();
    fitBottomButtons();
    updateButtonsVisibility();
    mSearchWheel.onResume();
    updateMenuBadge();
    updateLayerButton();
    final WindowInsetUtils.PaddingInsetsListener insetsListener =
        new WindowInsetUtils.PaddingInsetsListener.Builder()
            .setInsetsTypeMask(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout())
            .setAllSides()
            .build();
    ViewCompat.setOnApplyWindowInsetsListener(mFrame, insetsListener);
    // Fixes insets on older Androids and with a search opened via API on all Androids.
    if (mFrame.hasWindowFocus())
      ViewCompat.requestApplyInsets(mFrame);
  }

  @Override
  public void onPause()
  {
    if (mDataPanel != null)
      mDataPanel.setActive(false);
    ViewCompat.setOnApplyWindowInsetsListener(mFrame, null);
    super.onPause();
  }

  @Override
  public void onStop()
  {
    super.onStop();
    mMapButtonsViewModel.getTopButtonsMarginTop().removeObserver(mTopButtonMarginObserver);
    mPlacePageViewModel.getPlacePageDistanceToTop().removeObserver(mPlacePageDistanceToTopObserver);
    mMapButtonsViewModel.getButtonsHidden().removeObserver(mButtonHiddenObserver);
    mMapButtonsViewModel.getMyPositionMode().removeObserver(mMyPositionModeObserver);
    mMapButtonsViewModel.getSearchOption().removeObserver(mSearchOptionObserver);
    mMapButtonsViewModel.getRoutePreviewControlsState().removeObserver(mRoutePreviewControlsObserver);
    mMapButtonsViewModel.getTrackRecorderState().removeObserver(mTrackRecorderObserver);
  }

  @Override
  public void onDestroyView()
  {
    if (mDataPanel != null)
      mDataPanel.setActive(false);
    mDataPanel = null;
    super.onDestroyView();
  }

  private void updateRoutePreviewControls(@Nullable MapButtonsViewModel.RoutePreviewControlsState state)
  {
    if (mRoutePreviewButtonsFrame == null)
      return;
    showButton(state == null || !state.isVisible(), MapButtons.routeAppend);

    if (state == null || !state.isVisible())
    {
      UiUtils.hide(mRoutePreviewButtonsFrame);
      return;
    }

    UiUtils.show(mRoutePreviewButtonsFrame);
    if (mRoutePreviewPosition != null)
      mRoutePreviewPosition.setText(state.positionText());
    if (mRoutePreviewPreviousButton != null)
      mRoutePreviewPreviousButton.setEnabled(state.allowPrevious());
    if (mRoutePreviewNextButton != null)
      mRoutePreviewNextButton.setEnabled(state.allowNext());
  }

  public void onSearchOptionChange(@Nullable SearchWheel.SearchOption searchOption)
  {
    if (searchOption == null)
      mSearchWheel.reset();
  }

  public void setLeftButton(LeftButton leftButton)
  {
    this.mLeftButton = leftButton;
  }

  public void reloadLeftButton(LeftButton leftButton)
  {
    setLeftButton(leftButton);
    applyLeftButton();
    fitBottomButtons();
  }

  private void updateLeftButtonToggleState(boolean isEnabled)
  {
    if (mLeftButton instanceof LeftToggleButton)
    {
      ((LeftToggleButton) mLeftButton).setChecked(isEnabled);

      reloadLeftButton(mLeftButton);
    }
  }

  public enum LayoutMode
  {
    regular,
    planning,
    navigation
  }

  public enum MapButtons
  {
    myPosition,
    toggleMapLayer,
    zoomIn,
    zoomOut,
    zoom,
    search,
    bookmarks,
    weather,
    instruments,
    routePlanner,
    routeAppend,
    menu,
    help,
    trackRecordingStatus,
    routePreviewPrevious,
    routePreviewNext,
    routePreviewCancel
  }

  public interface MapButtonClickListener
  {
    void onMapButtonClick(MapButtons button);

    void onSearchCanceled();
  }

  private class ContentViewLayoutChangeListener implements View.OnLayoutChangeListener
  {
    @NonNull
    private final View mContentView;

    public ContentViewLayoutChangeListener(@NonNull View contentView)
    {
      mContentView = contentView;
    }

    @Override
    public void onLayoutChange(View v, int left, int top, int right, int bottom, int oldLeft, int oldTop, int oldRight,
                               int oldBottom)
    {
      mContentHeight = bottom - top;
      mContentWidth = right - left;
      mMapButtonsViewModel.setBottomButtonsHeight(getBottomButtonsHeight());
      mContentView.removeOnLayoutChangeListener(this);
    }
  }
}
