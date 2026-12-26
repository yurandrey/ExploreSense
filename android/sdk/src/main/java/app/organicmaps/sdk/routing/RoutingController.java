package app.organicmaps.sdk.routing;

import android.text.TextUtils;
import android.content.Context;
import android.location.Location;
import android.os.SystemClock;
import androidx.annotation.IntRange;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.util.Pair;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Router;
import app.organicmaps.sdk.bookmarks.data.FeatureId;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.util.Utils;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import app.organicmaps.sdk.widget.placepage.CoordinatesFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

@androidx.annotation.UiThread
public class RoutingController
{
  private static final String TAG = RoutingController.class.getSimpleName();

  // dist > POSITIVE_INFINITY is false for every finite distance
  private static final double NO_JUNCTION_INTERPOLATION = Double.POSITIVE_INFINITY;

  private enum State
  {
    NONE,
    PREPARE,
    NAVIGATION
  }

  public enum BuildState
  {
    NONE,
    BUILDING,
    BUILT,
    ERROR
  }

  public interface Container
  {
    default void showRoutePlan(boolean show, @Nullable Runnable completionListener) {}
    default void showNavigation(boolean show) {}
    default void updateMenu() {}
    default void onNavigationCancelled() {}
    default void onNavigationStarted() {}
    default void onMixedJourneyChanged() {}
    default void onPlanningCancelled() {}
    default void onPlanningStarted() {}
    default void onRouterTypeChanged() {}
    default void onAddedStop() {}
    default void onRemovedStop() {}
    default void onResetToPlanningState() {}
    default void onBuiltRoute() {}
    default void onDrivingOptionsWarning() {}

    default void onCommonBuildError(int lastResultCode, @NonNull String[] lastMissingMaps) {}
    default void onDrivingOptionsBuildError() {}

    /**
     * @param progress progress to be displayed.
     * */
    default void updateBuildProgress(@IntRange(from = 0, to = 100) int progress, Router router) {}
    default void refreshNavigationController() {}
    default void onStartRouteBuilding() {}
    default void onTurnPreviewChanged(boolean isPreviewing, int segmentIndex) {}
  }

  private static final RoutingController sInstance = new RoutingController();

  @Nullable
  private Container mContainer;

  private BuildState mBuildState = BuildState.NONE;
  private State mState = State.NONE;
  private long mMixedJourneyId;
  private boolean mSequentialDraft;
  private final MixedRouteDraft mMixedDraft = new MixedRouteDraft();
  public MixedRouteDraft getMixedDraft() { return mMixedDraft; }
  @Nullable private Context mMixedRecoveryContext;
  private int mRecoveryStep = -1;
  private boolean mRecoveryCompleted;
  private boolean mIsPreviewingTurn;
  private int mPreviewedTurnSegmentIndex = -1;
  @Nullable
  private RouteMarkType mWaitingPoiPickType = null;
  private int mLastBuildProgress;
  private Router mLastRouterType;

  private boolean mHasContainerSavedState;
  private boolean mContainsCachedResult;
  private int mLastResultCode;
  private String[] mLastMissingMaps;
  @Nullable
  private RoutingInfo mCachedRoutingInfo;
  @Nullable
  private RoutePlan mCachedRoutePlan;
  @Nullable
  private TransitRouteInfo mCachedTransitRouteInfo;

  @NonNull
  private volatile RouteGeometry mRouteGeometry = RouteGeometry.EMPTY;

  @NonNull
  private final List<RouteChangedListener> mRouteChangedListeners = new CopyOnWriteArrayList<>();

  private int mInvalidRoutePointsTransactionId;
  private int mRemovingIntermediatePointsTransactionId;

  @SuppressWarnings("FieldCanBeLocal")
  private final RoutingListener mRoutingListener = new RoutingListener() {
    @MainThread
    @Override
    public void onRoutingEvent(final int resultCode, @Nullable final String[] missingMaps)
    {
      Logger.d(TAG, "onRoutingEvent(resultCode: " + resultCode + ")");
      if (isMixedJourney())
      {
        if (isNavigating())
        {
          updateCachedRoutingInfo(Framework.nativeGetRouteFollowingInfo());
          updateRouteGeometry();
          if (mContainer != null) mContainer.refreshNavigationController();
        }
        return;
      }
      mLastResultCode = resultCode;
      mLastMissingMaps = missingMaps;
      mContainsCachedResult = true;

      // Refresh navigation controller to update intermediate stops
      // of progress bar in navigation panel.
      if (mContainer != null)
        mContainer.refreshNavigationController();

      if (mLastResultCode == ResultCodes.NO_ERROR || resultCode == ResultCodes.NEED_MORE_MAPS)
      {
        onBuiltRoute();
      }
      else if (mLastResultCode == ResultCodes.HAS_WARNINGS)
      {
        onBuiltRoute();
        if (mContainer != null)
          mContainer.onDrivingOptionsWarning();
      }

      processRoutingEvent();
    }

    @MainThread
    @Override
    public void onTurnPreviewChanged(boolean isPreviewing, int segmentIndex)
    {
      UiThread.run(() -> {
        mIsPreviewingTurn = isPreviewing;
        mPreviewedTurnSegmentIndex = segmentIndex;
        if (mContainer != null)
          mContainer.onTurnPreviewChanged(mIsPreviewingTurn, mPreviewedTurnSegmentIndex);
      });
    }
  };

