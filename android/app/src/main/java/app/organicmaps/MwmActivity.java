package app.organicmaps;

import static android.Manifest.permission.ACCESS_COARSE_LOCATION;
import static android.Manifest.permission.ACCESS_FINE_LOCATION;
import static android.Manifest.permission.POST_NOTIFICATIONS;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static app.organicmaps.leftbutton.LeftButtonsHolder.BUTTON_RECORD_TRACK_CODE;
import static app.organicmaps.sdk.location.LocationState.FOLLOW;
import static app.organicmaps.sdk.location.LocationState.FOLLOW_AND_ROTATE;
import static app.organicmaps.sdk.location.LocationState.LOCATION_TAG;
import static app.organicmaps.sdk.util.PowerManagment.POWER_MANAGEMENT_TAG;
import static app.organicmaps.sdk.util.Utils.dimen;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.location.Location;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.Toast;
import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.IntentSenderRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.CallSuper;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import androidx.lifecycle.ViewModelProvider;
import androidx.preference.PreferenceManager;
import app.organicmaps.api.Const;
import app.organicmaps.backup.PeriodicBackupRunner;
import app.organicmaps.base.BaseMwmFragmentActivity;
import app.organicmaps.base.OnBackPressListener;
import app.organicmaps.bookmarks.BookmarkCategoriesActivity;
import app.organicmaps.downloader.DownloaderActivity;
import app.organicmaps.downloader.DownloaderFragment;
import app.organicmaps.downloader.OnmapDownloader;
import app.organicmaps.editor.EditorHostFragment;
import app.organicmaps.help.HelpActivity;
import app.organicmaps.intent.Factory;
import app.organicmaps.intent.IntentProcessor;
import app.organicmaps.leftbutton.LeftButton;
import app.organicmaps.leftbutton.LeftButtonsHolder;
import app.organicmaps.leftbutton.LeftToggleButton;
import app.organicmaps.location.TrackRecordingService;
import app.organicmaps.maplayer.MapButtonsController;
import app.organicmaps.maplayer.MapButtonsViewModel;
import app.organicmaps.maplayer.MapDataPanel;
import app.organicmaps.maplayer.TouchUnlockGesture;
import app.organicmaps.maplayer.PointQrDialog;
import app.organicmaps.maplayer.QrScannerActivity;
import app.organicmaps.maplayer.QrPointPayload;
import app.organicmaps.maplayer.ToggleMapLayerFragment;
import app.organicmaps.routing.DirectionsPreviewBottomSheet;
import app.organicmaps.routing.ManageRouteBottomSheet;
import app.organicmaps.routing.NavigationController;
import app.organicmaps.routing.NavigationService;
import app.organicmaps.routing.RoutePreviewController;
import app.organicmaps.routing.RoutePreviewPanelController;
import app.organicmaps.routing.RoutingBottomMenuListener;
import app.organicmaps.routing.RoutingErrorDialogFragment;
import app.organicmaps.routing.RoutingPlanFragment;
import app.organicmaps.routing.RoutingPlanInplaceController;
import app.organicmaps.sdk.ChoosePositionMode;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.MapController;
import app.organicmaps.sdk.MapRenderingListener;
import app.organicmaps.sdk.PlacePageActivationListener;
import app.organicmaps.sdk.Router;
import app.organicmaps.sdk.bookmarks.data.BookmarkManager;
import app.organicmaps.sdk.bookmarks.data.FeatureId;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.display.DisplayChangedListener;
import app.organicmaps.sdk.display.DisplayManager;
import app.organicmaps.sdk.display.DisplayType;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.downloader.UpdateInfo;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.LocationListener;
import app.organicmaps.sdk.location.LocationState;
import app.organicmaps.sdk.location.SensorListener;
import app.organicmaps.sdk.location.TrackRecorder;
import app.organicmaps.sdk.maplayer.isolines.IsolinesState;
import app.organicmaps.sdk.routing.RouteMarkData;
import app.organicmaps.sdk.routing.RouteMarkType;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.routing.MixedJourneyRecovery;
import app.organicmaps.sdk.routing.MixedRouteDraft;
import app.organicmaps.sdk.routing.RoutingInfo;
import app.organicmaps.sdk.routing.RoutingOptions;
import app.organicmaps.sdk.search.SearchEngine;
import app.organicmaps.sdk.settings.RoadType;
import app.organicmaps.sdk.settings.UnitLocale;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.sdk.util.ExploreNetworkPolicy;
import app.organicmaps.sdk.util.LocationUtils;
import app.organicmaps.sdk.util.PowerManagment;
import app.organicmaps.sdk.util.log.Logger;
import app.organicmaps.sdk.widget.placepage.PlacePageData;
import app.organicmaps.search.FloatingSearchToolbarController;
import app.organicmaps.search.SearchActivity;
import app.organicmaps.search.SearchFragment;
import app.organicmaps.settings.RoutingOptionsActivity;
import app.organicmaps.settings.SettingsActivity;
import app.organicmaps.util.SharingUtils;
import app.organicmaps.util.ThemeSwitcher;
import app.organicmaps.util.ThemeUtils;
import app.organicmaps.util.UiUtils;
import app.organicmaps.util.Utils;
import app.organicmaps.util.bottomsheet.MenuBottomSheetFragment;
import app.organicmaps.util.bottomsheet.MenuBottomSheetItem;
import app.organicmaps.widget.menu.MainMenu;
import app.organicmaps.widget.placepage.PlacePageController;
import app.organicmaps.widget.placepage.PlacePageViewModel;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import java.util.ArrayList;
import java.util.Objects;