  private void onBuiltRoute()
  {
    updateCachedRoutingInfo(Framework.nativeGetRouteFollowingInfo());
    if (mLastRouterType == Router.Transit)
      mCachedTransitRouteInfo = Framework.nativeGetTransitRouteInfo();
    updateRouteGeometry();
    setBuildState(BuildState.BUILT);
    mLastBuildProgress = 100;
    if (mContainer != null)
      mContainer.onBuiltRoute();
  }

  private void updateRouteGeometry()
  {
    mRouteGeometry = RouteGeometry.from(mRouteGeometry.mRevision + 1,
                                        Framework.nativeGetRouteJunctionPoints(NO_JUNCTION_INTERPOLATION),
                                        Framework.nativeGetRoutePoints());
    notifyRouteChanged();
  }

  private void notifyRouteChanged()
  {
    for (final RouteChangedListener listener : mRouteChangedListeners)
      listener.onRouteChanged();
  }

  @NonNull
  public RouteGeometry getRouteGeometry()
  {
    return mRouteGeometry;
  }

  public void addRouteChangedListener(@NonNull RouteChangedListener listener)
  {
    mRouteChangedListeners.add(listener);
  }

  public void removeRouteChangedListener(@NonNull RouteChangedListener listener)
  {
    mRouteChangedListeners.remove(listener);
  }

  public interface RouteChangedListener
  {
    void onRouteChanged();
  }

  private final RoutingProgressListener mRoutingProgressListener = progress ->
  {
    if (isMixedJourney()) return;
    mLastBuildProgress = (int) progress;
    updateProgress();
  };

  private final RoutingLoadPointsListener mRoutingLoadPointsListener = success ->
  {
    if (success)
      prepare(getStartPoint(), getEndPoint());
  };

  public static RoutingController get()
  {
    return sInstance;
  }

  private void processRoutingEvent()
  {
    if (!mContainsCachedResult || mContainer == null || mHasContainerSavedState)
      return;

    mContainsCachedResult = false;

    if (isDrivingOptionsBuildError())
      mContainer.onDrivingOptionsWarning();

    if (mLastResultCode == ResultCodes.NO_ERROR || mLastResultCode == ResultCodes.HAS_WARNINGS)
    {
      updatePlan();
      return;
    }

    if (mLastResultCode == ResultCodes.CANCELLED)
    {
      setBuildState(BuildState.NONE);
      updatePlan();
      return;
    }

    if (mLastResultCode != ResultCodes.NEED_MORE_MAPS)
    {
      setBuildState(BuildState.ERROR);
      mLastBuildProgress = 0;
      updateProgress();
    }

    if (isDrivingOptionsBuildError())
      mContainer.onDrivingOptionsBuildError();
    else
      mContainer.onCommonBuildError(mLastResultCode, mLastMissingMaps);
  }

  private boolean isDrivingOptionsBuildError()
  {
    return mLastResultCode != ResultCodes.NEED_MORE_MAPS && !isRulerRouterType() && RoutingOptions.hasAnyOptions(mLastRouterType);
  }

  private void setState(State newState)
  {
    Logger.d(TAG, "[S] State: " + mState + " -> " + newState + ", BuildState: " + mBuildState);
    mState = newState;

    if (mContainer != null)
      mContainer.updateMenu();
  }

  private void setBuildState(BuildState newState)
  {
    Logger.d(TAG, "[B] State: " + mState + ", BuildState: " + mBuildState + " -> " + newState);
    mBuildState = newState;

    final MapObject startPoint = getStartPoint();
    if (!isMixedJourney() && mBuildState == BuildState.BUILT && (startPoint == null || !startPoint.isMyPosition()))
      Framework.nativeDisableFollowing();

    if (mContainer != null)
      mContainer.updateMenu();
  }

  private void updateProgress()
  {
    if (mContainer != null)
      mContainer.updateBuildProgress(mLastBuildProgress, mLastRouterType);
  }

  private void showRoutePlan()
  {
    showRoutePlan(null, null);
  }

  private void showRoutePlan(final @Nullable MapObject startPoint, final @Nullable MapObject endPoint)
  {
    if (mContainer != null)
    {
      mContainer.showRoutePlan(true, () -> {
        if (startPoint == null || endPoint == null)
          updatePlan();
        else
          build();
      });
    }
  }

  public void attach(@NonNull Container container)
  {
    mContainer = container;
    mContainer.onTurnPreviewChanged(mIsPreviewingTurn, mPreviewedTurnSegmentIndex);
  }

  public boolean isPreviewingTurn()
  {
    return mIsPreviewingTurn;
  }

  public void initialize(@NonNull LocationHelper locationHelper)
  {
    mLastRouterType = Router.getLastUsed();
    mInvalidRoutePointsTransactionId = Framework.nativeInvalidRoutePointsTransactionId();
    mRemovingIntermediatePointsTransactionId = mInvalidRoutePointsTransactionId;

    Framework.nativeSetRoutingListener(mRoutingListener);
    Framework.nativeSetRouteProgressListener(mRoutingProgressListener);
    Framework.nativeSetRoutingRecommendationListener(recommendation -> UiThread.run(() -> {
      if (recommendation == RouteRecommendationType.RebuildAfterPointsLoading)
        setStartPoint(locationHelper.getMyPosition());
    }));
    Framework.nativeSetRoutingLoadPointsListener(mRoutingLoadPointsListener);
  }

  public void detach()
  {
    mContainer = null;
  }

  @MainThread
  public void restore()
  {
    mHasContainerSavedState = false;
    if (isPlanning())
      showRoutePlan();

    if (mContainer != null)
    {
      mContainer.showNavigation(isNavigating());
      mContainer.updateMenu();
    }
    if (isMixedJourney())
    {
      consumeMixedRoadStop();
      if (mContainer != null && isPlanning()) mContainer.onMixedJourneyChanged();
    }
    else processRoutingEvent();
  }

  public void onSaveState()
  {
    mHasContainerSavedState = true;
  }

  private void build() { build(true); }

  private void build(boolean fitViewport)
  {
    if (isMixedJourney()) return;
    mSequentialDraft = false;
    Framework.nativeRemoveRoute();
    mCachedRoutingInfo = null;
    mCachedRoutePlan = null;

    Logger.d(TAG, "build");
    mLastBuildProgress = 0;

    setBuildState(BuildState.BUILDING);
    if (mContainer != null)
      mContainer.onStartRouteBuilding();

    updatePlan();

    if (fitViewport) Framework.nativeBuildRoute();
    else Framework.nativeBuildRoutePreserveViewport();
  }

  public void restoreRoute()
  {
    Framework.nativeLoadRoutePoints();
  }

  public boolean hasSavedRoute()
  {
    return Framework.nativeHasSavedRoutePoints();
  }

  public void saveRoute()
  {
    if (isNavigating() || (isPlanning() && isBuilt()))
      Framework.nativeSaveRoutePoints();
  }

  public void deleteSavedRoute()
  {
    Framework.nativeDeleteSavedRoutePoints();
  }

  public void rebuildLastRoute()
  {
    if (isMixedJourney()) return;
    setState(State.NONE);
    setBuildState(BuildState.NONE);
    prepare(getStartPoint(), getEndPoint());
  }

  public void prepare(@Nullable MapObject startPoint, @Nullable MapObject endPoint)
  {
    if (isMixedJourney()) return;
    Logger.d(TAG, "prepare (" + (endPoint == null ? "route)" : "p2p)"));
    initLastRouteType(startPoint, endPoint);
    prepare(startPoint, endPoint, mLastRouterType);
  }

  private void initLastRouteType(@Nullable MapObject startPoint, @Nullable MapObject endPoint)
  {
    if (startPoint != null && endPoint != null)
      mLastRouterType = Router.getBest(startPoint.getLat(), startPoint.getLon(), endPoint.getLat(), endPoint.getLon());
  }

  public void prepare(final @Nullable MapObject startPoint, final @Nullable MapObject endPoint, Router routerType)
  {
    if (isMixedJourney() || routerType == Router.Transit) return;
    cancel();
    mCachedRoutingInfo = null;
    mCachedRoutePlan = null;
    setState(State.PREPARE);

    mLastRouterType = routerType;
    Router.set(mLastRouterType);

    if (startPoint != null || endPoint != null)
      setPointsInternal(startPoint, endPoint);

    startPlanning(startPoint, endPoint);
  }

  public boolean isMixedJourney() { return mMixedJourneyId != 0; }

  public void setMixedRecoveryContext(@NonNull Context context)
  {
    mMixedRecoveryContext = context.getApplicationContext();
  }

  private void clearMixedRecovery()
  {
    Context context = mMixedRecoveryContext;
    if (context == null) return;
    app.organicmaps.sdk.util.concurrency.ThreadPool.getStorage().execute(() -> {
      try { MixedJourneyRecovery.clear(context); }
      catch (java.io.IOException ex) { Logger.w(TAG,"Unable to clear mixed recovery"); }
    });
  }

  private void checkpointMixedJourney(MixedJourneyState state)
  {
    Context context = mMixedRecoveryContext;
    if (context == null) return;
    boolean completed = state.phase == MixedJourneyState.Phase.TRANSITION ||
        state.phase == MixedJourneyState.Phase.FINISHED || state.phase == MixedJourneyState.Phase.CANCELLED;
    if (mRecoveryStep == state.index && mRecoveryCompleted == completed) return;
    if (state.phase == MixedJourneyState.Phase.FINISHED || state.phase == MixedJourneyState.Phase.CANCELLED)
    {
      mRecoveryStep = state.index;
      mRecoveryCompleted = completed;
      clearMixedRecovery();
      return;
    }
    double[] values = Framework.nativeGetMixedJourneyRecovery(state.id,state.attempt,state.index);
    if (values == null) return; // Keep previous checkpoint if export is unavailable.
    final MixedJourneyRecovery.Snapshot snapshot;
    try { snapshot = MixedJourneyRecovery.fromValues(values); }
    catch (IllegalArgumentException ex) { Logger.w(TAG,"Invalid mixed recovery snapshot"); return; }
    mRecoveryStep = state.index;
    mRecoveryCompleted = completed;
    app.organicmaps.sdk.util.concurrency.ThreadPool.getStorage().execute(() -> {
      try { MixedJourneyRecovery.write(context,snapshot); }
      catch (java.io.IOException ex) { Logger.w(TAG,"Unable to save mixed recovery"); }
    });
  }

  @Nullable public MixedJourneyState getMixedJourney()
  {
    if (!isMixedJourney()) return null;
    MixedJourneyState state = MixedJourneyState.read();
    if (state == null || state.id != mMixedJourneyId) return null;
    checkpointMixedJourney(state);
    return state;
  }