public class MwmActivity extends BaseMwmFragmentActivity
    implements PlacePageActivationListener, MapRenderingListener, RoutingController.Container, LocationListener,
               SensorListener, LocationState.ModeChangeListener, RoutingPlanInplaceController.RoutingPlanListener,
               RoutingBottomMenuListener, BookmarkManager.BookmarksLoadingListener,
               FloatingSearchToolbarController.SearchToolbarListener,
               MenuBottomSheetFragment.MenuBottomSheetInterfaceWithHeader,
               PlacePageController.PlacePageRouteSettingsListener, MapButtonsController.MapButtonClickListener,
               DisplayChangedListener
{
  private static final String TAG = MwmActivity.class.getSimpleName();

  public static final String EXTRA_COUNTRY_ID = "country_id";
  public static final String EXTRA_CATEGORY_ID = "category_id";
  public static final String EXTRA_BOOKMARK_ID = "bookmark_id";
  public static final String EXTRA_TRACK_ID = "track_id";
  public static final String EXTRA_NOTE_MAP_LINK = "es_note_map_link";
  private String pendingNoteMapLink;
  private long noteMapRequest;
  @Nullable private androidx.appcompat.app.AlertDialog noteMapDialog;
  public static final String EXTRA_UPDATE_THEME = "update_theme";
  private static final String EXTRA_CONSUMED = "mwm.extra.intent.processed";
  private boolean mPreciseLocationDialogShown = false;

  private static final String[] DOCKED_FRAGMENTS = {SearchFragment.class.getName(), DownloaderFragment.class.getName(),
                                                    RoutingPlanFragment.class.getName(), EditorHostFragment.class.getName()};

  public final ActivityResultLauncher<Intent> startRoutingOptionsForResult =
      registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), activityResult -> {
        if (activityResult.getResultCode() == Activity.RESULT_OK)
          rebuildLastRoute();
      });

  private final ActivityResultLauncher<Intent> mQrScanner =
      registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null)
          return;
        final String point = QrPointPayload.normalize(result.getData().getStringExtra(QrScannerActivity.EXTRA_POINT));
        if (point == null)
          return;
        new PaletteAlertDialogBuilder(this)
            .setTitle(R.string.es_qr_confirm_title)
            .setMessage(point)
            .setPositiveButton(R.string.es_qr_open_map, (dialog, which) -> {
              closeFloatingPanels();
              onNewIntent(new Intent(Intent.ACTION_VIEW, Uri.parse(point)));
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
      });

  private static final String MAIN_MENU_ID = "MAIN_MENU_BOTTOM_SHEET";
  private static final String LAYERS_MENU_ID = "LAYERS_MENU_BOTTOM_SHEET";

  private static final String POWER_SAVE_DISCLAIMER_SHOWN = "POWER_SAVE_DISCLAIMER_SHOWN";

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private MapController mMapController;
  private boolean mMapTouchesLocked;
  // A gesture that began while locked stays consumed even after the timer unlocks.
  private boolean mConsumeLockedGesture;
  private final TouchUnlockGesture mUnlockGesture = new TouchUnlockGesture();
  private final Handler mTouchLockHandler = new Handler(Looper.getMainLooper());
  @Nullable private View mUnlockPositionButton;
  @Nullable private Toast mTouchLockHint;
  private long mLastTouchLockHint = -2000L;
  private final Runnable mCompleteUnlock = () -> {
    if (mMapTouchesLocked && mConsumeLockedGesture && hasWindowFocus() &&
        mUnlockPositionButton != null && mUnlockPositionButton == getPositionButtonForUnlock() &&
        mUnlockGesture.ready(SystemClock.uptimeMillis()))
      unlockMapTouches();
  };
  @Nullable
  private androidx.activity.OnBackPressedCallback mTouchUnlockCallback;

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private RoutePreviewController mRoutePreviewController;

  private View mPointChooser;
  private MaterialToolbar mPointChooserToolbar;

  private RoutingPlanInplaceController mRoutingPlanInplaceController;
  @Nullable
  private RoutePreviewPanelController mRoutePreviewPanelController;

  private NavigationController mNavigationController;

  private MainMenu mMainMenu;

  private PanelAnimator mPanelAnimator;
  @Nullable
  private OnmapDownloader mOnmapDownloader;
  private boolean mIsTabletLayout;
  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private FloatingSearchToolbarController mSearchController;

  private boolean mRestoreRoutingPlanFragmentNeeded;
  @Nullable
  private Bundle mSavedForTabletState;

  private int mNavBarHeight;

  private LeftButtonsHolder buttonsHolder;

  private PlacePageViewModel mPlacePageViewModel;
  private MapButtonsViewModel mMapButtonsViewModel;
  private MapButtonsController.LayoutMode mPreviousMapLayoutMode;

  @Nullable
  private WindowInsetsCompat mCurrentWindowInsets;

  @Nullable
  private Dialog mLocationErrorDialog;

  @Nullable
  private Dialog mAlertDialog;

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private ActivityResultLauncher<String[]> mLocationPermissionRequest;
  private boolean mLocationPermissionRequestedForRecording = false;

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private ActivityResultLauncher<String> mPostNotificationPermissionRequest;

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private ActivityResultLauncher<IntentSenderRequest> mLocationResolutionRequest;
  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private ActivityResultLauncher<SharingUtils.SharingIntent> mShareLauncher;
  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private ActivityResultLauncher<Intent> mPowerSaveSettings;
  @NonNull
  private ActivityResultLauncher<Intent> mSettingsLauncher;
  @NonNull
  private boolean mPowerSaveDisclaimerShown = false;

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private DisplayManager mDisplayManager;

  private PeriodicBackupRunner backupRunner;

  private ManageRouteBottomSheet mManageRouteBottomSheet;

  private DirectionsPreviewBottomSheet mDirectionsPreviewBottomSheet;

  private static int mLastUiMode = Configuration.UI_MODE_TYPE_UNDEFINED;

  public interface LeftAnimationTrackListener
  {
    void onTrackStarted(boolean collapsed);

    void onTrackFinished(boolean collapsed);

    void onTrackLeftAnimation(float offset);
  }

  public static Intent createShowMapIntent(@NonNull Context context, @Nullable String countryId)
  {
    return new Intent(context, DownloadResourcesLegacyActivity.class).putExtra(EXTRA_COUNTRY_ID, countryId);
  }

  @Override
  public void onRenderingCreated()
  {
    checkMeasurementSystem();
  }

  @Override
  @Keep
  public void onRenderingInitializationFinished()
  {
    // Retire the old subway overlay, including a persisted selection.
    Framework.nativeSetTransitSchemeEnabled(false);
    app.organicmaps.terrain.TerrainRasterController.renderingReady(this);
    app.organicmaps.terrain.TerrainContourController.renderingReady(this);
    app.organicmaps.terrain.TerrainViewshedController.renderingReady(this);
    ThemeSwitcher.INSTANCE.restart(true);

    Framework.nativeRestoreDownloadQueue();

    if (RoutingController.get().isPlanning())
      onPlanningStarted();
    else if (RoutingController.get().isNavigating())
      onNavigationStarted();
    else if (RoutingController.get().hasSavedRoute())
      RoutingController.get().restoreRoute();

    if (TrackRecorder.nativeIsTrackRecordingEnabled() && !TrackRecorder.isActiveOrStarting() &&
        !TrackRecorder.isPaused())
      showRecoveredTrackDialog();

    processIntent();
    mMixedPreviewHandler.post(this::consumeNoteMapLink);
  }

  /**
   * Process intents AFTER rendering is initialized.
   */
  private void processIntent()
  {
    if (!Map.isEngineCreated())
      throw new AssertionError("Must be called with initialized Drape");

    final Intent intent = getIntent();
    if (intent == null || intent.getBooleanExtra(EXTRA_CONSUMED, false))
      return;
    intent.putExtra(EXTRA_CONSUMED, true);
    pendingNoteMapLink=null;
    invalidateNoteMapReview();
    String mapLink=intent.getStringExtra(EXTRA_NOTE_MAP_LINK);
    if(mapLink!=null)
    {
      pendingNoteMapLink=mapLink;
      consumeNoteMapLink();
      return;
    }

    final long categoryId = intent.getLongExtra(EXTRA_CATEGORY_ID, -1);
    final long bookmarkId = intent.getLongExtra(EXTRA_BOOKMARK_ID, -1);
    final long trackId = intent.getLongExtra(EXTRA_TRACK_ID, -1);
    if (bookmarkId != -1)
    {
      Objects.requireNonNull(BookmarkManager.INSTANCE.getBookmarkInfo(bookmarkId));
      BookmarkManager.INSTANCE.showBookmarkOnMap(bookmarkId);
      return;
    }
    else if (trackId != -1)
    {
      Objects.requireNonNull(BookmarkManager.INSTANCE.getTrack(trackId));
      Framework.nativeShowTrackRect(trackId);
      return;
    }
    else if (categoryId != -1)
    {
      BookmarkManager.INSTANCE.showBookmarkCategoryOnMap(categoryId);
      return;
    }

    final String countryId = intent.getStringExtra(EXTRA_COUNTRY_ID);
    if (countryId != null)
    {
      Framework.nativeShowCountry(countryId, false);
      return;
    }

    final IntentProcessor[] mIntentProcessors = {
        new Factory.UrlProcessor(),
        new Factory.KmzKmlProcessor(),
    };
    for (IntentProcessor ip : mIntentProcessors)
    {
      if (ip.process(intent, this))
        break;
    }
  }

  private void noteMapUnavailable()
  {
    Toast.makeText(this,R.string.es_notes_map_unavailable,Toast.LENGTH_LONG).show();
  }

  private void invalidateNoteMapReview()
  {
    noteMapRequest++;
    if(noteMapDialog!=null)
    {
      noteMapDialog.dismiss();
      noteMapDialog=null;
    }
  }

  private boolean noteMapReady()
  {
    return !isFinishing() && !isDestroyed() && Map.isEngineCreated() &&
        mMapController.isRenderingActive() &&
        getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED);
  }

  private boolean linkedRouteLoadAllowed()
  {
    var controller=RoutingController.get();
    return noteMapReady() && !mMapTouchesLocked && !controller.isNavigating() &&
        !controller.isBuilding() && !controller.isMixedJourney() && !controller.isPreviewingTurn() &&
        ChoosePositionMode.get()==ChoosePositionMode.None && !mQrCenterSelection;
  }

  /** Resolve the portable reference only when the map is ready; never pass
   * an unreviewed numeric bookmark/track ID in the Intent. */
  private void consumeNoteMapLink()
  {
    if(pendingNoteMapLink==null || !noteMapReady()) return;
    String destination=pendingNoteMapLink;
    pendingNoteMapLink=null;
    var ref=app.organicmaps.workspace.MarkdownMapLinks.parse(destination);
    if(ref==null) { noteMapUnavailable(); return; }
    if(ref.kind()==app.organicmaps.workspace.MarkdownMapLinks.Kind.ROUTE)
    {
      findLinkedRoute(ref,null);
      return;
    }
    try
    {
      if(mMapTouchesLocked || ChoosePositionMode.get()!=ChoosePositionMode.None || mQrCenterSelection)
      { noteMapUnavailable(); return; }
      var target=app.organicmaps.settings.MapNoteTargets.resolve(ref);
      if(target==null) { noteMapUnavailable(); return; }
      if(ref.kind()==app.organicmaps.workspace.MarkdownMapLinks.Kind.BOOKMARK)
        BookmarkManager.INSTANCE.showBookmarkOnMap(target.nativeId());
      else Framework.nativeShowTrackRect(target.nativeId());
    }
    catch(java.io.IOException | RuntimeException ex) { noteMapUnavailable(); }
  }

  /** A route link opens a confirmation, not a navigation session.
   * Re-read the exact saved entry after confirmation before loading. */
  private void findLinkedRoute(app.organicmaps.workspace.MarkdownMapLinks.Ref ref,
      @Nullable byte[] reviewed)
  {
    final long request=++noteMapRequest;
    Context context=getApplicationContext();
    app.organicmaps.sdk.util.concurrency.ThreadPool.getStorage().execute(()->{
      app.organicmaps.routing.MixedRouteLibrary.Entry found=null;
      byte[] bytes=null;
      try
      {
        for(var entry:app.organicmaps.routing.MixedRouteLibrary.list(context))
          if(app.organicmaps.workspace.MarkdownMapLinks.matchesRoute(ref,
              java.util.UUID.fromString(entry.id),entry.linkFingerprint()))
          {
            found=entry;
            bytes=app.organicmaps.routing.MixedRouteLibrary.encode(java.util.List.of(entry));
            break;
          }
      }
      catch(Exception ignored) { found=null; }
      final var route=found;
      final byte[] exact=bytes;
      runOnUiThread(()->{
        if(request!=noteMapRequest || !noteMapReady()) return;
        if(route==null || exact==null) { noteMapUnavailable(); return; }
        if(reviewed!=null)
        {
          if(!java.util.Arrays.equals(reviewed,exact) || !linkedRouteLoadAllowed())
          { noteMapUnavailable(); return; }
          var controller=RoutingController.get();
          if(!controller.isPlanning()) controller.prepare(null,null);
          if(!canEditRoutePoints()) { noteMapUnavailable(); return; }
          loadMixedDraftIntoPlanner(route.draft());
          return;
        }
        var dialog=new PaletteAlertDialogBuilder(this).setTitle(route.name)
            .setMessage(getString(R.string.es_notes_map_route_confirm,route.legCount()))
            .setNegativeButton(android.R.string.cancel,null);
        if(linkedRouteLoadAllowed())
          dialog.setPositiveButton(R.string.es_mixed_load,(d,w)->{
            if(request==noteMapRequest && linkedRouteLoadAllowed()) findLinkedRoute(ref,exact);
          });
        noteMapDialog=dialog.show();
      });
    });
  }

  private static void checkMeasurementSystem()
  {
    UnitLocale.initializeCurrentUnits();
  }

  @Override
  protected int getFragmentContentResId()
  {
    return (mIsTabletLayout ? R.id.fragment_container : super.getFragmentContentResId());
  }

  @Nullable
  Fragment getFragment(Class<? extends Fragment> clazz)
  {
    if (!mIsTabletLayout)
      throw new IllegalStateException("Must be called for tablets only!");

    return getSupportFragmentManager().findFragmentByTag(clazz.getName());
  }

  void replaceFragmentInternal(Class<? extends Fragment> fragmentClass, Bundle args)
  {
    super.replaceFragment(fragmentClass, args, null);
  }

  @Override
  public void replaceFragment(@NonNull Class<? extends Fragment> fragmentClass, @Nullable Bundle args,
                              @Nullable Runnable completionListener)
  {
    if (mPanelAnimator.isVisible() && getFragment(fragmentClass) != null)
    {
      if (completionListener != null)
        completionListener.run();
      return;
    }

    mPanelAnimator.show(fragmentClass, args, completionListener);
  }

  private void showBookmarks()
  {
    BookmarkCategoriesActivity.start(this);
  }

  private void onAddPlace()
  {
    showPositionChooserForEditor(false, false);
  }

  private void showHelp()
  {
    Intent intent = new Intent(this, HelpActivity.class);
    startActivity(intent);
  }

  private void showSearch(String query)
  {
    closeSearchToolbar(false, true);
    if (mIsTabletLayout)
    {
      final Bundle args = new Bundle();
      args.putString(SearchActivity.EXTRA_QUERY, query);
      replaceFragment(SearchFragment.class, args, null);
    }
    else
    {
      SearchActivity.start(this, query);
    }
  }

  public void showEditor()
  {
    // OSM editing is not supported. Local bookmark editing is separate.
  }

  private void shareMyLocation()
  {
    final Location loc = MwmApplication.from(this).getLocationHelper().getSavedLocation();
    if (loc != null)
    {
      SharingUtils.shareLocation(this, loc);
      return;
    }

    dismissLocationErrorDialog();
    mLocationErrorDialog = new PaletteAlertDialogBuilder(MwmActivity.this)
                               .setMessage(R.string.unknown_current_position)
                               .setCancelable(true)
                               .setPositiveButton(R.string.ok, null)
                               .setOnDismissListener(dialog -> mLocationErrorDialog = null)
                               .show();
  }

  private void showDownloader(boolean openDownloaded)
  {
    final Bundle args = new Bundle();
    args.putBoolean(DownloaderActivity.EXTRA_OPEN_DOWNLOADED, openDownloaded);
    if (mIsTabletLayout)
    {
      closeSearchToolbar(false, true);
      replaceFragment(DownloaderFragment.class, args, null);
    }
    else
    {
      startActivity(new Intent(this, DownloaderActivity.class).putExtras(args));
    }
  }

  @Override
  public void onDisplayChangedToCar(@NonNull Runnable onTaskFinishedCallback)
  {
    startActivity(new Intent(this, MapPlaceholderActivity.class));
    mMapController.setOnDestroyListener(onTaskFinishedCallback);
    finish();
  }

  @Override
  public void onConfigurationChanged(@NonNull Configuration newConfig)
  {
    super.onConfigurationChanged(newConfig);

    final int newType = newConfig.uiMode & Configuration.UI_MODE_TYPE_MASK;
    final int oldType = mLastUiMode & Configuration.UI_MODE_TYPE_MASK;

    mLastUiMode = newConfig.uiMode;

    final boolean carModeChanged =
        newType != oldType && (newType == Configuration.UI_MODE_TYPE_CAR || oldType == Configuration.UI_MODE_TYPE_CAR);

    if (carModeChanged)
      return;

    makeNavigationBarTransparentInLightMode();
    recreate();
  }

  @SuppressLint("InlinedApi")
  @CallSuper
  @Override
  protected void onSafeCreate(@Nullable Bundle savedInstanceState)
  {
    super.onSafeCreate(savedInstanceState);
    mQrCenterSelection = savedInstanceState != null && savedInstanceState.getBoolean("es_qr_center_selection");
    routeForNoteEditor = savedInstanceState == null ? null : savedInstanceState.getString("es_route_note_editor");
    pendingNoteMapLink = savedInstanceState == null ? null : savedInstanceState.getString("es_pending_note_map_link");

    mIsTabletLayout = getResources().getBoolean(R.bool.tabletLayout);

    if (!mIsTabletLayout)
      getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);

    setContentView(R.layout.activity_map);
    makeNavigationBarTransparentInLightMode();

    mPlacePageViewModel = new ViewModelProvider(this).get(PlacePageViewModel.class);
    mMapButtonsViewModel = new ViewModelProvider(this).get(MapButtonsViewModel.class);
    mRoutePreviewController = new RoutePreviewController(this, mMapButtonsViewModel);
    // We don't need to manually handle removing the observers it follows the activity lifecycle
    mMapButtonsViewModel.getBottomButtonsHeight().observe(this, this::onMapBottomButtonsHeightChange);
    mMapButtonsViewModel.getLayoutMode().observe(this, this::initNavigationButtons);

    mSearchController = new FloatingSearchToolbarController(this, this);
    mSearchController.getToolbar().setBackground(ContextCompat.getDrawable(this, R.drawable.bg_search_radius));
    mSearchController.getToolbar().getViewTreeObserver();

    // Note: You must call registerForActivityResult() before the fragment or activity is created.
    mLocationPermissionRequest = registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(),
                                                           this::onLocationPermissionsResult);
    mLocationResolutionRequest = registerForActivityResult(new ActivityResultContracts.StartIntentSenderForResult(),
                                                           this::onLocationResolutionResult);
    mPostNotificationPermissionRequest = registerForActivityResult(new ActivityResultContracts.RequestPermission(),
                                                                   this::onPostNotificationPermissionResult);
    mPowerSaveSettings =
        registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), this::onPowerSaveResult);

    mSettingsLauncher =
        registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), this::onSettingsResult);

    mShareLauncher = SharingUtils.RegisterLauncher(this);

    mDisplayManager = MwmApplication.from(this).getDisplayManager();
    if (mDisplayManager.isCarDisplayUsed())
    {
      startActivity(new Intent(this, MapPlaceholderActivity.class));
      finish();
      return;
    }
    mDisplayManager.addListener(DisplayType.Device, this);

    final Intent intent = getIntent();
    final boolean isLaunchByDeepLink = intent != null && !intent.hasCategory(Intent.CATEGORY_LAUNCHER);
    initViews(isLaunchByDeepLink);
    updateViewsInsets();

    if (getIntent().getBooleanExtra(EXTRA_UPDATE_THEME, false))
      ThemeSwitcher.INSTANCE.restart(mMapController.isRenderingActive());

    /*
     * onRenderingInitializationFinished() hook is not called when MwmActivity is recreated with the already
     * initialized Drape engine. This can happen when the activity is swiped away from the most recent app lists
     * during navigation and then restarted from the launcher. Call this hook explicitly here to run operations
     * that require initialized Drape, such as restoring navigation and processing incoming intents.
     * https://github.com/organicmaps/organicmaps/issues/6712
     */
    if (Map.isEngineCreated())
      onRenderingInitializationFinished();

    backupRunner = new PeriodicBackupRunner(this);
  }

  private void onSettingsResult(ActivityResult activityResult)
  {
    if (activityResult.getResultCode() == Activity.RESULT_OK)
    {
      Intent data = activityResult.getData();
      if (data != null && data.hasExtra(MwmActivity.this.getString(R.string.pref_left_button)))
      {
        MapButtonsController mMapButtonsController =
            (MapButtonsController) getSupportFragmentManager().findFragmentById(R.id.map_buttons);
        if (mMapButtonsController != null)
        {
          mMapButtonsController.reloadLeftButton(buttonsHolder.getActiveButton());
        }
      }
    }
  }

  private boolean mQrCenterSelection;
  private androidx.appcompat.app.AlertDialog mMixedPlanningDialog;
  private final app.organicmaps.sdk.routing.MixedRouteDraft mMixedDraft =
      RoutingController.get().getMixedDraft();
  private long mMixedPreviewId;
  private long mMixedLibraryRequest;
  private String routeForNoteEditor;
  private final ActivityResultLauncher<Intent> noteEditorLauncher =
      registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        String id = routeForNoteEditor;
        routeForNoteEditor = null;
        if (id != null) reopenRouteAfterNoteEditor(id);
      });
  private final Handler mMixedPreviewHandler = new Handler(Looper.getMainLooper());
  private final Runnable mMixedPreviewWatch = new Runnable() {
    @Override public void run()
    {
      if (mMixedPreviewId == 0) return;
      if (!RoutingController.get().isPlanning() || Framework.nativeGetMixedPlanningStatus(mMixedPreviewId) != 2)
        closeMixedMapPreview();
      else
        mMixedPreviewHandler.postDelayed(this, 500);
    }
  };

  private void refreshCrosshair()
  {
    View crosshair = findViewById(R.id.es_map_crosshair);
    if (crosshair == null)
      return;
    boolean selecting = ChoosePositionMode.get() != ChoosePositionMode.None || mQrCenterSelection;
    boolean planning = RoutingController.get().isPlanning() && !RoutingController.get().isPreviewingTurn();
    crosshair.setVisibility(Config.isMapCrosshairEnabled() || selecting || planning ? View.VISIBLE : View.GONE);
  }

  private boolean canEditRoutePoints()
  {
    RoutingController controller = RoutingController.get();
    return !mMapTouchesLocked && !isFinishing() && controller.isPlanning() &&
        !controller.isMixedJourney() && !controller.isBuilding() && !controller.isPreviewingTurn() &&
        ChoosePositionMode.get() == ChoosePositionMode.None && !mQrCenterSelection;
  }

  /** Select the exact visible crosshair pixel, not the routing-adjusted viewport center. */
  public void showRouteCenterActions() { selectRouteCenter(false); }

  public void appendRouteCenter() { selectRouteCenter(true); }

  private void selectRouteCenter(boolean append)
  {
    if (!canEditRoutePoints())
    {
      Toast.makeText(this, R.string.es_route_edit_unavailable, Toast.LENGTH_SHORT).show();
      return;
    }
    View crosshair = findViewById(R.id.es_map_crosshair);
    if (mMapController == null || !mMapController.isRenderingActive() ||
        crosshair == null || !crosshair.isShown() || crosshair.getWidth() == 0) return;
    View map = mMapController.getView();
    if (map.getWidth() == 0 || map.getHeight() == 0) return;
    int[] mapLocation = new int[2], markLocation = new int[2];
    map.getLocationInWindow(mapLocation);
    crosshair.getLocationInWindow(markLocation);
    double x = markLocation[0] - mapLocation[0] + crosshair.getWidth() / 2.0;
    double y = markLocation[1] - mapLocation[1] + crosshair.getHeight() / 2.0;
    if (!(x >= 0 && x < map.getWidth() && y >= 0 && y < map.getHeight())) return;
    double[] center = Framework.nativeGetLatLonAtScreenPixel(x, y);
    if (center == null || center.length < 2 || !(center[0] >= -90 && center[0] <= 90) ||
        !(center[1] >= -180 && center[1] <= 180)) return;
    RoutingController controller = RoutingController.get();
    if (append)
    {
      RouteMarkData[] points = Framework.nativeGetRoutePoints();
      if (points.length < 2) appendCenterPoint(center);
      else new PaletteAlertDialogBuilder(this).setTitle(R.string.es_route_add_point)
          .setItems(new CharSequence[]{getText(R.string.es_route_append_end),getText(R.string.es_route_insert_between)},
              (dialog,which) -> {
                if (!canEditRoutePoints()) return;
                if (which == 0) appendCenterPoint(center);
                else showInsertionLegs(points,center);
              }).setNegativeButton(android.R.string.cancel,null).show();
      return;
    }
    MapObject point = MapObject.createMapObject(FeatureId.EMPTY, MapObject.POI, "", "", center[0], center[1]);
    ArrayList<CharSequence> choices = new ArrayList<>();
    choices.add(getText(R.string.es_route_center_start));
    choices.add(getText(R.string.es_route_center_finish));
    if (controller.getStartPoint() != null && controller.getEndPoint() != null && controller.isStopPointAllowed())
      choices.add(getText(R.string.es_route_insert_between));
    new PaletteAlertDialogBuilder(this)
        .setTitle(getString(R.string.es_route_center_coordinates, center[0], center[1]))
        .setItems(choices.toArray(new CharSequence[0]), (dialog, which) -> {
          if (!canEditRoutePoints()) return;
          for (RouteMarkData existing : Framework.nativeGetRoutePoints())
          {
            if (Math.abs(existing.mLat - point.getLat()) <= 1e-8 &&
                Math.abs(existing.mLon - point.getLon()) <= 1e-8)
            {
              Toast.makeText(this, R.string.es_route_duplicate_point, Toast.LENGTH_SHORT).show();
              return;
            }
          }
          if (which == 0) controller.setStartPoint(point);
          else if (which == 1) controller.setEndPoint(point);
          else if (which == 2 && controller.getStartPoint() != null &&
              controller.getEndPoint() != null && controller.isStopPointAllowed())
          {
            showInsertionLegs(Framework.nativeGetRoutePoints(),center);
            return;
          }
          closePlacePage();
        })
        .setNegativeButton(android.R.string.cancel, null).show();
  }

  private void appendCenterPoint(double[] center)
  {
    if (!canEditRoutePoints() || !RoutingController.get().appendDraftPoint(center[0],center[1]))
      Toast.makeText(this,R.string.es_route_append_failed,Toast.LENGTH_SHORT).show();
    else closePlacePage();
  }

  private void showInsertionLegs(RouteMarkData[] points,double[] center)
  {
    if (points.length < 2 || !canEditRoutePoints()) return;
    CharSequence[] labels = new CharSequence[points.length-1];
    for (int i = 0; i < labels.length; i++)
    {
      RouteMarkData a = points[i], b = points[i+1];
      String from = a.mTitle == null || a.mTitle.isEmpty() ?
          getString(R.string.es_route_center_coordinates,a.mLat,a.mLon) : a.mTitle;
      String to = b.mTitle == null || b.mTitle.isEmpty() ?
          getString(R.string.es_route_center_coordinates,b.mLat,b.mLon) : b.mTitle;
      labels[i] = getString(R.string.es_route_insert_leg,i+1,i+2,from,to);
    }
    new PaletteAlertDialogBuilder(this).setTitle(R.string.es_route_insert_between)
        .setItems(labels,(dialog,which) -> {
          if (!canEditRoutePoints() ||
              !RoutingController.get().insertDraftPoint(points,which+1,center[0],center[1]))
            Toast.makeText(this,R.string.es_route_append_failed,Toast.LENGTH_SHORT).show();
          else
          {
            closeMixedMapPreview();
            closePlacePage();
          }
        }).setNegativeButton(android.R.string.cancel,null).show();
  }

  public void showMixedRoutePlanner()
  {
    if (RoutingController.get().isMixedJourney())
    {
      showMixedJourneyControls();
      return;
    }
    mMixedLibraryRequest++;
    if (closeMixedMapPreview()) return;
    if (!canEditRoutePoints())
    {
      Toast.makeText(this, R.string.es_route_edit_unavailable, Toast.LENGTH_SHORT).show();
      return;
    }
    if (mMixedPlanningDialog != null) mMixedPlanningDialog.dismiss();
    mMixedPlanningDialog = app.organicmaps.routing.MixedRouteDialog.show(this,
        Framework.nativeGetRoutePoints(), RoutingController.get().getLastRouterType(),
        mMixedDraft, this::onMixedMapPreviewShown, this::onBeginMixedJourney);
  }

  private boolean onBeginMixedJourney(long id)
  {
    if (!RoutingController.get().beginMixedJourney(id)) return false;
    mMixedPreviewHandler.post(this::showMixedJourneyControls);
    return true;
  }

  private void showMixedJourneyControls()
  {
    if (isFinishing() || isDestroyed() || !getLifecycle().getCurrentState().isAtLeast(
        androidx.lifecycle.Lifecycle.State.RESUMED) || !RoutingController.get().isMixedJourney() ||
        !RoutingController.get().isPlanning()) return;
    if (!showRoutingDisclaimer()) return;
    if (mMixedPlanningDialog != null) mMixedPlanningDialog.dismiss();
    mMixedPlanningDialog = app.organicmaps.routing.MixedJourneyDialog.show(this);
  }

  @Override
  public void onMixedJourneyChanged()
  {
    updateMixedPreviewButton();
    mMixedPreviewHandler.post(() -> {
      if (mMixedPlanningDialog == null || !mMixedPlanningDialog.isShowing())
        showMixedJourneyControls();
    });
  }

  public void showSavedMixedRoutes()
  {
    final long request = ++mMixedLibraryRequest;
    closeMixedMapPreview();
    if (!canEditRoutePoints()) return;
    if (mMixedPlanningDialog != null) mMixedPlanningDialog.dismiss();
    Context context = getApplicationContext();
    app.organicmaps.sdk.util.concurrency.ThreadPool.getStorage().execute(() -> {
      java.util.List<app.organicmaps.routing.MixedRouteLibrary.Entry> entries = null;
      MixedJourneyRecovery.Snapshot recovery = null;
      boolean recoveryError = false;
      try { entries = app.organicmaps.routing.MixedRouteLibrary.list(context); }
      catch (Exception ignored) {}
      try { recovery = MixedJourneyRecovery.read(context); }
      catch (Exception ignored) { recoveryError = true; }
      final var result = entries;
      final var checkpoint = recovery;
      final boolean failedRecovery = recoveryError;
      runOnUiThread(() -> {
        if (request != mMixedLibraryRequest || isFinishing() || isDestroyed() ||
            !getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) ||
            !canEditRoutePoints()) return;
        if (failedRecovery)
          Toast.makeText(this,R.string.es_mixed_recovery_error,Toast.LENGTH_LONG).show();
        if (result == null)
          Toast.makeText(this,R.string.es_mixed_library_error,Toast.LENGTH_LONG).show();
        if (checkpoint == null && (result == null || result.isEmpty()))
        {
          if (!failedRecovery && result != null)
            Toast.makeText(this,R.string.es_mixed_library_empty,Toast.LENGTH_LONG).show();
          return;
        }
        int offset = checkpoint == null ? 0 : 1;
        CharSequence[] labels = new CharSequence[(result == null ? 0 : result.size())+offset];
        if (checkpoint != null)
          labels[0] = getString(R.string.es_mixed_recovery_item,checkpoint.legCount());
        if (result != null)
          for (int i = 0; i < result.size(); i++)
            labels[i+offset] = getString(R.string.es_mixed_saved_item,result.get(i).name,result.get(i).legCount());
        mMixedPlanningDialog = new PaletteAlertDialogBuilder(this).setTitle(R.string.es_mixed_saved_routes)
            .setItems(labels,(d,which) -> {
              if (checkpoint != null && which == 0) showMixedRecoveryActions(checkpoint);
              else if (result != null) showSavedMixedActions(result.get(which-offset));
            }).setNegativeButton(android.R.string.cancel,null).show();
      });
    });
  }

  private void showMixedRecoveryActions(MixedJourneyRecovery.Snapshot checkpoint)
  {
    if (!canEditRoutePoints()) return;
    CharSequence[] choices = {getText(R.string.es_mixed_recovery_current),
        getText(R.string.es_mixed_recovery_planned),getText(R.string.es_mixed_recovery_discard)};
    mMixedPlanningDialog = new PaletteAlertDialogBuilder(this).setTitle(R.string.es_mixed_recovery_title)
        .setMessage(R.string.es_mixed_recovery_help)
        .setPositiveButton(R.string.es_mixed_load,(d,w) -> {
          if (!canEditRoutePoints()) return;
          mMixedPlanningDialog = new PaletteAlertDialogBuilder(this).setTitle(R.string.es_mixed_recovery_title)
              .setItems(choices,(choice,which) -> {
                if (!canEditRoutePoints()) return;
                if (which == 2) { confirmDiscardMixedRecovery(checkpoint); return; }
                try
                {
                  MixedRouteDraft draft;
                  if (which == 0)
                  {
                    Location fix = MwmApplication.from(this).getLocationHelper().getSavedLocation();
                    if (!LocationUtils.checkFineLocationPermission(this) || !RoutingController.validMixedFix(fix))
                    {
                      Toast.makeText(this,R.string.es_mixed_location_missing,Toast.LENGTH_LONG).show();
                      return;
                    }
                    draft = checkpoint.draftWithStart(fix.getLatitude(),fix.getLongitude());
                  }
                  else draft = checkpoint.draft();
                  loadMixedDraftIntoPlanner(draft);
                }
                catch (IllegalArgumentException ex)
                {
                  Toast.makeText(this,R.string.es_mixed_recovery_invalid_start,Toast.LENGTH_LONG).show();
                }
              }).setNegativeButton(android.R.string.cancel,null).show();
        }).setNegativeButton(android.R.string.cancel,null).show();
  }

  private void confirmDiscardMixedRecovery(MixedJourneyRecovery.Snapshot checkpoint)
  {
    mMixedPlanningDialog = new PaletteAlertDialogBuilder(this).setTitle(R.string.es_mixed_recovery_discard)
        .setMessage(R.string.es_mixed_recovery_discard_confirm)
        .setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(R.string.es_mixed_delete,(d,w) -> {
          if (!canEditRoutePoints()) return;
          Context context = getApplicationContext();
          app.organicmaps.sdk.util.concurrency.ThreadPool.getStorage().execute(() -> {
            boolean ok = false;
            try { ok = MixedJourneyRecovery.clearIfUnchanged(context,checkpoint); }
            catch (Exception ignored) {}
            final boolean success = ok;
            runOnUiThread(() -> {
              if (isFinishing() || isDestroyed() || !canEditRoutePoints() ||
                  !getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return;
              if (!success) Toast.makeText(this,R.string.es_mixed_recovery_error,Toast.LENGTH_LONG).show();
              showSavedMixedRoutes();
            });
          });
        }).show();
  }

  private void showSavedMixedActions(app.organicmaps.routing.MixedRouteLibrary.Entry entry)
  {
    if (!canEditRoutePoints()) return;
    android.widget.LinearLayout body = new android.widget.LinearLayout(this);
    body.setOrientation(android.widget.LinearLayout.VERTICAL);
    int pad = Math.round(16*getResources().getDisplayMetrics().density);
    body.setPadding(pad,pad,pad,pad);
    android.widget.TextView details = new android.widget.TextView(this);
    details.setText(R.string.es_mixed_load_confirm);
    body.addView(details);
    String linkedId = app.organicmaps.settings.NoteLinks.id(entry.note);
    if (!entry.note.isEmpty())
    {
      android.widget.TextView note = new android.widget.TextView(this);
      String value = null, title = "";
      if (linkedId != null)
      {
        try
        {
          var store=app.organicmaps.settings.NotesStore.open(this);
          value=store.read(linkedId);
          if (value != null) title=store.titleOf(linkedId);
        }
        catch (java.io.IOException ignored) {}
      }
      note.setText(linkedId == null ? entry.note : value == null ? getString(R.string.es_note_missing) :
          title.isEmpty() ? value : title+"\n\n"+value);
      note.setTextSize(17);
      note.setTextIsSelectable(true);
      body.addView(note);
      if (linkedId != null && value != null)
      {
        android.widget.Button edit = new android.widget.Button(this);
        edit.setText(R.string.es_note_edit);
        body.addView(edit);
        edit.setOnClickListener(v -> {
          routeForNoteEditor = entry.id;
          noteEditorLauncher.launch(app.organicmaps.settings.NotePicker.editIntent(this,linkedId));
        });
      }
    }
    android.widget.Button attach = new android.widget.Button(this);
    attach.setText(entry.note.isEmpty() ? R.string.es_note_attach : R.string.es_note_replace);
    body.addView(attach);
    attach.setOnClickListener(v -> app.organicmaps.settings.NotePicker.show(this,text -> {
      if (canEditRoutePoints()) updateSavedRouteNote(entry,app.organicmaps.settings.NoteLinks.withLink("",text));
    }));
    if (!entry.note.isEmpty())
    {
      android.widget.Button remove = new android.widget.Button(this);
      remove.setText(R.string.es_note_detach);
      body.addView(remove);
      remove.setOnClickListener(v -> new PaletteAlertDialogBuilder(this)
          .setMessage(R.string.es_note_detach_confirm).setNegativeButton(android.R.string.cancel,null)
          .setPositiveButton(android.R.string.ok,(d,w) -> updateSavedRouteNote(entry,"")).show());
    }
    android.widget.ScrollView scroll = new android.widget.ScrollView(this);
    scroll.addView(body);
    mMixedPlanningDialog = new PaletteAlertDialogBuilder(this).setTitle(entry.name)
        .setView(scroll)
        .setPositiveButton(R.string.es_mixed_load,(d,w) -> {
          if (canEditRoutePoints()) loadMixedDraftIntoPlanner(entry.draft());
        })
        .setNeutralButton(R.string.es_mixed_delete,(d,w) -> confirmDeleteMixed(entry))
        .setNegativeButton(android.R.string.cancel,null).show();
  }

  private void reopenRouteAfterNoteEditor(String id)
  {
    final long request = ++mMixedLibraryRequest;
    Context context = getApplicationContext();
    app.organicmaps.sdk.util.concurrency.ThreadPool.getStorage().execute(() -> {
      app.organicmaps.routing.MixedRouteLibrary.Entry found = null;
      try
      {
        for (var entry : app.organicmaps.routing.MixedRouteLibrary.list(context))
          if (entry.id.equals(id)) { found = entry; break; }
      }
      catch (Exception ignored) {}
      final var result = found;
      runOnUiThread(() -> {
        if (request != mMixedLibraryRequest || isFinishing() || isDestroyed() || !canEditRoutePoints()) return;
        if (result != null && getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
          showSavedMixedActions(result);
      });
    });
  }

  private void updateSavedRouteNote(app.organicmaps.routing.MixedRouteLibrary.Entry entry,String note)
  {
    if (!canEditRoutePoints()) return;
    final long request = ++mMixedLibraryRequest;
    Context context = getApplicationContext();
    app.organicmaps.sdk.util.concurrency.ThreadPool.getStorage().execute(() -> {
      app.organicmaps.routing.MixedRouteLibrary.Entry updated = null;
      try { updated = app.organicmaps.routing.MixedRouteLibrary.setNote(context,entry,note); }
      catch (Exception ignored) {}
      final var result = updated;
      runOnUiThread(() -> {
        if (request != mMixedLibraryRequest || isFinishing() || isDestroyed() || !canEditRoutePoints() ||
            !getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return;
        if (result == null)
        {
          Toast.makeText(this,R.string.es_mixed_library_error,Toast.LENGTH_LONG).show();
          return;
        }
        if (mMixedPlanningDialog != null) mMixedPlanningDialog.dismiss();
        showSavedMixedActions(result);
      });
    });
  }

  private void loadMixedDraftIntoPlanner(MixedRouteDraft draft)
  {
    if (!canEditRoutePoints() || !RoutingController.get().loadMixedDraft(draft.plan())) return;
    var plan = draft.plan();
    RouteMarkData[] actual = Framework.nativeGetRoutePoints();
    if (actual.length != plan.points().size())
    {
      Toast.makeText(this,R.string.es_mixed_library_error,Toast.LENGTH_LONG).show();
      return;
    }
    long[] ids = new long[plan.points().size()];
    double[] xy = new double[ids.length*2];
    String[] modes = new String[plan.legCount()];
    for (int i = 0; i < ids.length; i++)
    {
      var point = plan.points().get(i);
      double deltaLon = Math.abs(actual[i].mLon-point.lon);
      if (!(Math.abs(actual[i].mLat-point.lat) <= 1e-8 &&
          Math.min(deltaLon,Math.abs(deltaLon-360)) <= 1e-8))
      {
        Toast.makeText(this,R.string.es_mixed_library_error,Toast.LENGTH_LONG).show();
        return;
      }
      ids[i] = point.id;
      xy[i*2] = actual[i].mLat;
      xy[i*2+1] = actual[i].mLon;
    }
    for (int i = 0; i < modes.length; i++) modes[i] = plan.modes().get(i).name();
    try { mMixedDraft.restore(plan.revision,draft.nextId(),ids,xy,modes); }
    catch (IllegalArgumentException ex)
    {
      Toast.makeText(this,R.string.es_mixed_library_error,Toast.LENGTH_LONG).show();
      return;
    }
    showMixedRoutePlanner();
  }

  private void confirmDeleteMixed(app.organicmaps.routing.MixedRouteLibrary.Entry entry)
  {
    mMixedPlanningDialog = new PaletteAlertDialogBuilder(this).setTitle(entry.name)
        .setMessage(R.string.es_mixed_delete_confirm)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.es_mixed_delete, (d, w) -> {
          Context context = getApplicationContext();
          app.organicmaps.sdk.util.concurrency.ThreadPool.getStorage().execute(() -> {
            boolean ok = false;
            try { ok = app.organicmaps.routing.MixedRouteLibrary.delete(context, entry.id); }
            catch (Exception ignored) {}
            final boolean success = ok;
            runOnUiThread(() -> {
              if (isFinishing() || isDestroyed() || !canEditRoutePoints()) return;
              if (!success) Toast.makeText(this, R.string.es_mixed_library_error, Toast.LENGTH_LONG).show();
              showSavedMixedRoutes();
            });
          });
        }).show();
  }

  private void updateMixedPreviewButton()
  {
    android.widget.TextView button = findViewById(R.id.es_route_mixed);
    if (button != null)
      button.setText(RoutingController.get().isMixedJourney() ? R.string.es_mixed_journey_title :
          mMixedPreviewId != 0 ? R.string.es_mixed_close_map : R.string.es_mixed_title);
  }

  private void onMixedMapPreviewShown(long id)
  {
    mMixedPreviewId = id;
    updateMixedPreviewButton();
    mMixedPreviewHandler.removeCallbacks(mMixedPreviewWatch);
    mMixedPreviewHandler.post(mMixedPreviewWatch);
    Toast.makeText(this, R.string.es_mixed_map_planning_only, Toast.LENGTH_LONG).show();
  }

  private boolean closeMixedMapPreview()
  {
    if (mMixedPreviewId == 0) return false;
    boolean wasCurrent = Framework.nativeGetMixedPlanningStatus(mMixedPreviewId) == 2;
    Framework.nativeCancelMixedPlanning(mMixedPreviewId);
    mMixedPreviewId = 0;
    mMixedPreviewHandler.removeCallbacks(mMixedPreviewWatch);
    updateMixedPreviewButton();
    return wasCurrent;
  }

  private void saveMixedDraft(Bundle out)
  {
    var plan = mMixedDraft.plan();
    // Keep large drafts in the process-wide routing controller, not the Binder state parcel.
    if (plan == null || plan.points().size() > 2048) return;
    long[] ids = new long[plan.points().size()];
    double[] coordinates = new double[ids.length * 2];
    String[] modes = new String[plan.legCount()];
    for (int i = 0; i < ids.length; i++)
    {
      var point = plan.points().get(i);
      ids[i] = point.id;
      coordinates[2*i] = point.lat;
      coordinates[2*i+1] = point.lon;
    }
    for (int i = 0; i < modes.length; i++)
      modes[i] = plan.modes().get(i) == null ? null : plan.modes().get(i).name();
    Bundle state = new Bundle();
    state.putLong("revision", plan.revision);
    state.putLong("next", mMixedDraft.nextId());
    state.putLongArray("ids", ids);
    state.putDoubleArray("coordinates", coordinates);
    state.putStringArray("modes", modes);
    out.putBundle("es_mixed_draft", state);
  }

  private void restoreMixedDraft(Bundle in)
  {
    Bundle state = in.getBundle("es_mixed_draft");
    if (state == null || mMixedDraft.plan() != null) return;
    try
    {
      mMixedDraft.restore(state.getLong("revision", -1), state.getLong("next", 0),
          state.getLongArray("ids"), state.getDoubleArray("coordinates"), state.getStringArray("modes"));
    }
    catch (IllegalArgumentException ex)
    {
      mMixedDraft.clear();
    }
  }

  public void showRouteAnalysis()
  {
    closeMixedMapPreview();
    if (!canEditRoutePoints())
    {
      Toast.makeText(this, R.string.es_route_edit_unavailable, Toast.LENGTH_SHORT).show();
      return;
    }
    RouteMarkData[] points = Framework.nativeGetRoutePoints();
    if (points.length < 2)
    {
      Toast.makeText(this, R.string.es_route_analysis_missing, Toast.LENGTH_SHORT).show();
      return;
    }
    StringBuilder output = new StringBuilder();
    double total = 0;
    boolean approximate = false;
    for (int i = 1; i < points.length; i++)
    {
      RouteMarkData a = points[i-1], b = points[i];
      if (!app.organicmaps.sdk.measurements.Geodesy.valid(a.mLat, a.mLon) ||
          !app.organicmaps.sdk.measurements.Geodesy.valid(b.mLat, b.mLon))
      {
        Toast.makeText(this, R.string.es_geo_invalid, Toast.LENGTH_SHORT).show();
        return;
      }
      app.organicmaps.sdk.measurements.Geodesy.Inverse leg =
          app.organicmaps.sdk.measurements.Geodesy.inverse(a.mLat, a.mLon, b.mLat, b.mLon);
      total += leg.distanceM;
      approximate |= leg.approximate;
      String heading = Double.isNaN(leg.initialDeg) ? "—" : getString(R.string.es_astro_angle, leg.initialDeg);
      output.append(getString(R.string.es_route_analysis_leg, i, i+1, leg.distanceM, heading)).append("\n");
    }
    output.append("\n").append(getString(R.string.es_route_analysis_direct_total, total));
    if (approximate) output.append("\n").append(getString(R.string.es_geo_approximate));
    RoutingController controller = RoutingController.get();
    if (controller.isBuilt())
    {
      var geometry = controller.getRouteGeometry();
      double length = 0;
      boolean valid = geometry.getPointCount() >= 2;
      for (int i = 1; valid && i < geometry.mJunctions.length; i++)
      {
        var a = geometry.mJunctions[i-1];
        var b = geometry.mJunctions[i];
        if (a == null || b == null || !app.organicmaps.sdk.measurements.Geodesy.valid(a.mLat, a.mLon) ||
            !app.organicmaps.sdk.measurements.Geodesy.valid(b.mLat, b.mLon))
          valid = false;
        else length += app.organicmaps.sdk.measurements.Geodesy.inverse(a.mLat, a.mLon, b.mLat, b.mLon).distanceM;
      }
      if (valid)
      {
        output.append("\n").append(getString(R.string.es_route_analysis_geometry, length));
        if (total > 0) output.append("\n").append(getString(R.string.es_route_analysis_ratio, length / total));
      }
      if (!controller.isRulerRouterType() && !controller.isTransitType() && controller.getCachedRoutingInfo() != null)
      {
        int seconds = controller.getCachedRoutingInfo().totalTimeInSeconds;
        if (seconds > 0)
          output.append("\n").append(getString(R.string.es_route_analysis_time,
              seconds / 3600, seconds / 60 % 60, seconds % 60));
      }
      else if (controller.isTransitType() && controller.getCachedTransitInfo() != null)
      {
        int seconds = controller.getCachedTransitInfo().getTotalTime();
        if (seconds > 0)
          output.append("\n").append(getString(R.string.es_route_analysis_time,
              seconds / 3600, seconds / 60 % 60, seconds % 60));
      }
    }
    else output.append("\n").append(getString(R.string.es_route_analysis_not_built));
    var dialog = new PaletteAlertDialogBuilder(this).setTitle(R.string.es_route_analysis)
        .setMessage(output.toString()).setPositiveButton(android.R.string.ok, null);
    if (controller.isBuilt() && !controller.isRulerRouterType() &&
        !controller.isVehicleRouterType() && !controller.isTransitType())
      dialog.setNeutralButton(R.string.es_profile_title, (d, w) ->
          app.organicmaps.routing.RouteElevationDialog.show(this));
    dialog.show();
  }

  public void showRouteWaypointEditor()
  {
    if (!canEditRoutePoints())
    {
      Toast.makeText(this, R.string.es_route_edit_unavailable, Toast.LENGTH_SHORT).show();
      return;
    }
    RouteMarkData[] points = Framework.nativeGetRoutePoints();
    ArrayList<CharSequence> labels = new ArrayList<>();
    ArrayList<Integer> indices = new ArrayList<>();
    for (int i = 1; i + 1 < points.length; i++)
    {
      RouteMarkData p = points[i];
      if (p.mPointType != RouteMarkType.Intermediate || p.mIsPassed) continue;
      String title = p.mTitle == null || p.mTitle.isEmpty() ?
          getString(R.string.es_route_center_coordinates, p.mLat, p.mLon) : p.mTitle;
      labels.add(getString(R.string.es_route_waypoint_number, i, title));
      indices.add(i);
    }
    if (labels.isEmpty())
    {
      Toast.makeText(this, R.string.es_route_no_waypoints, Toast.LENGTH_SHORT).show();
      return;
    }
    new PaletteAlertDialogBuilder(this).setTitle(R.string.es_route_waypoints)
        .setItems(labels.toArray(new CharSequence[0]), (dialog, which) ->
            showRouteWaypointActions(points, indices.get(which), labels.get(which)))
        .setNegativeButton(android.R.string.cancel, null).show();
  }

  private void showRouteWaypointActions(RouteMarkData[] points, int index, CharSequence label)
  {
    if (!canEditRoutePoints()) return;
    ArrayList<CharSequence> labels = new ArrayList<>();
    ArrayList<Integer> actions = new ArrayList<>();
    if (index > 1 && points[index - 1].mPointType == RouteMarkType.Intermediate && !points[index - 1].mIsPassed)
    {
      labels.add(getText(R.string.es_route_waypoint_earlier));
      actions.add(-1);
    }
    if (index + 2 < points.length && points[index + 1].mPointType == RouteMarkType.Intermediate &&
        !points[index + 1].mIsPassed)
    {
      labels.add(getText(R.string.es_route_waypoint_later));
      actions.add(1);
    }
    labels.add(getText(R.string.es_route_waypoint_remove));
    actions.add(0);
    new PaletteAlertDialogBuilder(this).setTitle(label)
        .setItems(labels.toArray(new CharSequence[0]), (dialog, which) -> {
          if (!canEditRoutePoints() ||
              !RoutingController.get().editIntermediatePoint(points, index, actions.get(which)))
            Toast.makeText(this, R.string.es_route_edit_unavailable, Toast.LENGTH_SHORT).show();
        })
        .setNegativeButton(android.R.string.cancel, null).show();
  }

  private void refreshLightStatusBar()
  {
    refreshCrosshair();
    UiUtils.setLightStatusBar(this, !(ThemeUtils.isNightTheme() || RoutingController.get().isPlanning()
                                      || ChoosePositionMode.get() != ChoosePositionMode.None || mQrCenterSelection));
  }

  private void updateViewsInsets()
  {
    ViewCompat.setOnApplyWindowInsetsListener(mPointChooser, (view, windowInsets) -> {
      UiUtils.setViewInsetsPaddingBottom(mPointChooser, windowInsets);
      UiUtils.setViewInsetsPaddingNoBottom(mPointChooserToolbar, windowInsets);
      final int trackRecorderOffset =
          TrackRecorder.nativeIsTrackRecordingEnabled() ? dimen(this, R.dimen.map_button_size) : 0;
      mNavBarHeight = isFullscreen() ? 0 : windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
      // For the first loading, set compass top margin to status bar size
      // The top inset will be then be updated by the routing controller
      if (mCurrentWindowInsets == null)
      {
        updateCompassOffset(trackRecorderOffset + windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top,
                            windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).right);
      }
      refreshLightStatusBar();
      updateBottomWidgetsOffset(windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).left);
      mCurrentWindowInsets = windowInsets;
      return windowInsets;
    });
  }

  private int getDownloadMapsCounter()
  {
    UpdateInfo info = MapManager.nativeGetUpdateInfo(null);
    return info == null ? 0 : info.filesCount;
  }

  private void initViews(boolean isLaunchByDeeplink)
  {
    mMapController = new MapController(findViewById(R.id.map), MwmApplication.from(this).getLocationHelper(), this,
                                       this::reportUnsupported, isLaunchByDeeplink);
    getLifecycle().addObserver(mMapController);

    initNavigationButtons();

    if (!mIsTabletLayout)
    {
      mRoutingPlanInplaceController = new RoutingPlanInplaceController(this, startRoutingOptionsForResult, this, this);
      mRoutePreviewPanelController =
          new RoutePreviewPanelController(findViewById(R.id.map_container), mRoutePreviewController::exitPreview);
      removeCurrentFragment(false);
    }

    mNavigationController =
        new NavigationController(this, v -> onSettingsOptionSelected(), v -> onTrackRecordingOptionSelected(),
                this::updateBottomWidgetsOffset);
    // TrafficManager.INSTANCE.attach(mNavigationController);

    initMainMenu();
    initOnmapDownloader();
    initPositionChooser();
  }

  @Nullable
  public String getPreviewedTurnInstruction()
  {
    return mRoutePreviewController.getPreviewedTurnInstruction();
  }

  public void exitRoutePreview()
  {
    mRoutePreviewController.exitPreview();
  }

  private void initPositionChooser()
  {
    mPointChooser = findViewById(R.id.position_chooser);
    if (mPointChooser == null)
      return;

    mPointChooserToolbar = mPointChooser.findViewById(R.id.toolbar_point_chooser);
    UiUtils.showHomeUpButton(mPointChooserToolbar);
    mPointChooserToolbar.setNavigationOnClickListener(v -> closePositionChooser());
    mPointChooser.findViewById(R.id.done).setOnClickListener(v -> {
      if (mQrCenterSelection)
      {
        if (mMapController == null || !mMapController.isRenderingActive())
          return;
        View map = mMapController.getView();
        View crosshair=findViewById(R.id.es_map_crosshair);
        if(crosshair==null || !crosshair.isShown() || crosshair.getWidth()==0 ||
            map.getWidth()==0 || map.getHeight()==0) return;
        int[] mapLocation=new int[2], markLocation=new int[2];
        map.getLocationInWindow(mapLocation);
        crosshair.getLocationInWindow(markLocation);
        double x=markLocation[0]-mapLocation[0]+crosshair.getWidth()/2.0;
        double y=markLocation[1]-mapLocation[1]+crosshair.getHeight()/2.0;
        double[] center=Framework.nativeGetLatLonAtScreenPixel(x,y);
        if(center==null || center.length<2 ||
            !app.organicmaps.sdk.widget.placepage.ExploreCoordinates.valid(center[0],center[1])) return;
        hidePositionChooser();
        PointQrDialog.show(getSupportFragmentManager(),center[0],center[1]);
        return;
      }
      switch (ChoosePositionMode.get())
      {
      case Api:
        final Intent apiResult = new Intent();
        final double[] center = Framework.nativeGetScreenRectCenter();
        apiResult.putExtra(Const.EXTRA_POINT_LAT, center[0]);
        apiResult.putExtra(Const.EXTRA_POINT_LON, center[1]);
        apiResult.putExtra(Const.EXTRA_ZOOM_LEVEL, Framework.nativeGetDrawScale());
        setResult(Activity.RESULT_OK, apiResult);
        finish();
        break;
      case Editor:
        // Ignore a restored legacy editor selection.
        break;
      case None: throw new IllegalStateException("Unexpected Framework.nativeGetChoosePositionMode()");
      }
      closePositionChooser();
    });
    UiUtils.hide(mPointChooser);
  }

  private void refreshSearchToolbar()
  {
    mSearchController.showProgress(false);
    final CharSequence query = SearchEngine.INSTANCE.getQuery();
    if (!TextUtils.isEmpty(query))
    {
      mSearchController.setQuery(query);
      // Close all panels and tool bars (including search) but do not stop search backend
      closeFloatingToolbars(false, false);
      // Do not show the search tool bar if we are planning or navigating
      if (!RoutingController.get().isNavigating() && !RoutingController.get().isPlanning())
      {
        showSearchToolbar();
      }
    }
    else
    {
      closeSearchToolbar(true, true);
    }
  }

  /**
   *Hides/shows UI while keeping state
   * @param isUiHidden True to hide the UI
   **/
  public void hideOrShowUIWithoutClosingPlacePage(boolean isUiHidden)
  {
    // Used instead of closeBottomSheet to preserve state and hide instantly
    UiUtils.showIf(!isUiHidden, findViewById(R.id.place_page_container_fragment));
    mMapButtonsViewModel.setButtonsHidden(isUiHidden);
  }

  private void showSearchToolbar()
  {
    mSearchController.show();
  }

  public void showPositionChooserForAPI(@Nullable String appName)
  {
    showPositionChooser(ChoosePositionMode.Api, false, false);
    if (!TextUtils.isEmpty(appName))
    {
      setTitle(appName);
    }
  }

  public void showPositionChooserForEditor(boolean isBusiness, boolean applyPosition)
  {
    // OSM editing is not supported.
  }

  private void showPositionChooser(ChoosePositionMode mode, boolean isBusiness, boolean applyPosition)
  {
    closeFloatingToolbarsAndPanels(false);

    UiUtils.show(mPointChooser);
    mMapButtonsViewModel.setButtonsHidden(true);
    ChoosePositionMode.set(mode, isBusiness, applyPosition);
    refreshLightStatusBar();
  }

  private void hidePositionChooser()
  {
    UiUtils.hide(mPointChooser);
    mQrCenterSelection = false;
    mPointChooserToolbar.setTitle(R.string.editor_add_select_location);
    ChoosePositionMode mode = ChoosePositionMode.get();
    ChoosePositionMode.set(ChoosePositionMode.None, false, false);
    mMapButtonsViewModel.setButtonsHidden(false);
    Framework.nativeDeactivatePopup();
    refreshLightStatusBar();
    if (mode == ChoosePositionMode.Api)
      finish();
  }

  private void initNavigationButtons()
  {
    prepareNavigationButtons();
    initNavigationButtons(mMapButtonsViewModel.getLayoutMode().getValue());
  }

  private void prepareNavigationButtons()
  {
    buttonsHolder = LeftButtonsHolder.getInstance(this);
    buttonsHolder.registerButton(new LeftToggleButton() {
      private boolean isRecording = TrackRecorder.nativeIsTrackRecordingEnabled();

      @Override
      public void setChecked(boolean checked)
      {
        isRecording = checked;
      }

      @Override
      public String getCode()
      {
        return BUTTON_RECORD_TRACK_CODE;
      }

      @Override
      public String getPrefsName()
      {
        return getString(R.string.start_track_recording);
      }

      @Override
      public void drawIcon(FloatingActionButton imageView)
      {
        imageView.setImageResource(R.drawable.ic_track_recording_off);

        int color = isRecording ? ContextCompat.getColor(MwmActivity.this, R.color.active_track_recording)
                                : ThemeUtils.getColor(MwmActivity.this, R.attr.iconTint);

        ColorStateList colorStateList = ColorStateList.valueOf(color);
        imageView.setImageTintList(colorStateList);
      }

      @Override
      public void onClick(FloatingActionButton left)
      {
        onTrackRecordingOptionSelected();
        drawIcon(left);
      }
    });
  }

  private void initNavigationButtons(MapButtonsController.LayoutMode layoutMode)
  {
    // Recreate the navigation buttons with the correct layout when it changes
    if (mPreviousMapLayoutMode != layoutMode)
    {
      MapButtonsController mapButtonsController = new MapButtonsController();
      mapButtonsController.setLeftButton(buttonsHolder.getActiveButton());

      FragmentTransaction transaction =
          getSupportFragmentManager().beginTransaction().replace(R.id.map_buttons, mapButtonsController);
      transaction.commit();
      mPreviousMapLayoutMode = layoutMode;
    }
  }

  @Override
  public void onSearchCanceled()
  {
    closeSearchToolbar(true, true);
  }

  @Override
  public void onMapButtonClick(MapButtonsController.MapButtons button)
  {
    if (mMapTouchesLocked) return;
    switch (button)
    {
    case zoomIn -> Map.zoomIn();
    case zoomOut -> Map.zoomOut();
    case routePreviewPrevious -> mRoutePreviewController.previewPreviousTurn();
    case routePreviewNext -> mRoutePreviewController.previewNextTurn();
    case routePreviewCancel -> mRoutePreviewController.exitPreview();
    case myPosition ->
    {
      Logger.i(LOCATION_TAG, "The location button pressed");
      // Calls onMyPositionModeChanged(mode + 1).
      LocationState.nativeSwitchToNextMode();
    }
    case toggleMapLayer -> toggleMapLayerBottomSheet();
    case bookmarks -> showBookmarks();
    case search -> showSearch("");
    case weather ->
    {
      if (!getSupportFragmentManager().isStateSaved() &&
          getSupportFragmentManager().findFragmentByTag("ExploreSenseWeather") == null)
        new app.organicmaps.weather.WeatherDialog().show(getSupportFragmentManager(), "ExploreSenseWeather");
    }
    case instruments -> startActivity(new Intent(this, app.organicmaps.settings.InstrumentsActivity.class));
    case routePlanner ->
    {
      RoutingController controller = RoutingController.get();
      if (!controller.isPlanning() && !controller.isNavigating())
        controller.prepare(null,null);
    }
    case routeAppend -> appendRouteCenter();
    case menu ->
    {
      closeFloatingPanels();
      showBottomSheet(MAIN_MENU_ID);
    }
    case help -> showHelp();
    case trackRecordingStatus -> showTrackSaveDialog();
    }
  }

  private boolean closeBottomSheet(String id)
  {
    MenuBottomSheetFragment bottomSheet = (MenuBottomSheetFragment) getSupportFragmentManager().findFragmentByTag(id);
    if (bottomSheet == null || !bottomSheet.isAdded())
      return false;
    bottomSheet.dismiss();
    return true;
  }

  private void showBottomSheet(String id)
  {
    MenuBottomSheetFragment.newInstance(id).show(getSupportFragmentManager(), id);
  }

  private void toggleMapLayerBottomSheet()
  {
    if (!closeBottomSheet(LAYERS_MENU_ID))
      showBottomSheet(LAYERS_MENU_ID);
  }

  /**
   * @return False if the place page was already closed, true otherwise
   */
  public boolean closePlacePage()
  {
    if (mPlacePageViewModel.getMapObject().getValue() == null)
      return false;

    mPlacePageViewModel.setMapObject(null);
    return true;
  }

  /**
   * @return False if the navigation menu was already collapsed or hidden, true otherwise
   */
  public boolean collapseNavMenu()
  {
    if (mNavigationController.isNavMenuCollapsed() || mNavigationController.isNavMenuHidden())
      return false;
    mNavigationController.collapseNavMenu();
    return true;
  }

  /**
   * @return False if the side panel was already closed, true otherwise
   */
  public boolean closeSidePanel()
  {
    if (interceptBackPress())
      return true;

    return removeCurrentFragment(true);
  }

  private void closeAllFloatingPanelsTablet()
  {
    if (!mIsTabletLayout)
      return;

    closePlacePage();
    removeCurrentFragment(true);
  }

  /**
   * @return False if the position chooser was already closed, true otherwise
   */
  private boolean closePositionChooser()
  {
    if (UiUtils.isVisible(mPointChooser))
    {
      hidePositionChooser();
      return true;
    }
    return false;
  }

  /**
   * @param clearText True to clear the search query
   * @param stopSearch True to stop the search engine
   * @return False if the search toolbar was already closed and the search query was empty, true otherwise
   */
  private boolean closeSearchToolbar(boolean clearText, boolean stopSearch)
  {
    if (UiUtils.isVisible(mSearchController.getToolbar()) || !TextUtils.isEmpty(SearchEngine.INSTANCE.getQuery()))
    {
      if (stopSearch)
      {
        mSearchController.cancelSearchApiAndHide(clearText);
        mMapButtonsViewModel.setSearchOption(null);
      }
      else
      {
        mSearchController.hide();
        if (clearText)
        {
          mSearchController.clear();
        }
      }
      return true;
    }
    return false;
  }

  private void closeFloatingToolbarsAndPanels(boolean clearSearchText)
  {
    closeFloatingPanels();
    closeFloatingToolbars(clearSearchText, true);
  }

  public void closeFloatingPanels()
  {
    closeBottomSheet(LAYERS_MENU_ID);
    closeBottomSheet(MAIN_MENU_ID);
    closePlacePage();
  }

  private void closeFloatingToolbars(boolean clearSearchText, boolean stopSearch)
  {
    closePositionChooser();
    closeSearchToolbar(clearSearchText, stopSearch);
  }

  public void startLocationToPoint(final @Nullable MapObject endPoint)
  {
    closeFloatingPanels();
    if (isFullscreen())
      setFullscreen(false);

    // Calls onMyPositionModeChanged(PENDING_POSITION).
    LocationState.nativeStartPendingPositionMode();

    MapObject startPoint = MwmApplication.from(this).getLocationHelper().getMyPosition();
    RoutingController.get().prepare(startPoint, endPoint);

    // TODO: check for tablet.
    closePlacePage();
  }

  private void initMainMenu()
  {
    final View menuFrame = findViewById(R.id.menu_frame);
    mMainMenu = new MainMenu(menuFrame, (visible) -> {
      this.updateBottomWidgetsOffset();
      if (visible)
        mPlacePageViewModel.setPlacePageDistanceToTop(menuFrame.getTop());
    });

    if (mIsTabletLayout)
    {
      mPanelAnimator = new PanelAnimator(this);
    }
  }

  private void initOnmapDownloader()
  {
    mOnmapDownloader = new OnmapDownloader(this);
    if (mIsTabletLayout)
      mPanelAnimator.registerListener(mOnmapDownloader);
  }

  @Override
  protected void onSaveInstanceState(@NonNull Bundle outState)
  {
    if (RoutingController.get().isPlanning()) saveMixedDraft(outState);
    if (!mIsTabletLayout && RoutingController.get().isPlanning())
      mRoutingPlanInplaceController.onSaveState(outState);

    if (mIsTabletLayout)
    {
      RoutingPlanFragment fragment = (RoutingPlanFragment) getFragment(RoutingPlanFragment.class);
      if (fragment != null)
        fragment.saveRoutingPanelState(outState);
    }

    RoutingController.get().onSaveState();

    if (!isChangingConfigurations())
      RoutingController.get().saveRoute();
    else
      // We no longer need in a saved route if it's a configuration changing: theme switching,
      // orientation changing, etc. Otherwise, the saved route might be restored at undesirable moment.
      RoutingController.get().deleteSavedRoute();

    outState.putBoolean(POWER_SAVE_DISCLAIMER_SHOWN, mPowerSaveDisclaimerShown);
    outState.putBoolean("es_qr_center_selection", mQrCenterSelection);
    outState.putString("es_route_note_editor",routeForNoteEditor);
    outState.putString("es_pending_note_map_link",pendingNoteMapLink);
    super.onSaveInstanceState(outState);
  }

  @Override
  protected void onRestoreInstanceState(@NonNull Bundle savedInstanceState)
  {
    super.onRestoreInstanceState(savedInstanceState);
    restoreMixedDraft(savedInstanceState);
    if (mIsTabletLayout)
    {
      RoutingPlanFragment fragment = (RoutingPlanFragment) getFragment(RoutingPlanFragment.class);
      if (fragment != null)
      {
        fragment.restoreRoutingPanelState(savedInstanceState);
      }
      else if (RoutingController.get().isPlanning())
      {
        mRestoreRoutingPlanFragmentNeeded = true;
        mSavedForTabletState = savedInstanceState;
      }
    }

    if (!mIsTabletLayout && RoutingController.get().isPlanning())
      mRoutingPlanInplaceController.restoreState(savedInstanceState);

    mPowerSaveDisclaimerShown = savedInstanceState.getBoolean(POWER_SAVE_DISCLAIMER_SHOWN, false);
  }

  private void rebuildLastRoute()
  {
    RoutingController.get().attach(this);
    rebuildLastRouteInternal();
  }

  private void rebuildLastRouteInternal()
  {
    if (mRoutingPlanInplaceController == null)
      return;

    mRoutingPlanInplaceController.hideRoutingOptionsView();
    RoutingController.get().rebuildLastRoute();
  }

  private void onIsolinesStateChanged(@NonNull IsolinesState type)
  {
    if (type == IsolinesState.NODATA)
    {
      Toast.makeText(this, R.string.isolines_location_error_dialog, Toast.LENGTH_SHORT).show();
    }

    if (type == IsolinesState.EXPIREDDATA)
    {
      mAlertDialog = new PaletteAlertDialogBuilder(this)
                         .setTitle(R.string.downloader_update_maps)
                         .setMessage(R.string.isolines_activation_error_dialog)
                         .setPositiveButton(
                             R.string.ok, (dialog, which) -> startActivity(new Intent(this, DownloaderActivity.class)))
                         .setNegativeButton(R.string.cancel, null)
                         .setOnDismissListener(dialog -> mAlertDialog = null)
                         .show();
    }
  }

  @Override
  protected void onNewIntent(Intent intent)
  {
    pendingNoteMapLink=null;
    invalidateNoteMapReview();
    setIntent(intent);
    super.onNewIntent(intent);
    if (mMapController.isRenderingActive())
      processIntent();
    if (intent.getAction() != null && intent.getAction().equals(TrackRecordingService.STOP_TRACK_RECORDING))
    {
      // closes the bottom sheet in case it is opened to deal with updation of track recording status in bottom sheet.
      closeBottomSheet(MAIN_MENU_ID);
      showTrackSaveDialog();
    }
  }

  @CallSuper
  @Override
  protected void onResume()
  {
    super.onResume();
    app.organicmaps.terrain.TerrainRasterController.resume(this,this,mMapController.isRenderingActive());
    app.organicmaps.terrain.TerrainContourController.resume(this,this,mMapController.isRenderingActive());
    app.organicmaps.terrain.TerrainViewshedController.resume(this,mMapController.isRenderingActive());
    ThemeSwitcher.INSTANCE.restart(mMapController.isRenderingActive());
    refreshSearchToolbar();
    setFullscreen(isFullscreen());
    makeNavigationBarTransparentInLightMode();
    if (ChoosePositionMode.get() != ChoosePositionMode.None || mQrCenterSelection)
    {
      if (mQrCenterSelection)
        mPointChooserToolbar.setTitle(R.string.es_qr_map_center);
      UiUtils.show(mPointChooser);
      mMapButtonsViewModel.setButtonsHidden(true);
    }
    if (mOnmapDownloader != null)
      mOnmapDownloader.onResume();
    mNavigationController.refresh(getApplicationContext());
    refreshLightStatusBar();

    MwmApplication.from(this).getSensorHelper().addListener(this);
  }

  @Override
  protected void onResumeFragments()
  {
    super.onResumeFragments();
    RoutingController.get().restore();
    mMixedPreviewHandler.post(this::consumeNoteMapLink);
    if (Map.isEngineCreated())
      mMapButtonsViewModel.setTrackRecorderState(TrackRecorder.nativeIsTrackRecordingEnabled() ||
          TrackRecorder.isActiveOrStarting());
    if (Map.isEngineCreated() && TrackRecorder.nativeIsTrackRecordingEnabled() &&
        !TrackRecorder.isActiveOrStarting() && !TrackRecorder.isPaused())
      showRecoveredTrackDialog();
  }

  @Override
  protected void onPause()
  {
    app.organicmaps.terrain.TerrainRasterController.pause(this);
    app.organicmaps.terrain.TerrainContourController.pause(this);
    app.organicmaps.terrain.TerrainViewshedController.pause(this);
    invalidateNoteMapReview();
    mMixedLibraryRequest++;
    closeMixedMapPreview();
    if (mMixedPlanningDialog != null)
    {
      mMixedPlanningDialog.dismiss();
      mMixedPlanningDialog = null;
    }
    unlockMapTouches(false);
    mConsumeLockedGesture = false;
    if (mOnmapDownloader != null)
      mOnmapDownloader.onPause();
    MwmApplication.from(this).getSensorHelper().removeListener(this);
    dismissLocationErrorDialog();
    dismissAlertDialog();
    super.onPause();
  }

  @Override
  protected void onStart()
  {
    super.onStart();
    Framework.nativePlacePageActivationListener(this);
    BookmarkManager.INSTANCE.addLoadingListener(this);
    RoutingController.get().attach(this);
    MwmApplication.from(getApplicationContext()).getIsolinesManager().attach(this::onIsolinesStateChanged);
    LocationState.nativeSetListener(this);
    MwmApplication.from(this).getLocationHelper().addListener(this);
    mSearchController.attach(this);
  }

  @Override
  protected void onStop()
  {
    super.onStop();
    Framework.nativeRemovePlacePageActivationListener(this);
    BookmarkManager.INSTANCE.removeLoadingListener(this);
    MwmApplication.from(this).getLocationHelper().removeListener(this);
    if (mDisplayManager.isDeviceDisplayUsed() && !RoutingController.get().isNavigating())
    {
      LocationState.nativeRemoveListener();
      RoutingController.get().detach();
    }
    MwmApplication.from(getApplicationContext()).getIsolinesManager().detach();
    mSearchController.detach();

    final String backUrl = Framework.nativeGetParsedBackUrl();
    if (!TextUtils.isEmpty(backUrl))
      Utils.openUri(this, Uri.parse(backUrl), null);

    if (backupRunner != null && !backupRunner.isAlreadyChecked() && backupRunner.isTimeToBackup())
    {
      backupRunner.doBackup();
    }
  }

  @CallSuper
  @Override
  protected void onSafeDestroy()
  {
    super.onSafeDestroy();
    mLocationPermissionRequest.unregister();
    mLocationPermissionRequest = null;
    mLocationResolutionRequest.unregister();
    mLocationResolutionRequest = null;
    mPostNotificationPermissionRequest.unregister();
    mPostNotificationPermissionRequest = null;
    mPowerSaveSettings.unregister();
    mPowerSaveSettings = null;
    if (!isChangingConfigurations())
      mDisplayManager.removeListener(DisplayType.Device, this);
  }

  @Override
  public void onBackPressed()
  {
    if (mMapTouchesLocked)
    {
      unlockMapTouches();
      return;
    }
    if (closeMixedMapPreview()) return;
    final RoutingController routingController = RoutingController.get();
    if (!closeBottomSheet(MAIN_MENU_ID) && !closeBottomSheet(LAYERS_MENU_ID) && !collapseNavMenu() && !closePlacePage()
        && !closeSearchToolbar(true, true) && !closeSidePanel() && !closePositionChooser()
        && !exitRoutePreviewIfPreviewing()
        && !routingController.resetToPlanningStateIfNavigating() && !routingController.cancel())
    {
      try
      {
        super.onBackPressed();
      }
      catch (IllegalStateException e)
      {
        // Sometimes this can be called after onSaveState() for unknown reason.
      }
    }
  }

  private boolean exitRoutePreviewIfPreviewing()
  {
    if (!RoutingController.get().isPreviewingTurn())
      return false;

    exitRoutePreview();
    return true;
  }

  private boolean interceptBackPress()
  {
    final FragmentManager manager = getSupportFragmentManager();
    for (String tag : DOCKED_FRAGMENTS)
    {
      final Fragment fragment = manager.findFragmentByTag(tag);
      if (fragment != null && fragment.isResumed() && fragment instanceof OnBackPressListener)
        return ((OnBackPressListener) fragment).onBackPressed();
    }

    return false;
  }

  private void removeFragmentImmediate(Fragment fragment)
  {
    FragmentManager fm = getSupportFragmentManager();
    if (fm.isDestroyed())
      return;

    fm.beginTransaction().remove(fragment).commitAllowingStateLoss();
    fm.executePendingTransactions();
  }

  private boolean removeCurrentFragment(boolean animate)
  {
    for (String tag : DOCKED_FRAGMENTS)
      if (removeFragment(tag, animate))
        return true;

    return false;
  }

  private boolean removeFragment(String className, boolean animate)
  {
    if (animate && mPanelAnimator == null)
      animate = false;

    final Fragment fragment = getSupportFragmentManager().findFragmentByTag(className);
    if (fragment == null)
      return false;

    if (animate)
      mPanelAnimator.hide(() -> removeFragmentImmediate(fragment));
    else
      removeFragmentImmediate(fragment);

    return true;
  }

  @Override
  public void onPlacePageActivated(@NonNull PlacePageData data)
  {
    // This will open the place page
    mPlacePageViewModel.setMapObject((MapObject) data);
  }

  @Override
  public void onPlacePageDeactivated()
  {
    closePlacePage();
  }

  @Override
  public void onSwitchFullScreenMode()
  {
    if ((mPanelAnimator != null && mPanelAnimator.isVisible()) || UiUtils.isVisible(mSearchController.getToolbar()))
      return;

    if (isFullscreen())
    {
      // Always allow exiting fullscreen.
      setFullscreen(false);
    }
    else
    {
      // Only enter fullscreen if the setting is enabled.
      if (!PreferenceManager.getDefaultSharedPreferences(this).getBoolean(getString(R.string.pref_long_tap_fullscreen), false))
      {
        Toast.makeText(this, R.string.long_tap_disabled_toast, Toast.LENGTH_LONG).show();
        return;
      }
      setFullscreen(true);
      closePlacePage();
    }
  }

  private void setFullscreen(boolean isFullscreen)
  {
    if (RoutingController.get().isNavigating() || RoutingController.get().isBuilding()
        || RoutingController.get().isPlanning())
      return;

    mMapButtonsViewModel.setButtonsHidden(isFullscreen);
    UiUtils.setFullscreen(this, isFullscreen);
  }

  private boolean isFullscreen()
  {
    // Buttons are hidden in position chooser mode but we are not in fullscreen
    return Boolean.TRUE.equals(mMapButtonsViewModel.getButtonsHidden().getValue())
 && ChoosePositionMode.get() == ChoosePositionMode.None && !mQrCenterSelection;
  }

  @Override
  public boolean dispatchGenericMotionEvent(MotionEvent event)
  {
    if (mDisplayManager.isDeviceDisplayUsed())
      mMapController.getView().dispatchWindowMotionEvent(event);

    if (event.getActionMasked() == MotionEvent.ACTION_SCROLL)
    {
      int exponent = event.getAxisValue(MotionEvent.AXIS_VSCROLL) < 0 ? -1 : 1;
      Map.onScale(Math.pow(1.7f, exponent), event.getX(), event.getY(), true);
      return true;
    }
    return super.dispatchGenericMotionEvent(event);
  }

  public void customOnNavigateUp()
  {
    if (removeCurrentFragment(true))
    {
      refreshSearchToolbar();
    }
  }

  void updateCompassOffset(int offsetY)
  {
    updateCompassOffset(offsetY, -1);
  }

  void updateCompassOffset(int offsetY, int offsetX)
  {
    mMapController.updateCompassOffset(offsetX, offsetY);

    final double north = MwmApplication.from(this).getSensorHelper().getSavedNorth();
    if (!Double.isNaN(north))
      Map.onCompassUpdated(north, true);
  }

  public void onMapBottomButtonsHeightChange(float height)
  {
    updateBottomWidgetsOffset();
  }

  public void updateBottomWidgetsOffset()
  {
    updateBottomWidgetsOffset(-1);
  }

  public void updateBottomWidgetsOffset(int offsetX)
  {
    int offsetY = mNavBarHeight;
    final Float bottomButtonHeight = mMapButtonsViewModel.getBottomButtonsHeight().getValue();
    if (bottomButtonHeight != null)
      offsetY = Math.max(offsetY, bottomButtonHeight.intValue() + mNavBarHeight);
    if (mMainMenu != null)
      offsetY = Math.max(offsetY, mMainMenu.getMenuHeight());

    final View navBottomSheetLineFrame = findViewById(R.id.line_frame);
    final View navBottomSheetNavBar = findViewById(R.id.nav_bottom_sheet_nav_bar);
    if (navBottomSheetLineFrame != null)
      offsetY = Math.max(offsetY, navBottomSheetLineFrame.getHeight() + navBottomSheetNavBar.getHeight());

    if (mDisplayManager.isDeviceDisplayUsed())
    {
      mMapController.updateBottomWidgetsOffset(offsetX, offsetY);
      mMapController.updateMyPositionRoutingOffset(offsetY);
    }
  }

  @Override
  public void updateMenu()
  {
    final RoutingController controller = RoutingController.get();

    if (controller.isNavigating())
    {
      mNavigationController.show(true);
      closeSearchToolbar(false, false);
      mMainMenu.setState(MainMenu.State.NAVIGATION, isFullscreen());
      return;
    }

    if (controller.isMixedJourney() && controller.isPlanning())
    {
      mMainMenu.setState(MainMenu.State.ROUTE_PREPARE, isFullscreen());
      return;
    }

    if (controller.isBuilt())
    {
      showMainMenu(true);
      return;
    }

    if (controller.isPlanning() || controller.isBuilding() || controller.isErrorEncountered())
    {
      if (showAddStartOrFinishFrame(controller, true))
        return;

      if (controller.isPlanning())
      {
        mMainMenu.setState(MainMenu.State.ROUTE_PREPARE, isFullscreen());
        return;
      }
    }

    mMainMenu.setState(MainMenu.State.MENU, isFullscreen());
  }

  private boolean showAddStartOrFinishFrame(@NonNull RoutingController controller, boolean showFrame)
  {
    if (controller.isMixedJourney()) return false;
    // S - start, F - finish, L - my position
    // -S-F-L -> Start
    // -S-F+L -> Finish
    // -S+F-L -> Start
    // -S+F+L -> Start + Use
    // +S-F-L -> Finish
    // +S-F+L -> Finish
    // +S+F-L -> Hide
    // +S+F+L -> Hide

    MapObject myPosition = MwmApplication.from(this).getLocationHelper().getMyPosition();

    if (myPosition != null && controller.getEndPoint() == null)
    {
      showAddFinishFrame();
      if (showFrame)
        showMainMenu(true);
      return true;
    }
    if (controller.getStartPoint() == null)
    {
      showAddStartFrame();
      if (showFrame)
        showMainMenu(true);
      return true;
    }
    if (controller.getEndPoint() == null)
    {
      showAddFinishFrame();
      if (showFrame)
        showMainMenu(true);
      return true;
    }

    return false;
  }

  private void showAddStartFrame()
  {
    if (!mIsTabletLayout)
    {
      mRoutingPlanInplaceController.showAddStartFrame();
      return;
    }

    RoutingPlanFragment fragment = (RoutingPlanFragment) getFragment(RoutingPlanFragment.class);
    if (fragment != null)
      fragment.showAddStartFrame();
  }

  private void showAddFinishFrame()
  {
    if (!mIsTabletLayout)
    {
      mRoutingPlanInplaceController.showAddFinishFrame();
      return;
    }

    RoutingPlanFragment fragment = (RoutingPlanFragment) getFragment(RoutingPlanFragment.class);
    if (fragment != null)
      fragment.showAddFinishFrame();
  }

  private void showMainMenu(boolean show)
  {
    mMainMenu.show(show);
  }

  @Override
  public void onRoutingPlanStartAnimate(boolean show)
  {
    // TODO This code section may be called when insets are not yet initialized
    // This is only a workaround to prevent crashes but a proper fix should be implemented
    if (mCurrentWindowInsets == null)
    {
      return;
    }
    int offsetY = mCurrentWindowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top;
    int offsetX = mCurrentWindowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).right;
    if (show && mRoutingPlanInplaceController != null)
    {
      final int height = mRoutingPlanInplaceController.calcHeight();
      if (height != 0)
        offsetY = height;
    }
    final int orientation = getResources().getConfiguration().orientation;
    final boolean isTrackRecordingEnabled = TrackRecorder.nativeIsTrackRecordingEnabled();
    if (isTrackRecordingEnabled && (orientation != Configuration.ORIENTATION_LANDSCAPE))
      offsetY += dimen(this, R.dimen.map_button_size);
    if (orientation == Configuration.ORIENTATION_LANDSCAPE)
    {
      if (show)
      {
        final boolean isSmallScreen = UiUtils.getDisplayTotalHeight(this) < dimen(this, R.dimen.dp_400);
        if (!isSmallScreen || TrackRecorder.nativeIsTrackRecordingEnabled())
          offsetX += dimen(this, R.dimen.map_button_size);
      }
      else if (isTrackRecordingEnabled)
        offsetY += dimen(this, R.dimen.map_button_size);
    }
    updateCompassOffset(offsetY, offsetX);
  }

  @Override
  public void showRoutePlan(boolean show, @Nullable Runnable completionListener)
  {
    if (!show)
    {
      closeMixedMapPreview();
      if (!RoutingController.get().isPlanning()) mMixedDraft.clear();
    }
    refreshCrosshair();
    if (show)
    {
      if (mIsTabletLayout)
      {
        replaceFragment(RoutingPlanFragment.class, null, completionListener);
        if (mRestoreRoutingPlanFragmentNeeded && mSavedForTabletState != null)
        {
          RoutingPlanFragment fragment = (RoutingPlanFragment) getFragment(RoutingPlanFragment.class);
          if (fragment != null)
            fragment.restoreRoutingPanelState(mSavedForTabletState);
        }
        showAddStartOrFinishFrame(RoutingController.get(), false);
      }
      else
      {
        mRoutingPlanInplaceController.show(true);
        if (completionListener != null)
          completionListener.run();
      }
    }
    else
    {
      if (mIsTabletLayout && mCurrentWindowInsets != null)
        updateCompassOffset(mCurrentWindowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top);
      else if (!mIsTabletLayout)
        mRoutingPlanInplaceController.show(false);

      closeAllFloatingPanelsTablet();

      if (completionListener != null)
        completionListener.run();
    }
  }

  @Override
  public void showNavigation(boolean show)
  {
    // TODO:
    // mPlacePage.refreshViews();
    mNavigationController.show(show);
    if (mOnmapDownloader != null)
      mOnmapDownloader.updateState(false);
  }

  @Override
  public void onRouterTypeChanged()
  {
    refreshCrosshair();
  }

  @Override
  public void updateBuildProgress(int progress, Router router)
  {
    refreshCrosshair();
    if (mIsTabletLayout)
    {
      RoutingPlanFragment fragment = (RoutingPlanFragment) getFragment(RoutingPlanFragment.class);
      if (fragment != null)
        fragment.updateBuildProgress(progress, router);
    }
    else
    {
      mRoutingPlanInplaceController.updateBuildProgress(progress, router);
    }
  }

  @Override
  public void onTurnPreviewChanged(boolean isPreviewing, int segmentIndex)
  {
    refreshCrosshair();
    mRoutePreviewController.onTurnPreviewChanged(isPreviewing, segmentIndex);

    if (mIsTabletLayout)
    {
      RoutingPlanFragment fragment = (RoutingPlanFragment) getFragment(RoutingPlanFragment.class);
      if (fragment != null)
        fragment.onTurnPreviewChanged(isPreviewing, getPreviewedTurnInstruction());
    }
    else if (mRoutingPlanInplaceController != null)
    {
      mRoutingPlanInplaceController.onTurnPreviewChanged(isPreviewing);
      if (mRoutePreviewPanelController != null)
        mRoutePreviewPanelController.onTurnPreviewChanged(isPreviewing, getPreviewedTurnInstruction());
    }
  }

  @Override
  public void refreshNavigationController()
  {
    if (mNavigationController != null)
      mNavigationController.refresh(getApplicationContext());
  }

  @Override
  public void onStartRouteBuilding()
  {
    if (mRoutingPlanInplaceController == null)
      return;

    mRoutingPlanInplaceController.hideRoutingOptionsView();
  }

  @Override
  public void onNavigationCancelled()
  {
    closeFloatingToolbarsAndPanels(true);
    ThemeSwitcher.INSTANCE.restart(mMapController.isRenderingActive());
    if (mRoutingPlanInplaceController == null)
      return;

    mRoutingPlanInplaceController.hideRoutingOptionsView();
    NavigationService.stopService(this);
    mMapButtonsViewModel.setSearchOption(null);
    mMapButtonsViewModel.setLayoutMode(MapButtonsController.LayoutMode.regular);
    refreshLightStatusBar();
  }

  @Override
  public void onNavigationStarted()
  {
    closeFloatingToolbarsAndPanels(true);
    ThemeSwitcher.INSTANCE.restart(mMapController.isRenderingActive());
    mMapButtonsViewModel.setLayoutMode(MapButtonsController.LayoutMode.navigation);
    refreshLightStatusBar();

    // Don't start the background navigation service without fine location.
    if (!LocationUtils.checkFineLocationPermission(this))
    {
      Logger.w(LOCATION_TAG, "Permission ACCESS_FINE_LOCATION is not granted, skipping NavigationService");
      return;
    }

    requestPostNotificationsPermission();
    NavigationService.startForegroundService(this);
  }

  @Override
  public void onPlanningCancelled()
  {
    closeFloatingToolbarsAndPanels(true);
    mMapButtonsViewModel.setLayoutMode(MapButtonsController.LayoutMode.regular);
    refreshLightStatusBar();
  }

  @Override
  public void onPlanningStarted()
  {
    closeFloatingToolbarsAndPanels(true);
    mMapButtonsViewModel.setLayoutMode(MapButtonsController.LayoutMode.planning);
    refreshLightStatusBar();
  }

  @Override
  public void onResetToPlanningState()
  {
    closeFloatingToolbarsAndPanels(true);
    ThemeSwitcher.INSTANCE.restart(mMapController.isRenderingActive());
    NavigationService.stopService(this);
    mMapButtonsViewModel.setSearchOption(null);
    mMapButtonsViewModel.setLayoutMode(MapButtonsController.LayoutMode.planning);
    refreshLightStatusBar();
  }

  @Override
  public void onAddedStop()
  {
    closePlacePage();
  }

  @Override
  public void onRemovedStop()
  {
    closePlacePage();
  }

  @Override
  public void onBuiltRoute()
  {
    if (!RoutingController.get().isPlanning())
      return;

    closeSearchToolbar(true, true);
  }

  @Override
  public void onDrivingOptionsWarning()
  {
    if (mRoutingPlanInplaceController == null)
      return;

    mRoutingPlanInplaceController.showRoutingOptionsView();
  }

  @Override
  public void onCommonBuildError(int lastResultCode, @NonNull String[] lastMissingMaps)
  {
    RoutingErrorDialogFragment fragment = RoutingErrorDialogFragment.create(
        getSupportFragmentManager().getFragmentFactory(), getApplicationContext(), lastResultCode, lastMissingMaps);
    fragment.show(getSupportFragmentManager(), RoutingErrorDialogFragment.class.getSimpleName());
  }

  @Override
  public void onDrivingOptionsBuildError()
  {
    dismissAlertDialog();
    mAlertDialog =
        new PaletteAlertDialogBuilder(this)
            .setTitle(R.string.unable_to_calc_alert_title)
            .setMessage(R.string.unable_to_calc_alert_subtitle)
            .setPositiveButton(R.string.settings,
                               (dialog, which) -> RoutingOptionsActivity.start(this, startRoutingOptionsForResult))
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener(dialog -> mAlertDialog = null)
            .show();
  }

  private boolean showRoutingDisclaimer()
  {
    if (Config.isRoutingDisclaimerAccepted())
      return true;

    final StringBuilder builder = new StringBuilder();
    for (int resId :
         new int[] {R.string.dialog_routing_disclaimer_priority, R.string.dialog_routing_disclaimer_precision,
                    R.string.dialog_routing_disclaimer_recommendations, R.string.dialog_routing_disclaimer_borders,
                    R.string.dialog_routing_disclaimer_beware})
      builder.append(getString(resId)).append("\n\n");

    dismissAlertDialog();
    mAlertDialog = new PaletteAlertDialogBuilder(this)
                       .setTitle(R.string.dialog_routing_disclaimer_title)
                       .setMessage(builder.toString())
                       .setCancelable(false)
                       .setNegativeButton(R.string.decline, null)
                       .setPositiveButton(R.string.accept,
                                          (dlg, which) -> {
                                            Config.acceptRoutingDisclaimer();
                                            onRoutingStart();
                                          })
                       .setOnDismissListener(dialog -> mAlertDialog = null)
                       .show();

    return false;
  }

  private boolean showStartPointNotice()
  {
    final RoutingController controller = RoutingController.get();

    if (showAddStartOrFinishFrame(controller, true))
      return false;

    // Starting and ending points must be non-null, see {@link #showAddStartOrFinishFrame() }.
    final MapObject startPoint = Objects.requireNonNull(controller.getStartPoint());
    if (startPoint.isMyPosition())
      return true;

    final MapObject endPoint = Objects.requireNonNull(controller.getEndPoint());
    final MaterialAlertDialogBuilder builder = new PaletteAlertDialogBuilder(this)
        .setTitle(R.string.p2p_only_from_current)
        .setMessage(R.string.p2p_reroute_from_current)
        .setCancelable(false)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.ok, endPoint.isMyPosition() ?
            (dialog, which) -> controller.swapPoints() :
            (dialog, which) -> {
              // The current location may change while this dialog is still shown on the screen.
              final MapObject myPosition = MwmApplication.from(this).getLocationHelper().getMyPosition();
              controller.setStartPoint(myPosition);
            }
        )
        .setOnDismissListener(dialog -> mAlertDialog = null);
    dismissAlertDialog();
    mAlertDialog = builder.show();
    return false;
  }

  @Override
  public void onMyPositionModeChanged(int newMode)
  {
    Logger.d(LOCATION_TAG, "newMode = " + LocationState.nameOf(newMode));
    mMapButtonsViewModel.setMyPositionMode(newMode);
    RoutingController controller = RoutingController.get();
    if (controller.isPlanning() || controller.isBuilding() || controller.isErrorEncountered())
      showAddStartOrFinishFrame(controller, true);

    final LocationHelper locationHelper = MwmApplication.from(this).getLocationHelper();

    // Check if location was disabled by the user.
    if (LocationState.getMode() == LocationState.NOT_FOLLOW_NO_POSITION)
    {
      Logger.i(LOCATION_TAG, "Location updates are stopped by the user manually.");
      if (locationHelper.isActive())
        locationHelper.stop();
      return;
    }

    // GPS-only modes require precise permission; approximate permission alone
    // cannot satisfy a GPS provider request on Android.
    if (!ExploreNetworkPolicy.allowsCombinedLocation() && LocationUtils.checkLocationPermission(this) &&
        !LocationUtils.checkFineLocationPermission(this))
    {
      LocationState.nativeOnLocationError(LocationState.ERROR_DENIED);
      dismissLocationErrorDialog();
      mLocationPermissionRequest.launch(new String[] {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION});
      return;
    }

    // Check for any location permissions.
    if (!LocationUtils.checkLocationPermission(this))
    {
      Logger.w(LOCATION_TAG, "Permissions ACCESS_COARSE_LOCATION and ACCESS_FINE_LOCATION are not granted");
      // Calls onMyPositionModeChanged(NOT_FOLLOW_NO_POSITION).
      LocationState.nativeOnLocationError(LocationState.ERROR_DENIED);

      Logger.i(LOCATION_TAG, "Requesting ACCESS_FINE_LOCATION + ACCESS_FINE_LOCATION permissions");
      dismissLocationErrorDialog();
      mLocationPermissionRequest.launch(new String[] {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION});
      return;
    }

    locationHelper.restartWithNewMode();

    if ((newMode == FOLLOW || newMode == FOLLOW_AND_ROTATE) && !LocationUtils.checkFineLocationPermission(this))
    {
      // Try to optimistically request FINE permission for FOLLOW and FOLLOW_AND_ROTATE modes.
      Logger.i(LOCATION_TAG, "Requesting ACCESS_FINE_LOCATION permission for " + LocationState.nameOf(newMode));
      dismissLocationErrorDialog();
      mLocationPermissionRequest.launch(new String[] {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION});
    }
  }

  /**
   * Dismiss the active modal dialog from the screen, if any.
   */
  private void dismissAlertDialog()
  {
    if (mAlertDialog != null && mAlertDialog.isShowing())
      mAlertDialog.dismiss();
    mAlertDialog = null;
  }

  /**
   * Dismiss location error dialog from the screen, if any.
   */
  private void dismissLocationErrorDialog()
  {
    if (mLocationErrorDialog != null && mLocationErrorDialog.isShowing())
      mLocationErrorDialog.dismiss();
    mLocationErrorDialog = null;
  }

  /**
   * Called when location is updated.
   * @param location new location
   */
  @Override
  @UiThread
  public void onLocationUpdated(@NonNull Location location)
  {
    dismissLocationErrorDialog();

    final RoutingController routing = RoutingController.get();
    if (routing.isMixedJourney() && routing.consumeMixedRoadStop())
    {
      if (ContextCompat.checkSelfPermission(this, ACCESS_COARSE_LOCATION) == PERMISSION_GRANTED ||
          ContextCompat.checkSelfPermission(this, ACCESS_FINE_LOCATION) == PERMISSION_GRANTED)
      {
        try
        {
          MwmApplication.from(this).getLocationHelper().restartWithNewMode();
        }
        catch (SecurityException e)
        {
          // Permission can be revoked between checking and restarting the provider.
          Logger.w(LOCATION_TAG, "Location permission revoked during mixed leg transition");
        }
      }
      return;
    }
    if (!routing.isNavigating())
      return;

    RoutingInfo info = Framework.nativeGetRouteFollowingInfo();
    routing.updateCachedRoutingInfo(info);
    mNavigationController.update(info);
  }

  @Override
  @UiThread
  public void onLocationUpdateTimeout()
  {
    requestBatterySaverPermission();
  }

  /**
   * Called when compass data is updated.
   * @param north offset from the north
   */
  @Override
  @UiThread
  public void onCompassUpdated(double north)
  {
    Map.onCompassUpdated(north, false);
    mNavigationController.updateNorth();
  }

  @Override
  @UiThread
  public void onCompassCalibrationRecommended()
  {
    Toast.makeText(this, getString(R.string.compass_calibration_recommended), Toast.LENGTH_LONG).show();
  }

  @Override
  @UiThread
  public void onCompassCalibrationRequired()
  {
    Toast.makeText(this, getString(R.string.compass_calibration_required), Toast.LENGTH_LONG).show();
  }

  /**
   * Request POST_NOTIFICATIONS permission.
   */
  public void requestPostNotificationsPermission()
  {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        || ActivityCompat.checkSelfPermission(this, POST_NOTIFICATIONS) == PERMISSION_GRANTED)
    {
      Logger.i(TAG, "Permissions POST_NOTIFICATIONS is granted");
      return;
    }

    Logger.i(TAG, "Requesting POST_NOTIFICATIONS permission");
    mPostNotificationPermissionRequest.launch(POST_NOTIFICATIONS);
  }

  /**
   * Called on the result of the system location dialog.
   * @param permissions permissions granted or refused.
   */
  @UiThread
  private void onLocationPermissionsResult(java.util.Map<String, Boolean> permissions)
  {
    // Print permissions that have been granted or refused.
    for (java.util.Map.Entry<String, Boolean> entry : permissions.entrySet())
    {
      final String permission = entry.getKey().substring(entry.getKey().lastIndexOf('.') + 1);
      if (entry.getValue())
        Logger.i(LOCATION_TAG, "Permission " + permission + " has been granted");
      else
        Logger.w(LOCATION_TAG, "Permission " + permission + " has been refused");
    }

    boolean requestedForRecording = mLocationPermissionRequestedForRecording;
    mLocationPermissionRequestedForRecording = false;
    if (LocationUtils.checkLocationPermission(this))
    {
      final boolean hasFineLocationPermission = LocationUtils.checkFineLocationPermission(this);

      if (hasFineLocationPermission || ExploreNetworkPolicy.allowsCombinedLocation())
        LocationState.nativeStartPendingPositionMode();

      if (requestedForRecording && hasFineLocationPermission)
        startTrackRecording();

      if (hasFineLocationPermission)
      {
        Logger.i(LOCATION_TAG, "ACCESS_FINE_LOCATION permission granted");
      }
      else
      {
        Logger.w(LOCATION_TAG, "Only ACCESS_COARSE_LOCATION permission granted");
        if (mLocationErrorDialog != null && mLocationErrorDialog.isShowing())
        {
          Logger.w(LOCATION_TAG, "Don't show 'Precise Location denied' dialog because another dialog is in progress");
          return;
        }
        if (!mPreciseLocationDialogShown)
        {
          mPreciseLocationDialogShown = true;
          final MaterialAlertDialogBuilder builder =
              new PaletteAlertDialogBuilder(this)
                  .setTitle("⚠ " + getString(R.string.limited_accuracy))
                  .setMessage(R.string.precise_location_is_disabled_long_text)
                  .setNegativeButton(R.string.close, (dialog, which) -> dialog.dismiss())
                  .setCancelable(true)
                  .setOnDismissListener(dialog -> mLocationErrorDialog = null);
          final Intent intent = Utils.makeSystemLocationSettingIntent(this);
          if (intent != null)
          {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY);
            intent.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            builder.setPositiveButton(R.string.location_settings, (dialog, which) -> startActivity(intent));
          }
          mLocationErrorDialog = builder.show();
        }
        else
        {
          Toast.makeText(this, R.string.precise_location_is_disabled_long_text, Toast.LENGTH_LONG).show();
        }
      }
      return;
    }

    Logger.w(LOCATION_TAG, "Permissions ACCESS_COARSE_LOCATION and ACCESS_FINE_LOCATION have been refused");
    // Calls onMyPositionModeChanged(NOT_FOLLOW_NO_POSITION).
    LocationState.nativeOnLocationError(LocationState.ERROR_DENIED);

    if (mLocationErrorDialog != null && mLocationErrorDialog.isShowing())
    {
      Logger.w(LOCATION_TAG, "Don't show 'location denied' error dialog because another dialog is in progress");
      return;
    }

    mLocationErrorDialog = new PaletteAlertDialogBuilder(this)
                               .setTitle(R.string.enable_location_services)
                               .setMessage(R.string.location_is_disabled_long_text)
                               .setOnDismissListener(dialog -> mLocationErrorDialog = null)
                               .setNegativeButton(R.string.close, null)
                               .show();
  }

  /**
   * Called on the result of the POST_NOTIFICATIONS request.
   * @param granted true if permission has been granted.
   */
  @UiThread
  private void onPostNotificationPermissionResult(boolean granted)
  {
    if (granted)
      Logger.i(TAG, "Permission POST_NOTIFICATIONS has been granted");
    else
      Logger.w(TAG, "Permission POST_NOTIFICATIONS has been refused");
  }

  @UiThread
  private void onPowerSaveResult(@NonNull ActivityResult result)
  {
    if (!PowerManagment.isSystemPowerSaveMode(this))
      Logger.i(POWER_MANAGEMENT_TAG, "Power Save mode has been disabled on the device");
    else
      Logger.w(POWER_MANAGEMENT_TAG, "Power Save mode wasn't disabled on the device");
  }

  /**
   * Called by GoogleFusedLocationProvider to request to GPS and/or Wi-Fi.
   * @param pendingIntent an intent to launch.
   */
  @Override
  @UiThread
  public void onLocationResolutionRequired(@NonNull PendingIntent pendingIntent)
  {
    Logger.d(LOCATION_TAG);

    // Cancel our dialog in favor of system dialog.
    dismissLocationErrorDialog();

    // Launch system permission resolution dialog.
    Logger.i(LOCATION_TAG, "Starting location resolution dialog");
    IntentSenderRequest intentSenderRequest = new IntentSenderRequest.Builder(pendingIntent.getIntentSender()).build();
    mLocationResolutionRequest.launch(intentSenderRequest);
  }

  /**
   * Triggered by onLocationResolutionRequired().
   * @param result invocation result.
   */
  @UiThread
  private void onLocationResolutionResult(@NonNull ActivityResult result)
  {
    final int resultCode = result.getResultCode();
    Logger.d(LOCATION_TAG, "resultCode = " + resultCode);

    if (resultCode != Activity.RESULT_OK)
    {
      Logger.w(LOCATION_TAG, "Location resolution has been refused");
      // Calls onMyPositionModeChanged(NOT_FOLLOW_NO_POSITION).
      LocationState.nativeOnLocationError(LocationState.ERROR_GPS_OFF);
      return;
    }

    Logger.i(LOCATION_TAG, "Location resolution has been granted, restarting location");

    // Calls onMyPositionModeChanged(PENDING_POSITION).
    LocationState.nativeStartPendingPositionMode();
  }

  /**
   * Called by AndroidNativeLocationProvider when no suitable location methods are available.
   */
  @Override
  @UiThread
  public void onLocationDisabled()
  {
    Logger.d(LOCATION_TAG, "settings = " + LocationUtils.areLocationServicesTurnedOn(this));

    // Calls onMyPositionModeChanged(NOT_FOLLOW_NO_POSITION).
    LocationState.nativeOnLocationError(LocationState.ERROR_GPS_OFF);

    if (mLocationErrorDialog != null && mLocationErrorDialog.isShowing())
    {
      Logger.d(LOCATION_TAG, "Don't show 'location disabled' error dialog because another dialog is in progress");
      return;
    }

    final MaterialAlertDialogBuilder builder = new PaletteAlertDialogBuilder(this)
                                                   .setTitle(R.string.enable_location_services)
                                                   .setMessage(R.string.location_is_disabled_long_text)
                                                   .setOnDismissListener(dialog -> mLocationErrorDialog = null)
                                                   .setNegativeButton(R.string.close, null);
    final Intent intent = Utils.makeSystemLocationSettingIntent(this);
    if (intent != null)
    {
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      intent.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY);
      intent.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
      builder.setPositiveButton(R.string.location_settings, (dialog, which) -> startActivity(intent));
    }
    mLocationErrorDialog = builder.show();
  }

  @Override
  public void onUseMyPositionAsStart()
  {
    RoutingController.get().setStartPoint(MwmApplication.from(this).getLocationHelper().getMyPosition());
  }

  @Override
  public void onSearchRoutePoint(@NonNull RouteMarkType pointType)
  {
    RoutingController.get().waitForPoiPick(pointType);
    closeSearchToolbar(true, true);
    showSearch("");
  }

  @Override
  public void onRoutingStart()
  {
    if (RoutingController.get().isMixedJourney())
    {
      showMixedJourneyControls();
      return;
    }
    if (closeMixedMapPreview())
    {
      Toast.makeText(this, R.string.es_mixed_map_planning_only, Toast.LENGTH_LONG).show();
      return;
    }
    if (!showStartPointNotice())
    {
      UiUtils.setFullscreen(this, false);
      return;
    }

    if (!showRoutingDisclaimer())
      return;

    closeFloatingPanels();
    setFullscreen(false);

    RoutingController.get().start();
  }

  @Override
  public void onManageRouteOpen()
  {
    if (RoutingController.get().isMixedJourney()) return;
    closeMixedMapPreview();
    // Create and show 'Manage Route' Bottom Sheet panel.
    mManageRouteBottomSheet = new ManageRouteBottomSheet();
    mManageRouteBottomSheet.show(getSupportFragmentManager(), "ManageRouteBottomSheet");
  }

  @Override
  public void onDirectionsPreviewOpen() {
    if (RoutingController.get().isMixedJourney()) return;
    closeMixedMapPreview();
    mDirectionsPreviewBottomSheet = new DirectionsPreviewBottomSheet();
    mDirectionsPreviewBottomSheet.show(getSupportFragmentManager(), "DirectionsPreviewBottomSheet");
  }

  private boolean requestBatterySaverPermission()
  {
    if (!PowerManagment.isSystemPowerSaveMode(this))
    {
      Logger.i(POWER_MANAGEMENT_TAG, "Power Save mode is disabled on the device");
      return true;
    }
    Logger.w(POWER_MANAGEMENT_TAG, "Power Save mode is enabled on the device");

    if (mPowerSaveDisclaimerShown)
    {
      Logger.i(POWER_MANAGEMENT_TAG, "The Power Save disclaimer has been already shown in this session");
      return true;
    }

    // TODO (rtsisyk): re-enable this new dialog for all cases after testing on the track recorder.
    if (!TrackRecorder.nativeIsTrackRecordingEnabled())
      return true;

    final Intent intent = PowerManagment.makeSystemPowerSaveSettingIntent(this);
    if (intent == null)
    {
      Logger.w(POWER_MANAGEMENT_TAG, "No known way to launch the system Power Save settings");
      return true;
    }

    dismissAlertDialog();
    final MaterialAlertDialogBuilder builder =
        new PaletteAlertDialogBuilder(this)
            .setTitle(R.string.current_location_unknown_error_title)
            .setCancelable(true)
            .setMessage(R.string.power_save_dialog_summary)
            .setNegativeButton(R.string.not_now,
                               (dialog, which) -> {
                                 Logger.d(POWER_MANAGEMENT_TAG, "The Power Save disclaimer was ignored");
                                 mPowerSaveDisclaimerShown = true;
                               })
            .setOnDismissListener(dialog -> mAlertDialog = null)
            .setPositiveButton(R.string.settings, (dlg, which) -> {
              Logger.d(POWER_MANAGEMENT_TAG, "Launching the system Power Save settings");
              mPowerSaveDisclaimerShown = true;
              mPowerSaveSettings.launch(intent);
            });
    Logger.d(POWER_MANAGEMENT_TAG, "Displaying the Power Save disclaimer");
    mAlertDialog = builder.show();
    return false;
  }

  @Override
  public void onBookmarksFileUnsupported(@NonNull Uri uri)
  {
    dismissAlertDialog();
    mAlertDialog =
        new PaletteAlertDialogBuilder(this)
            .setTitle(R.string.load_kmz_title)
            .setMessage(getString(R.string.unknown_file_type, uri))
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.report_a_bug,
                               (dialog, which)
                                   -> Utils.sendBugReport(mShareLauncher, this, getString(R.string.load_kmz_title),
                                                          getString(R.string.unknown_file_type, uri)))
            .setOnDismissListener(dialog -> mAlertDialog = null)
            .show();
  }

  @Override
  public void onBookmarksFileDownloadFailed(@NonNull Uri uri, @NonNull String error)
  {
    dismissAlertDialog();
    mAlertDialog =
        new PaletteAlertDialogBuilder(this)
            .setTitle(R.string.load_kmz_title)
            .setMessage(getString(R.string.failed_to_open_file, uri, error))
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.report_a_bug,
                               (dialog, which)
                                   -> Utils.sendBugReport(mShareLauncher, this, getString(R.string.load_kmz_title),
                                                          getString(R.string.failed_to_open_file, uri, error)))
            .setOnDismissListener(dialog -> mAlertDialog = null)
            .show();
  }

  @Override
  public void onBookmarksFileImportSuccessful()
  {
    Utils.showSnackbar(this, findViewById(R.id.coordinator), R.string.load_kmz_successful);
  }

  @Override
  public void onBookmarksFileImportFailed()
  {
    dismissAlertDialog();
    mAlertDialog = new PaletteAlertDialogBuilder(this)
                       .setTitle(R.string.load_kmz_title)
                       .setMessage(R.string.load_kmz_failed)
                       .setPositiveButton(R.string.ok, null)
                       .setOnDismissListener(dialog -> mAlertDialog = null)
                       .show();
  }

  @Override
  public void onSearchClearClick()
  {
    closeSearchToolbar(true, true);
  }

  @Override
  public void onSearchUpClick(@Nullable String query)
  {
    closeFloatingToolbarsAndPanels(true);
    showSearch(query);
  }

  @Override
  public void onSearchQueryClick(@Nullable String query)
  {
    closeFloatingToolbarsAndPanels(true);
    showSearch(query);
  }

  /** Physical volume keys become zoom controls only in the active map window. */
  @Override
  public boolean dispatchKeyEvent(KeyEvent event)
  {
    int code = event.getKeyCode();
    if (Config.isVolumeZoomEnabled() &&
        (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) &&
        mMapController != null && mMapController.isRenderingActive() &&
        hasWindowFocus() && !(getCurrentFocus() instanceof EditText) &&
        (event.getAction() == KeyEvent.ACTION_DOWN || event.getAction() == KeyEvent.ACTION_UP))
    {
      if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled())
      {
        double factor = Config.getVolumeZoomStep() / 100.0;
        View map = mMapController.getView();
        Map.onScale(code == KeyEvent.KEYCODE_VOLUME_UP ? factor : 1.0 / factor,
                    map.getWidth() / 2.0, map.getHeight() / 2.0, true);
      }
      return true;
    }
    return super.dispatchKeyEvent(event);
  }

  @Nullable
  private View getPositionButtonForUnlock()
  {
    Fragment fragment = getSupportFragmentManager().findFragmentById(R.id.map_buttons);
    View controls = fragment == null ? null : fragment.getView();
    View position = controls == null ? null : controls.findViewById(R.id.my_position);
    return position != null && position.isShown() && position.getWidth() > 0 &&
        position.getHeight() > 0 ? position : null;
  }

  private static boolean isInsidePositionButton(@Nullable View button, MotionEvent event)
  {
    if (button == null || !button.isShown()) return false;
    Rect visible = new Rect();
    if (!button.getLocalVisibleRect(visible)) return false;
    int[] location = new int[2];
    button.getLocationOnScreen(location);
    return visible.contains((int) Math.floor(event.getRawX() - location[0]),
                            (int) Math.floor(event.getRawY() - location[1]));
  }

  private void showTouchLockHint()
  {
    long now = SystemClock.uptimeMillis();
    if (now - mLastTouchLockHint < 2000L) return;
    mLastTouchLockHint = now;
    showTouchLockMessage(R.string.es_glove_hold_unlock);
  }

  private void showTouchLockMessage(int message)
  {
    if (mTouchLockHint != null) mTouchLockHint.cancel();
    mTouchLockHint = Toast.makeText(this, message, Toast.LENGTH_SHORT);
    mTouchLockHint.show();
  }

  private void cancelUnlockHold()
  {
    mTouchLockHandler.removeCallbacks(mCompleteUnlock);
    mUnlockGesture.cancel();
    mUnlockPositionButton = null;
  }

  /** Intercept locked touch streams before map, panel and buttons see them.
   * The original long-press that engaged the lock is allowed to finish normally.
   */
  @Override
  public boolean dispatchTouchEvent(MotionEvent event)
  {
    int action = event.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN)
    {
      cancelUnlockHold();
      mConsumeLockedGesture = mMapTouchesLocked;
      if (mConsumeLockedGesture)
      {
        mUnlockPositionButton = getPositionButtonForUnlock();
        boolean inside = event.getPointerCount() == 1 &&
            isInsidePositionButton(mUnlockPositionButton, event);
        mUnlockGesture.begin(SystemClock.uptimeMillis(), inside);
        if (inside)
          mTouchLockHandler.postDelayed(mCompleteUnlock, TouchUnlockGesture.HOLD_MS);
        else
          showTouchLockHint();
      }
    }

    if (!mConsumeLockedGesture)
      return super.dispatchTouchEvent(event);

    if (mMapTouchesLocked)
    {
      if (mUnlockGesture.isHolding() &&
          (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_POINTER_DOWN ||
           action == MotionEvent.ACTION_POINTER_UP))
      {
        mUnlockGesture.update(action == MotionEvent.ACTION_MOVE && event.getPointerCount() == 1 &&
            mUnlockPositionButton == getPositionButtonForUnlock() &&
            isInsidePositionButton(mUnlockPositionButton, event));
        if (!mUnlockGesture.isHolding())
        {
          cancelUnlockHold();
          showTouchLockHint();
        }
      }
      else if (action == MotionEvent.ACTION_UP)
      {
        // The timer may have been delayed by a busy UI thread.
        if (hasWindowFocus() && mUnlockGesture.ready(SystemClock.uptimeMillis()) &&
            mUnlockPositionButton == getPositionButtonForUnlock() &&
            isInsidePositionButton(mUnlockPositionButton, event))
          unlockMapTouches();
        else
          showTouchLockHint();
      }
    }
    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
    {
      cancelUnlockHold();
      mConsumeLockedGesture = false;
    }
    return true;
  }

  @Override
  public void onWindowFocusChanged(boolean hasFocus)
  {
    super.onWindowFocusChanged(hasFocus);
    if (!hasFocus) cancelUnlockHold();
  }

  /** Lock touch input without drawing any permanent overlay. */
  public void lockMapTouches()
  {
    if (mMapTouchesLocked || getPositionButtonForUnlock() == null)
      return;
    cancelUnlockHold();
    mMapTouchesLocked = true;
    mLastTouchLockHint = -2000L;
    showTouchLockMessage(R.string.es_map_locked);
    mTouchUnlockCallback = new androidx.activity.OnBackPressedCallback(true) {
      @Override public void handleOnBackPressed() { unlockMapTouches(); }
    };
    getOnBackPressedDispatcher().addCallback(this, mTouchUnlockCallback);
  }

  private void unlockMapTouches()
  {
    unlockMapTouches(true);
  }

  private void unlockMapTouches(boolean notify)
  {
    boolean wasLocked = mMapTouchesLocked;
    cancelUnlockHold();
    mMapTouchesLocked = false;
    if (mTouchLockHint != null)
    {
      mTouchLockHint.cancel();
      mTouchLockHint = null;
    }
    if (mTouchUnlockCallback != null)
    {
      mTouchUnlockCallback.remove();
      mTouchUnlockCallback = null;
    }
    if (wasLocked && notify) showTouchLockMessage(R.string.es_map_unlocked);
    // Do not clear mConsumeLockedGesture here: consume the release as well.
  }

  @Override
  public boolean onKeyUp(int keyCode, KeyEvent event)
  {
    switch (keyCode)
    {
    case KeyEvent.KEYCODE_DPAD_DOWN: Map.zoomOut(); return true;
    case KeyEvent.KEYCODE_DPAD_UP: Map.zoomIn(); return true;
    case KeyEvent.KEYCODE_ESCAPE:
      final Intent currIntent = getIntent();
      final String backUrl = Framework.nativeGetParsedBackUrl();
      if (TextUtils.isEmpty(backUrl) || (currIntent != null && Factory.isStartedForApiResult(currIntent)))
      {
        finish();
        return true;
      }
      return super.onKeyUp(keyCode, event);
    default: return super.onKeyUp(keyCode, event);
    }
  }

  public void configureMapDataPanel()
  {
    if (mMapTouchesLocked || isFinishing())
      return;
    MapDataPanel.Field[] fields = MapDataPanel.availableFields(this);
    CharSequence[] labels = new CharSequence[fields.length];
    boolean[] selected = new boolean[fields.length];
    java.util.Set<String> values = MapDataPanel.fields(this);
    for (int i = 0; i < fields.length; i++)
    {
      labels[i] = getString(fields[i].label);
      selected[i] = values.contains(fields[i].key);
    }
    new PaletteAlertDialogBuilder(this)
        .setTitle(R.string.es_panel_fields)
        .setMultiChoiceItems(labels, selected, (dialog, which, checked) -> selected[which] = checked)
        .setPositiveButton(android.R.string.ok, (dialog, which) -> {
          java.util.Set<String> chosen = new java.util.HashSet<>();
          for (int i = 0; i < fields.length; i++)
            if (selected[i])
              chosen.add(fields[i].key);
          MapDataPanel.setVisibleFields(this, chosen);
          MapDataPanel.setEnabled(this, !chosen.isEmpty());
          Fragment fragment = getSupportFragmentManager().findFragmentById(R.id.map_buttons);
          if (fragment instanceof MapButtonsController controller)
            controller.refreshDataPanel();
        })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  public void onAddPlaceOptionSelected()
  {
    closeFloatingPanels();
    onAddPlace();
  }

  public void onDownloadMapsOptionSelected()
  {
    RoutingController.get().cancel();
    closeFloatingPanels();
    showDownloader(false);
  }

  public void onSettingsOptionSelected()
  {
    closeFloatingPanels();
    onOpenSettings();
  }

  /** Snapshot the map surface before opening the DEM manager. No network
   * access or map movement occurs here. The user reviews editable bounds. */
  private void openTerrainForMap()
  {
    if(mMapController==null || !noteMapReady() || mMapTouchesLocked) return;
    if(Framework.nativeGetDrawScale()<6)
    {
      android.widget.Toast.makeText(this,R.string.es_ui_dem_zoom_in,android.widget.Toast.LENGTH_LONG).show();
      return;
    }
    View map=mMapController.getView();
    if(map==null || map.getWidth()<2 || map.getHeight()<2) return;
    try
    {
      double width=map.getWidth()-1.0,height=map.getHeight()-1.0;
      var center=terrainScreenPoint(width/2,height/2);
      var points=new java.util.ArrayList<app.organicmaps.terrain.TerrainGeometry.Point>(25);
      for(int row=0;row<5;row++)
        for(int col=0;col<5;col++)
          points.add(terrainScreenPoint(width*col/4,height*row/4));
      var region=app.organicmaps.terrain.TerrainMapRegion.envelope(center,points);
      var intent=new Intent(this,app.organicmaps.settings.TerrainDataActivity.class);
      intent.putExtra(app.organicmaps.settings.TerrainDataFragment.EXTRA_REGION,
          new double[]{region.south(),region.west(),region.north(),region.east()});
      startActivity(intent);
    }
    catch(IllegalArgumentException e)
    {
      android.widget.Toast.makeText(this,R.string.es_ui_dem_zoom_in,android.widget.Toast.LENGTH_LONG).show();
    }
  }

  private static app.organicmaps.terrain.TerrainGeometry.Point terrainScreenPoint(double x,double y)
  {
    double[] point=Framework.nativeGetLatLonAtScreenPixel(x,y);
    if(point==null || point.length<2) throw new IllegalArgumentException("Map point unavailable");
    return new app.organicmaps.terrain.TerrainGeometry.Point(point[0],point[1]);
  }

  private void onOpenSettings()
  {
    Intent intent = new Intent(this, SettingsActivity.class);
    mSettingsLauncher.launch(intent);
  }

  private boolean startTrackRecording()
  {
    if (TrackRecorder.isActiveOrStarting()) return true;
    if (!LocationUtils.checkFineLocationPermission(this))
    {
      Logger.i(TAG, "Location permission not granted");
      // This variable is a simple hack to re initiate the flow
      // according to action of user. Calling it hack because we are avoiding
      // creation of new methods by using this variable.
      mLocationPermissionRequestedForRecording = true;
      mLocationPermissionRequest.launch(new String[] {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION});
      return false;
    }

    requestPostNotificationsPermission();

    if (mCurrentWindowInsets != null)
    {
      final int offset = mCurrentWindowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top;
      updateCompassOffset(offset + dimen(this, R.dimen.map_button_size));
    }
    try { TrackRecordingService.startForegroundService(getApplicationContext()); }
    catch (RuntimeException ex)
    {
      TrackRecordingService.stopService(getApplicationContext());
      Toast.makeText(this,R.string.es_track_start_failed,Toast.LENGTH_LONG).show();
      return false;
    }
    Toast.makeText(this, R.string.track_recording, Toast.LENGTH_SHORT).show();
    mMapButtonsViewModel.setTrackRecorderState(true);
    return true;
  }

  private void stopTrackRecording()
  {
    if (mCurrentWindowInsets != null)
    {
      int offsetY = mCurrentWindowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top;
      final int offsetX = mCurrentWindowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).right;
      if (RoutingController.get().isPlanning() && mRoutingPlanInplaceController != null)
      {
        final int height = mRoutingPlanInplaceController.calcHeight();
        if (height != 0)
          offsetY = height;
      }
      updateCompassOffset(offsetY, offsetX);
    }
    TrackRecorder.endSampling();
    TrackRecordingService.stopService(getApplicationContext());
    mMapButtonsViewModel.setTrackRecorderState(false);
  }

  private void saveAndStopTrackRecording()
  {
    if (TrackRecorder.nativeIsTrackRecordingEmpty()) return;
    TrackRecorder.pauseSampling();
    TrackRecordingService.stopService(getApplicationContext());
    if (!TrackRecorder.finishRest())
      Toast.makeText(this,R.string.es_track_rest_incomplete,Toast.LENGTH_LONG).show();
    if (!TrackRecorder.nativeSaveTrackRecordingWithName(""))
    {
      Toast.makeText(this,R.string.es_track_save_failed,Toast.LENGTH_LONG).show();
      return;
    }
    boolean cleanupFailed=TrackRecorder.nativeHasStorageError();
    TrackRecorder.nativeStopTrackRecording();
    stopTrackRecording();
    if (cleanupFailed)
      Toast.makeText(this,R.string.es_track_cleanup_failed,Toast.LENGTH_LONG).show();
  }

  private void onTrackRecordingOptionSelected()
  {
    if (TrackRecorder.isStarting()) return;
    if (TrackRecorder.nativeIsTrackRecordingEnabled())
    {
      if (TrackRecorder.isActiveOrStarting()) showTrackSaveDialog();
      else showRecoveredTrackDialog();
    }
    else if (TrackRecorder.nativeHasStorageError())
    {
      new PaletteAlertDialogBuilder(this).setTitle(R.string.es_track_storage_error)
          .setNegativeButton(android.R.string.cancel,null)
          .setPositiveButton(R.string.stop_without_saving,(d,w)->confirmDiscardTrack()).show();
    }
    else
    {
      mMapButtonsViewModel.setTrackRecorderState(false);
      showTrackRecordingSettings();
    }
  }

  private android.widget.EditText trackNumber(android.widget.LinearLayout body,int label,int value)
  {
    android.widget.TextView caption=new android.widget.TextView(this);
    caption.setText(label);
    body.addView(caption);
    android.widget.EditText number=new android.widget.EditText(this);
    number.setSingleLine(true);
    number.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
    number.setText(Integer.toString(value));
    number.setContentDescription(getString(label));
    body.addView(number);
    return number;
  }

  private void showTrackRecordingSettings()
  {
    if (TrackRecorder.nativeIsTrackRecordingEnabled() || TrackRecorder.isActiveOrStarting()) return;
    var policy=TrackRecorder.settings();
    android.widget.ScrollView scroll=new android.widget.ScrollView(this);
    android.widget.LinearLayout body=new android.widget.LinearLayout(this);
    body.setOrientation(android.widget.LinearLayout.VERTICAL);
    int pad=Math.round(16*getResources().getDisplayMetrics().density);
    body.setPadding(pad,pad,pad,pad);
    scroll.addView(body);
    android.widget.RadioGroup modes=new android.widget.RadioGroup(this);
    modes.setOrientation(android.widget.RadioGroup.VERTICAL);
    int[] labels={R.string.es_track_mode_time,R.string.es_track_mode_distance,
        R.string.es_track_mode_either,R.string.es_track_mode_both};
    int[] ids=new int[labels.length];
    for (int i=0;i<labels.length;i++)
    {
      android.widget.RadioButton button=new android.widget.RadioButton(this);
      ids[i]=View.generateViewId();
      button.setId(ids[i]);
      button.setText(labels[i]);
      modes.addView(button);
    }
    android.widget.TextView samplingTitle=new android.widget.TextView(this);
    samplingTitle.setText(R.string.es_ui_track_sampling);
    samplingTitle.setTextSize(18);
    samplingTitle.setTypeface(samplingTitle.getTypeface(),android.graphics.Typeface.BOLD);
    body.addView(samplingTitle);
    body.addView(modes);
    modes.check(ids[policy.mode.ordinal()]);
    var seconds=trackNumber(body,R.string.es_track_interval_seconds,policy.seconds);
    var meters=trackNumber(body,R.string.es_track_interval_meters,policy.meters);
    var accuracy=trackNumber(body,R.string.es_track_accuracy_limit,policy.accuracy);
    android.widget.TextView help=new android.widget.TextView(this);
    help.setText(R.string.es_track_sampling_help);
    body.addView(help);
    android.widget.Button fieldsButton=(android.widget.Button) getLayoutInflater().inflate(
        R.layout.es_instrument_button_secondary,body,false);
    body.addView(fieldsButton,new android.widget.LinearLayout.LayoutParams(
        android.view.ViewGroup.LayoutParams.MATCH_PARENT,android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
    android.widget.LinearLayout fieldPanel=new android.widget.LinearLayout(this);
    fieldPanel.setOrientation(android.widget.LinearLayout.VERTICAL);
    fieldPanel.setVisibility(View.GONE);
    body.addView(fieldPanel,new android.widget.LinearLayout.LayoutParams(
        android.view.ViewGroup.LayoutParams.MATCH_PARENT,android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
    var fields=app.organicmaps.sdk.location.TrackMeasurements.recordingFields();
    var checks=new android.widget.CheckBox[fields.length];
    int mask=app.organicmaps.sdk.util.Config.getTrackMeasurementMask();
    for (int i=0;i<fields.length;i++)
    {
      checks[i]=new android.widget.CheckBox(this);
      checks[i].setText(app.organicmaps.location.TrackMeasurementPresentation.label(fields[i]));
      checks[i].setChecked((mask&fields[i].bit)!=0);
      fieldPanel.addView(checks[i]);
    }
    android.widget.TextView fieldsHelp=new android.widget.TextView(this);
    fieldsHelp.setText(R.string.es_track_measurements_help);
    fieldPanel.addView(fieldsHelp);
    Runnable updateFields=()->{
      int count=0;
      for(var checkbox:checks) if(checkbox.isChecked()) count++;
      fieldsButton.setText(getString(R.string.es_ui_track_fields,count)+
          (fieldPanel.getVisibility()==View.VISIBLE?" ▴":" ▾"));
      androidx.core.view.ViewCompat.setStateDescription(fieldsButton,getString(
          fieldPanel.getVisibility()==View.VISIBLE?R.string.es_ui_expanded:R.string.es_ui_collapsed));
    };
    fieldsButton.setOnClickListener(v->{
      fieldPanel.setVisibility(fieldPanel.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE);
      updateFields.run();
    });
    for(var checkbox:checks) checkbox.setOnCheckedChangeListener((v,checked)->updateFields.run());
    updateFields.run();
    Runnable update=() -> {
      seconds.setEnabled(modes.getCheckedRadioButtonId()!=ids[1]);
      meters.setEnabled(modes.getCheckedRadioButtonId()!=ids[0]);
    };
    modes.setOnCheckedChangeListener((group,id)->update.run());
    update.run();
    var dialog=new PaletteAlertDialogBuilder(this).setTitle(R.string.es_track_sampling_settings)
        .setView(scroll).setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(R.string.start_track_recording,null).create();
    dialog.show();
    dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
      if (TrackRecorder.nativeIsTrackRecordingEnabled() || TrackRecorder.isActiveOrStarting()) { dialog.dismiss(); return; }
      try
      {
        int selected=0;
        for (int i=0;i<ids.length;i++) if (ids[i]==modes.getCheckedRadioButtonId()) selected=i;
        var chosen=new app.organicmaps.sdk.location.TrackSamplingPolicy(
            app.organicmaps.sdk.location.TrackSamplingPolicy.Mode.values()[selected],
            seconds.isEnabled() ? Integer.parseInt(seconds.getText().toString()) : policy.seconds,
            meters.isEnabled() ? Integer.parseInt(meters.getText().toString()) : policy.meters,
            Integer.parseInt(accuracy.getText().toString()),0);
        int selectedMask=0;
        for (int i=0;i<checks.length;i++) if (checks[i].isChecked()) selectedMask|=fields[i].bit;
        app.organicmaps.sdk.util.Config.setTrackSampling(chosen.encode());
        app.organicmaps.sdk.util.Config.setTrackMeasurementMask(selectedMask);
        dialog.dismiss();
        startTrackRecording();
      }
      catch (IllegalArgumentException ex)
      { Toast.makeText(this,R.string.es_track_sampling_invalid,Toast.LENGTH_LONG).show(); }
    });
  }

  private void discardAndStopTrackRecording()
  {
    TrackRecorder.pauseSampling();
    TrackRecordingService.stopService(getApplicationContext());
    if (!TrackRecorder.nativeDiscardTrackRecording())
    {
      Toast.makeText(this,R.string.es_track_cleanup_failed,Toast.LENGTH_LONG).show();
      return;
    }
    stopTrackRecording();
  }

  private void pauseTrackRecording()
  {
    if (!TrackRecorder.isActiveOrStarting() || TrackRecorder.isStarting()) return;
    TrackRecorder.pauseSampling();
    TrackRecordingService.stopService(getApplicationContext());
    // Keep the status control visible so the paused recording can be resumed.
    mMapButtonsViewModel.setTrackRecorderState(true);
    Toast.makeText(this,R.string.es_track_paused,Toast.LENGTH_SHORT).show();
  }

  private void startTrackRest()
  {
    if (!TrackRecorder.isActiveOrStarting() || TrackRecorder.isStarting()) return;
    boolean success=TrackRecorder.beginRest();
    TrackRecordingService.stopService(getApplicationContext());
    mMapButtonsViewModel.setTrackRecorderState(true);
    Toast.makeText(this,success?R.string.es_track_rest_active:R.string.es_track_rest_failed,
        Toast.LENGTH_LONG).show();
  }

  private void confirmDiscardTrack()
  {
    new PaletteAlertDialogBuilder(this).setTitle(R.string.stop_without_saving)
        .setMessage(R.string.es_track_discard_confirm)
        .setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(R.string.stop_without_saving,(d,w)->discardAndStopTrackRecording()).show();
  }

  private void confirmSaveTrack()
  {
    if (TrackRecorder.nativeIsTrackRecordingEmpty()) return;
    new PaletteAlertDialogBuilder(this).setTitle(R.string.save)
        .setMessage(R.string.es_track_singleton_warning)
        .setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(R.string.save,(d,w)->saveAndStopTrackRecording()).show();
  }

  private void showRecoveredTrackDialog()
  {
    if (isFinishing() || isDestroyed() || TrackRecorder.isActiveOrStarting() ||
        !TrackRecorder.nativeIsTrackRecordingEnabled()) return;
    if (mAlertDialog != null && mAlertDialog.isShowing()) return;
    showTrackActions(false);
  }

  private void showTrackSaveDialog()
  {
    if (TrackRecorder.isStarting()) return;
    if (!TrackRecorder.nativeIsTrackRecordingEnabled()) return;
    if (!TrackRecorder.isActiveOrStarting())
    {
      showRecoveredTrackDialog();
      return;
    }
    showTrackActions(true);
  }

  private void showTrackActions(boolean active)
  {
    dismissAlertDialog();
    boolean empty=TrackRecorder.nativeIsTrackRecordingEmpty();
    ArrayList<CharSequence> labels=new ArrayList<>();
    ArrayList<Runnable> actions=new ArrayList<>();
    boolean storageError=TrackRecorder.nativeHasStorageError();
    boolean resting=TrackRecorder.isResting();
    if (active || !storageError)
    {
      labels.add(getText(active ? R.string.es_track_pause :
          resting ? R.string.es_track_rest_finish : R.string.es_track_resume));
      actions.add(active ? this::pauseTrackRecording : () -> startTrackRecording());
      if (active)
      {
        labels.add(getText(R.string.es_track_rest_begin));
        actions.add(this::startTrackRest);
      }
    }
    String restInfo=TrackRecorder.nativeRestInfo();
    if (!restInfo.isEmpty())
    {
      labels.add(app.organicmaps.location.TrackRestPresentation.summary(this,restInfo,true));
      actions.add(() -> app.organicmaps.location.TrackRestPresentation.show(this,restInfo,true));
    }
    if (!empty)
    {
      labels.add(getText(R.string.save));
      actions.add(this::confirmSaveTrack);
    }
    labels.add(getText(R.string.stop_without_saving));
    actions.add(this::confirmDiscardTrack);
    int title=storageError ? R.string.es_track_storage_error :
        active ? R.string.track_recording : resting ? R.string.es_track_rest_active :
        TrackRecorder.isPaused() ? R.string.es_track_paused : R.string.es_track_recovered_title;
    mMapButtonsViewModel.setTrackRecorderState(true);
    mAlertDialog=new PaletteAlertDialogBuilder(this).setTitle(title)
        .setItems(labels.toArray(new CharSequence[0]),(d,w)->{
          mAlertDialog=null;
          actions.get(w).run();
        }).setNegativeButton(android.R.string.cancel,null).create();
    mAlertDialog.show();
  }

  private void scanQrCode()
  {
    mQrScanner.launch(new Intent(this, QrScannerActivity.class));
  }

  private void showQrActions()
  {
    if (!noteMapReady() || getSupportFragmentManager().isStateSaved()) return;
    CharSequence[] labels={getText(R.string.es_qr_scan),getText(R.string.es_qr_my_location),
        getText(R.string.es_qr_map_center)};
    new PaletteAlertDialogBuilder(this).setTitle(R.string.es_qr_menu)
        .setItems(labels,(d,w)->{
          if (!noteMapReady()) return;
          switch(w)
          {
            case 0 -> scanQrCode();
            case 1 -> showCurrentPositionQr();
            case 2 -> beginQrCenterSelection();
          }
        }).setNegativeButton(android.R.string.cancel,null).show();
  }

  private void showCurrentPositionQr()
  {
    var helper=MwmApplication.from(this).getLocationHelper();
    Location fix=helper.isActive()?helper.getSavedLocation():null;
    long age=fix==null?Long.MAX_VALUE:
        android.os.SystemClock.elapsedRealtimeNanos()-fix.getElapsedRealtimeNanos();
    if(fix==null || age<0 || age>30_000_000_000L ||
        !app.organicmaps.sdk.widget.placepage.ExploreCoordinates.valid(fix.getLatitude(),fix.getLongitude()))
    {
      Toast.makeText(this,R.string.unknown_current_position,Toast.LENGTH_SHORT).show();
      return;
    }
    PointQrDialog.show(getSupportFragmentManager(),fix.getLatitude(),fix.getLongitude());
  }

  private void beginQrCenterSelection()
  {
    var routing=RoutingController.get();
    if(!noteMapReady() || mMapTouchesLocked || routing.isPlanning() || routing.isNavigating() ||
        routing.isBuilding() || routing.isMixedJourney() || routing.isPreviewingTurn() ||
        ChoosePositionMode.get()!=ChoosePositionMode.None || mQrCenterSelection || mPointChooser==null)
    {
      Toast.makeText(this,R.string.es_ui_qr_center_unavailable,Toast.LENGTH_SHORT).show();
      return;
    }
    closeFloatingToolbarsAndPanels(false);
    mQrCenterSelection=true;
    mPointChooserToolbar.setTitle(R.string.es_qr_map_center);
    UiUtils.show(mPointChooser);
    mMapButtonsViewModel.setButtonsHidden(true);
    refreshLightStatusBar();
  }

  public void onShareLocationOptionSelected()
  {
    closeFloatingPanels();
    shareMyLocation();
  }

  @Override
  @Nullable
  public ArrayList<MenuBottomSheetItem> getMenuBottomSheetItems(String id)
  {
    if (id.equals(MAIN_MENU_ID))
    {
      ArrayList<MenuBottomSheetItem> items = new ArrayList<>();
      items.add(MenuBottomSheetItem.section(R.string.es_ui_menu_field));
      items.add(new MenuBottomSheetItem(R.string.es_live_instruments, R.drawable.ic_es_instruments,
                                        () -> onMapButtonClick(MapButtonsController.MapButtons.instruments)));
      items.add(new MenuBottomSheetItem(R.string.es_astro_title, R.drawable.ic_coordinates,
                                        () -> startActivity(new Intent(this, app.organicmaps.settings.AstronomyActivity.class))));
      items.add(new MenuBottomSheetItem(R.string.es_weather, R.drawable.ic_es_weather,
                                        () -> getWindow().getDecorView().post(
                                            () -> onMapButtonClick(MapButtonsController.MapButtons.weather))));
      items.add(new MenuBottomSheetItem(R.string.start_track_recording, R.drawable.ic_track_recording_off, -1,
                                        this::onTrackRecordingOptionSelected));
      items.add(MenuBottomSheetItem.section(R.string.es_ui_menu_data));
      items.add(new MenuBottomSheetItem(R.string.es_notes_title, R.drawable.ic_es_notes,
                                        () -> startActivity(new Intent(this, app.organicmaps.settings.NotesActivity.class))));
      items.add(new MenuBottomSheetItem(R.string.download_maps, R.drawable.ic_download, getDownloadMapsCounter(),
                                        this::onDownloadMapsOptionSelected));
      items.add(new MenuBottomSheetItem(R.string.es_ui_dem_map_area, R.drawable.ic_download,
                                        () -> getWindow().getDecorView().post(this::openTerrainForMap)));
      items.add(MenuBottomSheetItem.section(R.string.es_ui_menu_actions));
      items.add(new MenuBottomSheetItem(R.string.es_qr_menu, R.drawable.es_ic_qr,
                                        () -> getWindow().getDecorView().post(this::showQrActions)));
      items.add(new MenuBottomSheetItem(R.string.share_my_location, R.drawable.ic_share,
                                        this::onShareLocationOptionSelected));
      items.add(new MenuBottomSheetItem(R.string.es_glove_lock, R.drawable.ic_mobile_lock_portrait,
                                        () -> getWindow().getDecorView().post(this::lockMapTouches)));
      items.add(MenuBottomSheetItem.section(R.string.es_ui_menu_app));
      items.add(new MenuBottomSheetItem(R.string.settings, R.drawable.ic_settings, this::onSettingsOptionSelected));

      return items;
    }
    return null;
  }

  @Override
  @Nullable
  public Fragment getMenuBottomSheetFragment(String id)
  {
    if (id.equals(LAYERS_MENU_ID))
      return new ToggleMapLayerFragment();
    return null;
  }

  @Override
  public void onPlacePageRequestToggleRouteSettings(@NonNull RoadType roadType)
  {
    closePlacePage();
    Router routerType = RoutingController.get().getLastRouterType();
    RoutingOptions.addOption(roadType, routerType);
    rebuildLastRouteInternal();
  }

  @Override
  public void onTrimMemory(int level)
  {
    super.onTrimMemory(level);
    Logger.d(TAG, "trim memory, level = " + level);

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM)
    {
      // With API Level >= 35, only TRIM_MEMORY_BACKGROUND and TRIM_MEMORY_UI_HIDDEN memory
      // levels are reported.
      if (level >= TRIM_MEMORY_BACKGROUND)
        Framework.nativeMemoryWarning();
    }
    else
    {
      // Suppress warning of deprecated TRIM_MEMORY_RUNNING_LOW trim memory level
      // with API level < 35.
      @SuppressWarnings("deprecation")
      int WARNING_LEVEL = TRIM_MEMORY_RUNNING_LOW;
      if (level >= WARNING_LEVEL)
        Framework.nativeMemoryWarning();
    }
  }

  private void makeNavigationBarTransparentInLightMode()
  {
    int nightMask = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
    if (nightMask == Configuration.UI_MODE_NIGHT_NO) // if light mode
    {
      Window window = getWindow();
      window.setNavigationBarColor(Color.TRANSPARENT);
      window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);

      int flags = window.getDecorView().getSystemUiVisibility();
      flags |= View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1)
        flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;

      window.getDecorView().setSystemUiVisibility(flags);

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        window.setNavigationBarContrastEnforced(false);
    }
  }

  private void reportUnsupported()
  {
    new PaletteAlertDialogBuilder(this)
        .setMessage(R.string.unsupported_phone)
        .setCancelable(false)
        .setPositiveButton(R.string.close, (dlg, which) -> this.moveTaskToBack(true))
        .show();
  }
}