  /** Explicitly start an itinerary from a complete, still-current planning result. */
  public boolean beginMixedJourney(long planningId)
  {
    if (isMixedJourney() || !isPlanning() || isBuilding() || isPreviewingTurn() || planningId <= 0)
      return false;
    applyRemovingIntermediatePointsTransaction();
    if (!Framework.nativeBeginMixedJourney(planningId)) return false;
    mMixedJourneyId = planningId;
    mRecoveryStep = -1;
    mRecoveryCompleted = false;
    mWaitingPoiPickType = null;
    mContainsCachedResult = false;
    MixedJourneyState state = getMixedJourney();
    if (state == null)
    {
      cancel();
      return false;
    }
    state.prepare();
    refreshMixedPlanning();
    return true;
  }

  private void refreshMixedPlanning()
  {
    mLastRouterType = Router.get();
    mCachedRoutingInfo = null;
    mCachedRoutePlan = null;
    mRouteGeometry = RouteGeometry.empty(mRouteGeometry.mRevision + 1);
    notifyRouteChanged();
    mLastBuildProgress = 0;
    setBuildState(BuildState.NONE);
    updatePlan();
    if (mContainer != null) mContainer.onRouterTypeChanged();
  }

  public static boolean validMixedFix(@Nullable Location fix)
  {
    if (fix == null || fix.isFromMockProvider() || !fix.hasAccuracy() ||
        !(fix.getAccuracy() >= 0 && fix.getAccuracy() <= 100) ||
        !(fix.getLatitude() >= -85.0511287798066 && fix.getLatitude() <= 85.0511287798066) ||
        !(fix.getLongitude() >= -180 && fix.getLongitude() <= 180))
      return false;
    long now = SystemClock.elapsedRealtimeNanos(), elapsed = fix.getElapsedRealtimeNanos();
    return elapsed > 0 && now >= elapsed && now-elapsed <= 30_000_000_000L;
  }

  private boolean matchesMixed(MixedJourneyState expected, MixedJourneyState.Phase phase)
  {
    MixedJourneyState actual = getMixedJourney();
    return isPlanning() && expected != null && actual != null && actual.phase == phase &&
        actual.sameAttempt(expected) && actual.phase == expected.phase;
  }

  public boolean startMixedRoad(MixedJourneyState expected, @Nullable Location fix)
  {
    if (!validMixedFix(fix) || !matchesMixed(expected, MixedJourneyState.Phase.READY))
      return false;
    if (!expected.startRoad(fix.getLatitude(),fix.getLongitude(),fix.getAccuracy()))
      return false;
    mLastRouterType = expected.mode;
    setBuildState(BuildState.BUILT);
    updateCachedRoutingInfo(Framework.nativeGetRouteFollowingInfo());
    updateRouteGeometry();
    setState(State.NAVIGATION);
    cancelPlanning(false);
    startNavigation();
    return true;
  }

  public boolean confirmMixedDirect(MixedJourneyState expected, @Nullable Location fix)
  {
    if (!validMixedFix(fix) || !matchesMixed(expected, MixedJourneyState.Phase.DIRECT))
      return false;
    if (!expected.confirmDirect(fix.getLatitude(),fix.getLongitude(),fix.getAccuracy()))
      return false;
    getMixedJourney(); // Persist the completed direct step before returning to the map.
    refreshMixedPlanning();
    return true;
  }

  public boolean nextMixedStep(MixedJourneyState expected)
  {
    MixedJourneyState actual = getMixedJourney();
    if (!isPlanning() || actual == null || !actual.sameAttempt(expected) || actual.phase != expected.phase)
      return false;
    if (actual.phase == MixedJourneyState.Phase.TRANSITION)
    {
      if (!actual.advance()) return false;
      actual = getMixedJourney();
      if (actual == null) return false;
    }
    if (actual.phase != MixedJourneyState.Phase.AWAITING_LEG)
      return false;
    boolean prepared = actual.prepare();
    getMixedJourney();
    refreshMixedPlanning();
    return prepared;
  }

  public boolean retryMixedRoad(MixedJourneyState expected, @Nullable Location fix)
  {
    if (!validMixedFix(fix) || !matchesMixed(expected, MixedJourneyState.Phase.FAILED))
      return false;
    boolean accepted = expected.retryRoad(fix.getLatitude(),fix.getLongitude(),fix.getAccuracy());
    refreshMixedPlanning();
    return accepted;
  }

  public boolean abortMixedRetry(MixedJourneyState expected)
  {
    if (!matchesMixed(expected,MixedJourneyState.Phase.PREPARING)) return false;
    boolean stopped = expected.abortRetry();
    refreshMixedPlanning();
    return stopped;
  }

  /** Called by the existing navigation service and Activity on the main thread.
   * True means ordinary road guidance has stopped; keep the mixed itinerary for confirmation. */
  public boolean consumeMixedRoadStop()
  {
    if (!isMixedJourney()) return false;
    MixedJourneyState state = getMixedJourney();
    if (state == null || state.phase == MixedJourneyState.Phase.CANCELLED)
    {
      cancel();
      return true;
    }
    if (!isNavigating() || state.phase == MixedJourneyState.Phase.FOLLOWING)
      return false;
    setState(State.PREPARE);
    cancelNavigation(false);
    refreshMixedPlanning();
    startPlanning();
    if (mContainer != null)
    {
      mContainer.onResetToPlanningState();
      mContainer.onMixedJourneyChanged();
    }
    return true;
  }

  public void start()
  {
    if (isMixedJourney()) return;
    Logger.d(TAG, "start");

    // This saving is needed just for situation when the user starts navigation
    // and then app crashes. So, the previous route will be restored on the next app launch.
    saveRoute();

    setState(State.NAVIGATION);

    cancelPlanning(false);
    startNavigation();

    Framework.nativeFollowRoute();
    updateCachedRoutingInfo(Framework.nativeGetRouteFollowingInfo());
  }

  public void addStop(@NonNull MapObject mapObject)
  {
    if (isMixedJourney()) return;
    addRoutePoint(RouteMarkType.Intermediate, mapObject);
    build();
    if (mContainer != null)
      mContainer.onAddedStop();
    resetToPlanningStateIfNavigating();
  }

  public void removeStop(@NonNull MapObject mapObject)
  {
    if (isMixedJourney()) return;
    RoutePointInfo info = mapObject.getRoutePointInfo();
    if (info == null)
      throw new AssertionError("A stop point must have the route point info!");

    applyRemovingIntermediatePointsTransaction();
    Framework.nativeRemoveRoutePoint(info.mMarkType, info.mIntermediateIndex);
    build();
    if (mContainer != null)
      mContainer.onRemovedStop();
    resetToPlanningStateIfNavigating();
  }

  /**
   * Reorder or remove an intermediate point using the native ordered point list.
   * Snapshot validation avoids applying a dialog action to a changed route.
   * delta -1/+1 moves one intermediate position; 0 removes the point.
   */
  public boolean editIntermediatePoint(@NonNull RouteMarkData[] expected, int index, int delta)
  {
    if (isMixedJourney()) return false;
    if (!isPlanning() || isBuilding() || isPreviewingTurn() || delta < -1 || delta > 1) return false;
    RouteMarkData[] points = Framework.nativeGetRoutePoints();
    if (points.length != expected.length || points.length < 3 || index <= 0 ||
        index >= points.length - 1 || points[0].mPointType != RouteMarkType.Start ||
        points[points.length - 1].mPointType != RouteMarkType.Finish) return false;
    for (int i = 0; i < points.length; i++)
    {
      RouteMarkData a = points[i], b = expected[i];
      if (a.mPointType != b.mPointType || a.mIntermediateIndex != b.mIntermediateIndex ||
          a.mIsMyPosition != b.mIsMyPosition || a.mIsPassed != b.mIsPassed ||
          Double.doubleToLongBits(a.mLat) != Double.doubleToLongBits(b.mLat) ||
          Double.doubleToLongBits(a.mLon) != Double.doubleToLongBits(b.mLon)) return false;
    }
    RouteMarkData selected = points[index];
    if (selected.mPointType != RouteMarkType.Intermediate || selected.mIsPassed) return false;
    if (delta != 0)
    {
      int target = index + delta;
      if (target <= 0 || target >= points.length - 1 ||
          points[target].mPointType != RouteMarkType.Intermediate || points[target].mIsPassed) return false;
      applyRemovingIntermediatePointsTransaction();
      Framework.nativeMoveRoutePoint(index, target);
    }
    else
    {
      applyRemovingIntermediatePointsTransaction();
      Framework.nativeRemoveRoutePoint(RouteMarkType.Intermediate, selected.mIntermediateIndex);
    }
    checkAndBuildRoute();
    if (mContainer != null)
    {
      if (delta == 0) mContainer.onRemovedStop();
      mContainer.updateMenu();
    }
    return true;
  }

  /** Load an ordered fixed-point draft without building a misleading uniform-mode route. */
  public boolean loadMixedDraft(@NonNull MixedRoutePlan plan)
  {
    if (isMixedJourney() || isNavigating() || isBuilding() || isPreviewingTurn() || !plan.ready() ||
        plan.points().size() < 2 || plan.legCount() > MixedRoutePlan.MAX_LEGS) return false;
    for (var point : plan.points())
      if (!(point.lat >= -85.0511287798066 && point.lat <= 85.0511287798066 &&
            point.lon >= -180 && point.lon <= 180)) return false;

    cancel();
    applyRemovingIntermediatePointsTransaction();
    Framework.nativeRemoveRoutePoints();
    for (int i = 0; i < plan.points().size(); i++)
    {
      var point = plan.points().get(i);
      RouteMarkType type = i == 0 ? RouteMarkType.Start :
          i == plan.points().size()-1 ? RouteMarkType.Finish : RouteMarkType.Intermediate;
      Framework.nativeAddRoutePoint("", "", type, type == RouteMarkType.Intermediate ? i-1 : 0,
          false, point.lat, point.lon, false);
    }
    mCachedRoutingInfo = null;
    mCachedRoutePlan = null;
    mLastBuildProgress = 0;
    setBuildState(BuildState.NONE);
    setState(State.PREPARE);
    startPlanning();
    if (mContainer != null) mContainer.onPlanningStarted();
    return true;
  }

  public void launchPlanning()
  {
    if (isMixedJourney()) return;
    build();
    setState(State.PREPARE);
    startPlanning();
    if (mContainer != null)
      mContainer.updateMenu();
    if (mContainer != null)
      mContainer.onResetToPlanningState();
  }

  /**
   * @return False if not navigating, true otherwise
   */
  public boolean resetToPlanningStateIfNavigating()
  {
    if (isMixedJourney()) return false;
    if (isNavigating())
    {
      build();
      setState(State.PREPARE);
      cancelNavigation(false);
      startPlanning();
      if (mContainer != null)
        mContainer.updateMenu();
      if (mContainer != null)
        mContainer.onResetToPlanningState();
      return true;
    }
    return false;
  }

  @NonNull
  private MapObject toMapObject(@NonNull RouteMarkData point)
  {
    return MapObject.createMapObject(FeatureId.EMPTY, point.mIsMyPosition ? MapObject.MY_POSITION : MapObject.POI,
                                     point.mTitle == null ? "" : point.mTitle,
                                     point.mSubtitle == null ? "" : point.mSubtitle, point.mLat, point.mLon);
  }

  public boolean isStopPointAllowed()
  {
    return !isMixedJourney() && Framework.nativeCouldAddIntermediatePoint();
  }

  public boolean isRoutePoint(@NonNull MapObject mapObject)
  {
    return mapObject.getRoutePointInfo() != null;
  }

  private void updatePlan()
  {
    updateProgress();
  }

  private void cancelInternal()
  {
    Logger.d(TAG, "cancelInternal");

    mWaitingPoiPickType = null;
    mSequentialDraft = false;
    mMixedDraft.clear();

    setBuildState(BuildState.NONE);
    setState(State.NONE);

    applyRemovingIntermediatePointsTransaction();
    Framework.nativeDeleteSavedRoutePoints();
    Framework.nativeCloseRouting();
    if (isMixedJourney())
    {
      clearMixedRecovery();
      mMixedJourneyId = 0;
      mRecoveryStep = -1;
      mLastRouterType = Router.getLastUsed();
      mContainsCachedResult = false;
    }
    mCachedRoutingInfo = null;
    mCachedRoutePlan = null;

    mRouteGeometry = RouteGeometry.empty(mRouteGeometry.mRevision + 1);
    notifyRouteChanged();
  }

  public boolean cancel()
  {
    if (isPlanning())
    {
      Logger.d(TAG, "cancel: planning");

      cancelInternal();
      cancelPlanning(true);
      return true;
    }

    if (isNavigating())
    {
      Logger.d(TAG, "cancel: navigating");

      cancelInternal();
      cancelNavigation(true);
      if (mContainer != null)
      {
        mContainer.updateMenu();
      }
      return true;
    }

    Logger.d(TAG, "cancel: none");
    return false;
  }

  private void startPlanning()
  {
    if (mContainer != null)
    {
      showRoutePlan();
    }
  }

  private void startPlanning(final @Nullable MapObject startPoint, final @Nullable MapObject endPoint)
  {
    if (mContainer != null)
    {
      showRoutePlan(startPoint, endPoint);
      mContainer.onPlanningStarted();
    }
  }

  private void cancelPlanning(boolean fireEvent)
  {
    if (mContainer != null)
    {
      mContainer.showRoutePlan(false, null);
      if (fireEvent)
        mContainer.onPlanningCancelled();
    }
  }

  private void startNavigation()
  {
    if (mContainer != null)
    {
      mContainer.showNavigation(true);
      mContainer.onNavigationStarted();
    }
  }

  private void cancelNavigation(boolean fireEvent)
  {
    if (mContainer != null)
    {
      mContainer.showNavigation(false);
      if (fireEvent)
        mContainer.onNavigationCancelled();
    }
  }

  public boolean isPlanning()
  {
    return mState == State.PREPARE;
  }

  public boolean isTransitType()
  {
    return mLastRouterType == Router.Transit;
  }

  public boolean isVehicleRouterType()
  {
    return mLastRouterType == Router.Vehicle;
  }

  public boolean isRulerRouterType()
  {
    return mLastRouterType == Router.Ruler;
  }

  public boolean isNavigating()
  {
    return mState == State.NAVIGATION;
  }

  public boolean isVehicleNavigation()
  {
    return isNavigating() && isVehicleRouterType();
  }

  public boolean isBuilding()
  {
    return mState == State.PREPARE && mBuildState == BuildState.BUILDING;
  }

  public boolean isErrorEncountered()
  {
    return mBuildState == BuildState.ERROR;
  }

  public boolean isBuilt()
  {
    return mBuildState == BuildState.BUILT;
  }

  public void waitForPoiPick(@NonNull RouteMarkType pointType)
  {
    mWaitingPoiPickType = pointType;
  }

  public boolean isWaitingPoiPick()
  {
    return mWaitingPoiPickType != null;
  }

  public BuildState getBuildState()
  {
    return mBuildState;
  }

  @Nullable
  public MapObject getStartPoint()
  {
    return getStartOrEndPointByType(RouteMarkType.Start);
  }

  @Nullable
  public MapObject getEndPoint()
  {
    return getStartOrEndPointByType(RouteMarkType.Finish);
  }

  @Nullable
  private MapObject getStartOrEndPointByType(@NonNull RouteMarkType type)
  {
    RouteMarkData[] points = Framework.nativeGetRoutePoints();
    int size = points.length;

    if (size == 0)
      return null;

    if (size == 1)
    {
      RouteMarkData point = points[0];
      return point.mPointType == type ? toMapObject(point) : null;
    }

    if (type == RouteMarkType.Start)
      return toMapObject(points[0]);
    if (type == RouteMarkType.Finish)
      return toMapObject(points[size - 1]);

    return null;
  }

  @Nullable
  public RoutingInfo getCachedRoutingInfo()
  {
    return mCachedRoutingInfo;
  }

  /**
   * Returns the cached route plan only if it's valid.
   */
  @Nullable
  public RoutePlan getCachedRoutePlan()
  {
    if (mCachedRoutePlan == null || mCachedRoutingInfo == null
        || mCachedRoutePlan.routeId != mCachedRoutingInfo.routeId)
      return null;
    return mCachedRoutePlan;
  }

  @Nullable
  public TransitRouteInfo getCachedTransitInfo()
  {
    return mCachedTransitRouteInfo;
  }

  private void setPointsInternal(@Nullable MapObject startPoint, @Nullable MapObject endPoint)
  {
    if (isMixedJourney()) return;
    final boolean hasStart = startPoint != null;
    final boolean hasEnd = endPoint != null;
    final boolean hasOnePointAtLeast = hasStart || hasEnd;

    if (hasOnePointAtLeast)
      applyRemovingIntermediatePointsTransaction();

    if (hasStart)
      addRoutePoint(RouteMarkType.Start, startPoint);

    if (hasEnd)
      addRoutePoint(RouteMarkType.Finish, endPoint);

    if (hasOnePointAtLeast && mContainer != null)
      mContainer.updateMenu();
  }

  public void checkAndBuildRoute()
  {
    if (isMixedJourney()) return;
    if (isWaitingPoiPick())
      showRoutePlan();

    if (getStartPoint() != null && getEndPoint() != null)
      build();
  }

  /**
   * Sets starting point.
   * <ul>
   *   <li>If {@code point} matches ending one and the starting point was set &mdash; swap points.
   *   <li>The same as the currently set starting point is skipped.
   * </ul>
   * Route starts to build if both points were set.
   *
   * @return {@code true} if the point was set.
   */
  @SuppressWarnings("Duplicates")
  public boolean setStartPoint(@Nullable MapObject point)
  {
    if (isMixedJourney()) return false;
    Logger.d(TAG, "setStartPoint");
    MapObject startPoint = getStartPoint();
    MapObject endPoint = getEndPoint();
    boolean isSamePoint = MapObject.same(startPoint, point);
    if (point != null)
    {
      applyRemovingIntermediatePointsTransaction();
      addRoutePoint(RouteMarkType.Start, point);
      startPoint = getStartPoint();
    }

    if (isSamePoint)
    {
      Logger.d(TAG, "setStartPoint: skip the same starting point");
      return false;
    }

    if (point != null && point.sameAs(endPoint))
    {
      if (startPoint == null)
      {
        Logger.d(TAG, "setStartPoint: skip because starting point is empty");
        return false;
      }

      Logger.d(TAG, "setStartPoint: swap with end point");
      endPoint = startPoint;
    }

    startPoint = point;
    setPointsInternal(startPoint, endPoint);
    checkAndBuildRoute();
    return true;
  }

  /**
   * Sets ending point.
   * <ul>
   *   <li>If {@code point} is the same as starting point &mdash; swap points if ending point is set, skip otherwise.
   *   <li>Set starting point to MyPosition if it was not set before.
   * </ul>
   * Route starts to build if both points were set.
   *
   * @return {@code true} if the point was set.
   */
  @SuppressWarnings("Duplicates")
  public boolean setEndPoint(@Nullable MapObject point)
  {
    if (isMixedJourney()) return false;
    Logger.d(TAG, "setEndPoint");
    MapObject startPoint = getStartPoint();
    MapObject endPoint = getEndPoint();
    boolean isSamePoint = MapObject.same(endPoint, point);
    if (point != null)
    {
      applyRemovingIntermediatePointsTransaction();

      addRoutePoint(RouteMarkType.Finish, point);
      endPoint = getEndPoint();
    }

    if (isSamePoint)
      return false;

    if (point != null && point.sameAs(startPoint))
    {
      if (endPoint == null)
        return false;

      startPoint = endPoint;
    }

    endPoint = point;
    setPointsInternal(startPoint, endPoint);
    checkAndBuildRoute();
    return true;
  }

  private static void addRoutePoint(@NonNull RouteMarkType type, @NonNull MapObject point)
  {
    Pair<String, String> description = getDescriptionForPoint(point);
    Framework.nativeAddRoutePoint(description.first /* title */, description.second /* subtitle */, type,
                                  0 /* intermediateIndex */, point.isMyPosition(), point.getLat(), point.getLon(),
                                  true /* reorderIntermediatePoints */);
  }

  @NonNull
  private static Pair<String, String> getDescriptionForPoint(@NonNull MapObject point)
  {
    String title, subtitle = "";
    if (!TextUtils.isEmpty(point.getTitle()))
    {
      title = point.getTitle();
      subtitle = point.getSubtitle();
    }
    else
    {
      if (!TextUtils.isEmpty(point.getSubtitle()))
      {
        title = point.getSubtitle();
      }
      else if (!TextUtils.isEmpty(point.getAddress()))
      {
        title = point.getAddress();
      }
      else
      {
        title = Framework.nativeFormatLatLon(point.getLat(), point.getLon(), point.getName(), CoordinatesFormat.LatLonDecimal.getId());
      }
    }
    return new Pair<>(title, subtitle);
  }

  public void swapPoints()
  {
    if (isMixedJourney()) return;
    Logger.d(TAG, "swapPoints");

    MapObject startPoint = getStartPoint();
    MapObject endPoint = getEndPoint();
    MapObject point = startPoint;
    startPoint = endPoint;
    endPoint = point;

    setPointsInternal(startPoint, endPoint);
    checkAndBuildRoute();
    if (mContainer != null)
      mContainer.updateMenu();
  }

  public void setRouterType(Router router)
  {
    if (isMixedJourney() || router == Router.Transit) return;
    Logger.d(TAG, "setRouterType: " + mLastRouterType + " -> " + router);

    // Repeating tap on Taxi icon should trigger the route building always,
    // because it may be "No internet connection, try later" case
    if (router == mLastRouterType)
      return;

    mLastRouterType = router;
    Router.set(router);
    if (mContainer != null)
      mContainer.onRouterTypeChanged();

    cancelRemovingIntermediatePointsTransaction();

    if (!mSequentialDraft && getStartPoint() != null && getEndPoint() != null)
      build(false);
  }

  /** Append in selection order, without starting a calculation or moving the map. */
  public boolean appendDraftPoint(double lat, double lon)
  {
    if (!isPlanning() || isMixedJourney() || isBuilding() || isPreviewingTurn()) return false;
    applyRemovingIntermediatePointsTransaction();
    if (!Framework.nativeAppendDraftPoint(lat,lon)) return false;
    invalidateSequentialDraft();
    return true;
  }

  /** Explicit intermediate insertion against an unchanged ordered snapshot. */
  public boolean insertDraftPoint(@NonNull RouteMarkData[] expected,int beforeIndex,double lat,double lon)
  {
    if (!isPlanning() || isMixedJourney() || isBuilding() || isPreviewingTurn()) return false;
    RouteMarkData[] points = Framework.nativeGetRoutePoints();
    if (points.length != expected.length || beforeIndex <= 0 || beforeIndex >= points.length) return false;
    for (int i = 0; i < points.length; i++)
    {
      RouteMarkData a = points[i], b = expected[i];
      if (a.mIsPassed || a.mPointType != b.mPointType || a.mIntermediateIndex != b.mIntermediateIndex ||
          a.mIsMyPosition != b.mIsMyPosition || a.mIsPassed != b.mIsPassed ||
          Double.doubleToLongBits(a.mLat) != Double.doubleToLongBits(b.mLat) ||
          Double.doubleToLongBits(a.mLon) != Double.doubleToLongBits(b.mLon)) return false;
    }
    boolean rebuild = isBuilt() && mMixedDraft.plan() == null;
    applyRemovingIntermediatePointsTransaction();
    if (!Framework.nativeInsertDraftPoint(lat,lon,beforeIndex)) return false;
    invalidateSequentialDraft();
    if (rebuild) build(false);
    return true;
  }

  private void invalidateSequentialDraft()
  {
    mSequentialDraft = true;
    mWaitingPoiPickType = null;
    mContainsCachedResult = false;
    mCachedRoutingInfo = null;
    mCachedRoutePlan = null;
    mRouteGeometry = RouteGeometry.empty(mRouteGeometry.mRevision + 1);
    notifyRouteChanged();
    mLastBuildProgress = 0;
    setBuildState(BuildState.NONE);
    updatePlan();
  }

  public boolean calculateDraft()
  {
    if (!isPlanning() || isMixedJourney() || isBuilding() || isPreviewingTurn() ||
        getStartPoint() == null || getEndPoint() == null) return false;
    build(false);
    return true;
  }

  public Router getLastRouterType()
  {
    return mLastRouterType;
  }

  private void cancelRemovingIntermediatePointsTransaction()
  {
    if (mRemovingIntermediatePointsTransactionId == mInvalidRoutePointsTransactionId)
      return;
    Framework.nativeCancelRoutePointsTransaction(mRemovingIntermediatePointsTransactionId);
    mRemovingIntermediatePointsTransactionId = mInvalidRoutePointsTransactionId;
  }

  private void applyRemovingIntermediatePointsTransaction()
  {
    // We have to apply removing intermediate points transaction each time
    // we add/remove route points in the taxi mode.
    if (mRemovingIntermediatePointsTransactionId == mInvalidRoutePointsTransactionId)
      return;
    Framework.nativeApplyRoutePointsTransaction(mRemovingIntermediatePointsTransactionId);
    mRemovingIntermediatePointsTransactionId = mInvalidRoutePointsTransactionId;
  }

  public void onPoiSelected(@Nullable MapObject point)
  {
    if (!isWaitingPoiPick())
      return;

    if (mWaitingPoiPickType != RouteMarkType.Start && mWaitingPoiPickType != RouteMarkType.Finish)
      throw new AssertionError("Only start and finish points can be added through search!");

    if (point != null)
    {
      if (mWaitingPoiPickType == RouteMarkType.Finish)
        setEndPoint(point);
      else
        setStartPoint(point);
    }

    if (mContainer != null)
    {
      mContainer.updateMenu();
      showRoutePlan();
    }

    mWaitingPoiPickType = null;
  }

  public void updateCachedRoutingInfo(@Nullable RoutingInfo info)
  {
    mCachedRoutingInfo = info;
    if (info == null || info.routeId == 0)
    {
      mCachedRoutePlan = null;
      return;
    }

    if (mCachedRoutePlan != null && mCachedRoutePlan.routeId == info.routeId)
      return;

    RoutePlan plan = Framework.nativeGetRoutePlan(Utils.getLanguageCode());
    mCachedRoutePlan = plan != null && plan.routeId == info.routeId ? plan : null;
  }
}
