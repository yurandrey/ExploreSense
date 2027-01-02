#include "terrain/terrain_map_contours.hpp"
#include <algorithm>
#include <array>
#include "app/organicmaps/sdk/Framework.hpp"
#include "drape_frontend/downloaded_coverage_diagnostics.hpp"
#include "terrain/terrain_map_tiles.hpp"
#include <bit>
#include <stdexcept>

#include "app/organicmaps/sdk/UserMarkHelper.hpp"
#include "app/organicmaps/sdk/core/jni_helper.hpp"
#include "app/organicmaps/sdk/opengl/androidoglcontextfactory.hpp"
#include "app/organicmaps/sdk/platform/AndroidPlatform.hpp"
#include "app/organicmaps/sdk/routing/JunctionInfo.hpp"
#include "app/organicmaps/sdk/routing/RouteMarkData.hpp"
#include "app/organicmaps/sdk/routing/RouteMarkType.hpp"
#include "app/organicmaps/sdk/routing/RouteRecommendationType.hpp"
#include "app/organicmaps/sdk/routing/RouteStepInfo.hpp"
#include "app/organicmaps/sdk/routing/RoutingInfo.hpp"
#include "app/organicmaps/sdk/routing/TransitRouteInfo.hpp"
#include "app/organicmaps/sdk/util/Distance.hpp"
#include "app/organicmaps/sdk/util/FeatureIdBuilder.hpp"
#include "app/organicmaps/sdk/util/NetworkPolicy.hpp"
#include "app/organicmaps/sdk/vulkan/android_vulkan_context_factory.hpp"

#include "map/bookmark_helpers.hpp"
#include "map/chart_generator.hpp"
#include "map/everywhere_search_params.hpp"
#include "map/user_mark.hpp"

#include "storage/country_info_getter.hpp"
#include "storage/storage_defines.hpp"
#include "storage/storage_helpers.hpp"
#include "storage/resource_regions.hpp"

#include "drape_frontend/user_event_stream.hpp"
#include "drape_frontend/visual_params.hpp"

#include "drape/pointers.hpp"
#include "drape/support_manager.hpp"
#include "drape/visual_scale.hpp"

#include "coding/files_container.hpp"

#include "geometry/angles.hpp"
#include "geometry/distance_on_sphere.hpp"
#include "geometry/mercator.hpp"
#include "geometry/point_with_altitude.hpp"

#include "indexer/feature_decl.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/feature_altitude.hpp"
#include "indexer/altitude_loader.hpp"
#include "indexer/data_source.hpp"
#include "indexer/feature_source.hpp"
#include "map/stored_route_edge.hpp"
#include "indexer/map_object.hpp"
#include "indexer/validate_and_format_contacts.hpp"

#include "routing/following_info.hpp"
#include "routing/routing_helpers.hpp"
#include "routing/speed_camera_manager.hpp"

#include "platform/country_file.hpp"
#include "platform/local_country_file.hpp"
#include "platform/local_country_file_utils.hpp"
#include "platform/locale.hpp"
#include "platform/localization.hpp"
#include "platform/location.hpp"
#include "platform/measurement_utils.hpp"
#include "platform/network_policy.hpp"
#include "platform/platform.hpp"
#include "platform/preferred_languages.hpp"
#include "platform/settings.hpp"
#include "platform/utm_mgrs_utils.hpp"

#include "base/assert.hpp"
#include "base/file_name_utils.hpp"
#include "base/exception.hpp"
#include "base/logging.hpp"
#include "base/math.hpp"
#include "base/sunrise_sunset.hpp"

#include "ge0/url_generator.hpp"

#include "3party/open-location-code/openlocationcode.h"

#include <cmath>
#include <limits>
#include <memory>
#include <map>
#include <mutex>
#include <string>
#include <vector>

#include <android/api-level.h>

#include "drape/accessibility_data.hpp"

using namespace std;
using namespace std::placeholders;

unique_ptr<android::Framework> g_framework;

namespace platform
{
NetworkPolicy ToNativeNetworkPolicy(JNIEnv * env, jobject obj)
{
  return NetworkPolicy(network_policy::GetNetworkPolicyStatus(env, obj));
}
}  // namespace platform

using namespace storage;
using platform::CountryFile;
using platform::LocalCountryFile;
using platform::ToNativeNetworkPolicy;

static_assert(sizeof(int) >= 4, "Size of jint in less than 4 bytes.");

::Framework * frm()
{
  return g_framework->NativeFramework();
}

namespace
{
jobject g_placePageActivationListener = nullptr;

// One process-local export capability. The owner acquires the existing
// storage move lease and snapshots trusted catalog descriptors. Workers
// never touch Framework or Storage. Only short state transitions lock.
std::mutex g_mapExportMutex;
namespace esexport=exploresense::platform;
struct ReviewedDemExport
{
  terrain::Sha256Digest boundary;
  std::vector<esexport::NamedDemArchiveRegion> regions;
  std::optional<esexport::DemArchiveSource> fine,coarse;
};
struct RegionalExportSession
{
  storage::MapArchiveSelection snapshot;
  bool maps,mixed;
  std::optional<ReviewedDemExport> reviewed;
};
std::shared_ptr<RegionalExportSession> g_mapExport;
jlong g_mapExportId=0;
bool g_mapExportWriting=false;

void MapExportError(JNIEnv * env,char const * type,char const * message)
{
  if(env->ExceptionCheck()) return;
  auto cls=env->FindClass(type);
  if(cls) {env->ThrowNew(cls,message);env->DeleteLocalRef(cls);}
}

struct MapExportWriteGuard
{
  ~MapExportWriteGuard()
  {
    std::lock_guard lock(g_mapExportMutex);
    g_mapExportWriting=false;
  }
};

android::AndroidVulkanContextFactory * CastFactory(drape_ptr<dp::GraphicsContextFactory> const & f)
{
  return dynamic_cast<android::AndroidVulkanContextFactory *>(f.get());
}
}  // namespace

namespace android
{

enum MultiTouchAction
{
  MULTITOUCH_UP = 0x00000001,
  MULTITOUCH_DOWN = 0x00000002,
  MULTITOUCH_MOVE = 0x00000003,
  MULTITOUCH_CANCEL = 0x00000004
};

Framework::Framework(std::function<void()> && afterMapsLoaded) : m_work({} /* params */, false /* loadMaps */)
{
  m_work.LoadMapsAsync(std::move(afterMapsLoaded));

  m_work.GetTrafficManager().SetStateListener(bind(&Framework::TrafficStateChanged, this, _1));
  m_work.GetTransitManager().SetStateListener(bind(&Framework::TransitSchemeStateChanged, this, _1));
  m_work.GetIsolinesManager().SetStateListener(bind(&Framework::IsolinesSchemeStateChanged, this, _1));
  m_work.GetPowerManager().Subscribe(this);
}

void Framework::OnLocationError(int errorCode)
{
  m_work.OnLocationError(static_cast<location::TLocationError>(errorCode));
}

void Framework::OnLocationUpdated(location::GpsInfo const & info)
{
  m_work.OnLocationUpdate(info);
}

void Framework::OnCompassUpdated(location::CompassInfo const & info, bool forceRedraw)
{
  static double const COMPASS_THRESHOLD = math::DegToRad(1.0);

  /// @todo Do not emit compass bearing too often.
  /// Need to make more experiments in future.
  if (forceRedraw || fabs(ang::GetShortestDistance(m_lastCompass, info.m_bearing)) >= COMPASS_THRESHOLD)
  {
    m_lastCompass = info.m_bearing;
    m_work.OnCompassUpdate(info);
  }
}

void Framework::MyPositionModeChanged(location::EMyPositionMode mode, bool routingActive)
{
  if (m_myPositionModeSignal)
    m_myPositionModeSignal(mode, routingActive);
}

void Framework::TrafficStateChanged(TrafficManager::TrafficState state)
{
  if (m_onTrafficStateChangedFn)
    m_onTrafficStateChangedFn(state);
}

void Framework::TransitSchemeStateChanged(TransitReadManager::TransitSchemeState state)
{
  if (m_onTransitStateChangedFn)
    m_onTransitStateChangedFn(state);
}

void Framework::IsolinesSchemeStateChanged(IsolinesManager::IsolinesState state)
{
  if (m_onIsolinesStateChangedFn)
    m_onIsolinesStateChangedFn(state);
}

bool Framework::DestroySurfaceOnDetach()
{
  if (m_vulkanContextFactory)
    return false;
  return true;
}

bool Framework::CreateDrapeEngine(JNIEnv * env, jobject jSurface, int densityDpi, bool firstLaunch,
                                  bool launchByDeepLink, uint32_t appVersionCode, bool isCustomROM)
{
  // Vulkan is supported only since Android 8.0, because some Android devices with Android 7.x
  // have fatal driver issue, which can lead to process termination and whole OS destabilization.
  int constexpr kMinSdkVersionForVulkan = 26;
  int const sdkVersion = android_get_device_api_level();
  LOG(LINFO, ("Android SDK version in the Drape Engine:", sdkVersion));
  auto const vulkanForbidden =
      sdkVersion < kMinSdkVersionForVulkan || dp::SupportManager::Instance().IsVulkanForbidden();
  if (vulkanForbidden)
    LOG(LWARNING, ("Vulkan API is forbidden on this device."));

  m_vulkanContextFactory.reset();
  m_oglContextFactory.reset();
  ::Framework::DrapeCreationParams p;

  if (m_work.LoadPreferredGraphicsAPI() == dp::ApiVersion::Vulkan && !vulkanForbidden)
  {
    auto vkFactory = make_unique_dp<AndroidVulkanContextFactory>(appVersionCode, sdkVersion, isCustomROM);
    if (!vkFactory->IsVulkanSupported())
    {
      LOG(LWARNING, ("Vulkan API is not supported."));
    }
    else
    {
      vkFactory->SetSurface(env, jSurface);
      if (!vkFactory->IsValid())
      {
        LOG(LWARNING, ("Invalid Vulkan API context."));
      }
      else
      {
        p.m_apiVersion = dp::ApiVersion::Vulkan;
        p.m_surfaceWidth = vkFactory->GetWidth();
        p.m_surfaceHeight = vkFactory->GetHeight();

        m_vulkanContextFactory = std::move(vkFactory);
      }
    }
  }

  if (!m_vulkanContextFactory)
  {
    auto oglFactory = make_unique_dp<AndroidOGLContextFactory>(env, jSurface);
    if (!oglFactory->IsValid())
    {
      LOG(LWARNING, ("Invalid GL context."));
      return false;
    }
    p.m_apiVersion = dp::ApiVersion::OpenGLES3;
    p.m_surfaceWidth = oglFactory->GetWidth();
    p.m_surfaceHeight = oglFactory->GetHeight();

    m_oglContextFactory = make_unique_dp<dp::ThreadSafeFactory>(oglFactory.release());
  }

  p.m_visualScale = static_cast<float>(dp::VisualScale(densityDpi));
  // Drape doesn't care about Editor vs Api mode differences.
  p.m_isChoosePositionMode = m_isChoosePositionMode != ChoosePositionMode::None;
  p.m_hints.m_isFirstLaunch = firstLaunch;
  p.m_hints.m_isLaunchByDeepLink = launchByDeepLink;
  ASSERT(!m_guiPositions.empty(), ("GUI elements must be set-up before engine is created"));
  p.m_widgetsInitInfo = m_guiPositions;

  m_work.SetMyPositionModeListener(bind(&Framework::MyPositionModeChanged, this, _1, _2));

  if (m_vulkanContextFactory)
    m_work.CreateDrapeEngine(make_ref(m_vulkanContextFactory), std::move(p));
  else
    m_work.CreateDrapeEngine(make_ref(m_oglContextFactory), std::move(p));
  m_work.EnterForeground();

  return true;
}

bool Framework::IsDrapeEngineCreated() const
{
  return m_work.IsDrapeEngineCreated();
}

void Framework::UpdateDpi(int dpi)
{
  ASSERT_GREATER(dpi, 0, ());
  m_work.UpdateVisualScale(dp::VisualScale(dpi));
}

void Framework::Resize(JNIEnv * env, jobject jSurface, int w, int h)
{
  if (m_vulkanContextFactory)
  {
    auto vulkanContextFactory = CastFactory(m_vulkanContextFactory);
    if (vulkanContextFactory->GetWidth() != w || vulkanContextFactory->GetHeight() != h)
    {
      m_vulkanContextFactory->SetPresentAvailable(false);
      m_work.SetRenderingDisabled(false /* destroySurface */);

      vulkanContextFactory->ChangeSurface(env, jSurface, w, h);

      vulkanContextFactory->SetPresentAvailable(true);
      m_work.SetRenderingEnabled();
    }
  }
  else
  {
    m_oglContextFactory->CastFactory<AndroidOGLContextFactory>()->UpdateSurfaceSize(w, h);
  }
  m_work.OnSize(w, h);
}

void Framework::DetachSurface(bool destroySurface)
{
  LOG(LINFO, ("Detach surface started. destroySurface =", destroySurface));
  if (m_vulkanContextFactory)
  {
    m_vulkanContextFactory->SetPresentAvailable(false);
  }
  else
  {
    ASSERT(m_oglContextFactory != nullptr, ());
    m_oglContextFactory->SetPresentAvailable(false);
  }

  if (destroySurface)
  {
    LOG(LINFO, ("Destroy surface."));
    m_isSurfaceDestroyed = true;
    m_work.OnDestroySurface();
  }

  if (m_vulkanContextFactory)
  {
    // With Vulkan we don't need to recreate all graphics resources,
    // we have to destroy only resources bound with surface (swapchains,
    // image views, framebuffers and command buffers). All these resources will be
    // destroyed in ResetSurface().
    m_work.SetRenderingDisabled(false /* destroySurface */);

    // Allow pipeline dump only on enter background.
    CastFactory(m_vulkanContextFactory)->ResetSurface(destroySurface /* allowPipelineDump */);
  }
  else
  {
    m_work.SetRenderingDisabled(destroySurface);
    auto factory = m_oglContextFactory->CastFactory<AndroidOGLContextFactory>();
    factory->ResetSurface();
  }
  LOG(LINFO, ("Detach surface finished."));
}

bool Framework::AttachSurface(JNIEnv * env, jobject jSurface)
{
  LOG(LINFO, ("Attach surface started."));

  int w = 0, h = 0;
  if (m_vulkanContextFactory)
  {
    auto factory = CastFactory(m_vulkanContextFactory);
    factory->SetSurface(env, jSurface);
    if (!factory->IsValid())
    {
      LOG(LWARNING, ("Invalid Vulkan API context."));
      return false;
    }
    w = factory->GetWidth();
    h = factory->GetHeight();
  }
  else
  {
    ASSERT(m_oglContextFactory != nullptr, ());
    auto factory = m_oglContextFactory->CastFactory<AndroidOGLContextFactory>();
    factory->SetSurface(env, jSurface);
    if (!factory->IsValid())
    {
      LOG(LWARNING, ("Invalid GL context."));
      return false;
    }
    w = factory->GetWidth();
    h = factory->GetHeight();
  }

  ASSERT(!m_guiPositions.empty(), ("GUI elements must be set-up before engine is created"));

  if (m_vulkanContextFactory)
  {
    m_vulkanContextFactory->SetPresentAvailable(true);
    m_work.SetRenderingEnabled();
  }
  else
  {
    m_oglContextFactory->SetPresentAvailable(true);
    m_work.SetRenderingEnabled(make_ref(m_oglContextFactory));
  }

  if (m_isSurfaceDestroyed)
  {
    LOG(LINFO, ("Recover surface, viewport size:", w, h));
    bool const recreateContextDependentResources = (m_vulkanContextFactory == nullptr);
    m_work.OnRecoverSurface(w, h, recreateContextDependentResources);
    m_isSurfaceDestroyed = false;
  }

  LOG(LINFO, ("Attach surface finished."));

  return true;
}

void Framework::PauseSurfaceRendering()
{
  if (m_vulkanContextFactory)
    m_vulkanContextFactory->SetPresentAvailable(false);
  if (m_oglContextFactory)
    m_oglContextFactory->SetPresentAvailable(false);

  LOG(LINFO, ("Pause surface rendering."));
}

void Framework::ResumeSurfaceRendering()
{
  if (m_vulkanContextFactory)
  {
    if (CastFactory(m_vulkanContextFactory)->IsValid())
      m_vulkanContextFactory->SetPresentAvailable(true);
  }
  if (m_oglContextFactory)
  {
    AndroidOGLContextFactory * factory = m_oglContextFactory->CastFactory<AndroidOGLContextFactory>();
    if (factory->IsValid())
      factory->SetPresentAvailable(true);
  }
  LOG(LINFO, ("Resume surface rendering."));
}

void Framework::SwitchToMapAppearance(MapAppearance mapAppearance)
{
  m_work.SwitchToMapAppearance(mapAppearance);
}

MapAppearance Framework::CurrentMapAppearance()
{
  return m_work.CurrentMapAppearance();
}

void Framework::SwitchToMapMode(MapMode mapMode)
{
  m_work.SwitchToMapMode(mapMode);
}

MapMode Framework::CurrentMapMode()
{
  return m_work.CurrentMapMode();
}

void Framework::SwitchToUsingVehicleStyle(bool enabled)
{
  m_work.SwitchToUsingVehicleStyle(enabled);
}

bool Framework::IsUsingVehicleStyle()
{
  return m_work.IsUsingVehicleStyle();
}

void Framework::Save3dMode(bool allow3d, bool allow3dBuildings)
{
  m_work.Save3dMode(allow3d, allow3dBuildings);
}

void Framework::Set3dMode(bool allow3d, bool allow3dBuildings)
{
  m_work.Allow3dMode(allow3d, allow3dBuildings);
}

void Framework::Get3dMode(bool & allow3d, bool & allow3dBuildings)
{
  m_work.Load3dMode(allow3d, allow3dBuildings);
}

void Framework::SetMapLanguageCode(std::string const & languageCode)
{
  m_work.SetCustomMapLanguageCode(languageCode);
}

std::string Framework::GetMapLanguageCode()
{
  return m_work.GetCustomMapLanguageCode().value_or("auto");
}

void Framework::SetChoosePositionMode(ChoosePositionMode mode, bool isBusiness, m2::PointD const * optionalPosition)
{
  m_isChoosePositionMode = mode;
  m_work.BlockTapEvents(mode != ChoosePositionMode::None);
  m_work.EnableChoosePositionMode(mode != ChoosePositionMode::None, isBusiness, optionalPosition);
}

ChoosePositionMode Framework::GetChoosePositionMode()
{
  return m_isChoosePositionMode;
}

Storage & Framework::GetStorage()
{
  return m_work.GetStorage();
}

storage::RegionalMapImportTask * Framework::RegionalMapImport(bool create)
{
  if (create && m_mapStorageMove)
    return nullptr;
  if (create && !m_regionalMapImport)
  {
    // One staged map at a time; generous hard ceiling independent of
    // provider-supplied size. Actual available space is checked separately.
    constexpr uint64_t kMaxStageBytes=64ULL*1024*1024*1024;
    m_regionalMapImport=std::make_unique<storage::RegionalMapImportTask>(GetStorage(),kMaxStageBytes);
  }
  return m_regionalMapImport.get();
}

bool Framework::MapImportBusy() const
{
  return m_regionalMapImport && m_regionalMapImport->Busy();
}

bool Framework::TryBeginMapStorageMove()
{
  if (m_mapStorageMove || MapImportBusy() || !GetStorage().TryBeginMapStorageMove())
    return false;
  m_mapStorageMove=true;
  return true;
}

void Framework::EndMapStorageMove()
{
  GetStorage().EndMapStorageMove();
  m_mapStorageMove=false;
}

DataSource const & Framework::GetDataSource()
{
  return m_work.GetDataSource();
}

void Framework::ShowNode(CountryId const & idx, bool zoomToDownloadButton)
{
  if (zoomToDownloadButton)
  {
    m2::RectD const rect = CalcLimitRect(idx, m_work.GetStorage(), m_work.GetCountryInfoGetter());
    m_work.SetViewportCenter(rect.Center(), 10);
  }
  else
  {
    m_work.ShowNode(idx);
  }
}

void Framework::Scale(double factor, m2::PointD const & pxPoint, bool isAnim)
{
  m_work.Scale(factor, pxPoint, isAnim);
}

void Framework::Scroll(double distanceX, double distanceY)
{
  m_work.Scroll(distanceX, distanceY);
}

void Framework::Touch(int action, Finger const & f1, Finger const & f2, uint8_t maskedPointer)
{
  MultiTouchAction eventType = static_cast<MultiTouchAction>(action);
  df::TouchEvent event;

  switch (eventType)
  {
  case MULTITOUCH_DOWN: event.SetTouchType(df::TouchEvent::TOUCH_DOWN); break;
  case MULTITOUCH_MOVE: event.SetTouchType(df::TouchEvent::TOUCH_MOVE); break;
  case MULTITOUCH_UP: event.SetTouchType(df::TouchEvent::TOUCH_UP); break;
  case MULTITOUCH_CANCEL: event.SetTouchType(df::TouchEvent::TOUCH_CANCEL); break;
  default: return;
  }

  df::Touch touch;
  touch.m_location = m2::PointD(f1.m_x, f1.m_y);
  touch.m_id = f1.m_id;
  event.SetFirstTouch(touch);

  touch.m_location = m2::PointD(f2.m_x, f2.m_y);
  touch.m_id = f2.m_id;
  event.SetSecondTouch(touch);

  event.SetFirstMaskedPointer(maskedPointer);
  m_work.TouchEvent(event);
}

m2::PointD Framework::GetViewportCenter() const
{
  return m_work.GetViewportCenter();
}

void Framework::AddString(string const & name, string const & value)
{
  m_work.AddString(name, value);
}

void Framework::Scale(::Framework::EScaleMode mode)
{
  m_work.Scale(mode, true);
}

void Framework::Scale(m2::PointD const & centerPt, int targetZoom, bool animate)
{
  ref_ptr<df::DrapeEngine> engine = m_work.GetDrapeEngine();
  if (engine)
    engine->SetModelViewCenter(centerPt, targetZoom, animate, false);
}

dp::TAccessibilityStableID Framework::GetAccessibilityNodeAtPoint(m2::PointD const & point)
{
  ref_ptr<df::DrapeEngine> engine = m_work.GetDrapeEngine();
  if (engine)
  {
    auto presenter = engine->GetAccessibilityPresenter();
    if (presenter)
      return (*presenter)->GetNodeAtPoint(point);
  }
  return 0;
}

// Not reentrant-safe; return value is only valid until the next call of this method.
dp::TAccessibilityStableIDContainer & Framework::GetAllAccessibilityNodes()
{
  m_allAccessibilityNodes.clear();

  ref_ptr<df::DrapeEngine> engine = m_work.GetDrapeEngine();
  if (engine)
  {
    auto presenter = engine->GetAccessibilityPresenter();
    if (presenter)
      (*presenter)->GetAllNodes(m_allAccessibilityNodes);
  }
  return m_allAccessibilityNodes;
}

// Not async-safe; return value is only valid until control of the thread is yielded.
// Make a copy if you want to store it.
std::optional<ref_ptr<dp::AccessibilityNodeContext>> Framework::GetAccessibilityNodeContext(
    dp::TAccessibilityStableID id)
{
  ref_ptr<df::DrapeEngine> engine = m_work.GetDrapeEngine();
  if (engine)
  {
    auto presenter = engine->GetAccessibilityPresenter();
    if (presenter)
    {
      auto overlay = (*presenter)->GetNode(id);
      if (overlay)
        return overlay;
    }
  }
  return {};
}

bool Framework::SetAccessibilityUpdateCallback(std::optional<dp::AccessibilityPresenter::TUpdateCallback> const & cb)
{
  ref_ptr<df::DrapeEngine> engine = m_work.GetDrapeEngine();
  if (engine)
  {
    auto presenter = engine->GetAccessibilityPresenter();

    if (static_cast<bool>(presenter) != static_cast<bool>(cb))
    {
      std::optional<drape_ptr<dp::AccessibilityPresenter>> new_presenter;
      if (cb)
        new_presenter = make_unique_dp<dp::AccessibilityPresenter>();
      else
        new_presenter = {};
      engine->SetAccessibilityPresenter(std::move(new_presenter));
      presenter = engine->GetAccessibilityPresenter();
    }

    if (presenter)
    {
      (*presenter)->SetUpdateCallback(cb);
      return true;
    }
  }
  return !cb;
}

void Framework::SetAccessibilityFreezeFrame(bool freeze)
{
  // we could just freeze the accessibility presenter, but better to freeze the whole drape engine so that the screen aligns
  // (e.g. for low vision users who still use sight during touch exploration)
  if (freeze)
    m_work.SetRenderingDisabled(false /* destroySurface */);
  else
    m_work.SetRenderingEnabled();
}

::Framework * Framework::NativeFramework()
{
  return &m_work;
}

bool Framework::Search(search::EverywhereSearchParams const & params)
{
  m_searchQuery = params.m_query;
  return m_work.GetSearchAPI().SearchEverywhere(params);
}

void Framework::AddLocalMaps()
{
  m_work.RegisterAllMaps();
}

void Framework::RemoveLocalMaps()
{
  m_work.DeregisterAllMaps();
}

void Framework::ReloadWorldMaps()
{
  /// @todo Can invent more optimal routine to remove/add World files only.
  RemoveLocalMaps();
  AddLocalMaps();
}

void Framework::ReplaceBookmark(kml::MarkId markId, kml::BookmarkData & bm)
{
  m_work.GetBookmarkManager().GetEditSession().UpdateBookmark(markId, bm);
}

void Framework::ReplaceTrack(kml::TrackId trackId, kml::TrackData & trackData)
{
  m_work.GetBookmarkManager().GetEditSession().UpdateTrack(trackId, trackData);
}

void Framework::ChangeTrackColor(kml::TrackId trackId, dp::Color color)
{
  m_work.GetBookmarkManager().GetEditSession().ChangeTrackColor(trackId, color);
}

void Framework::MoveBookmark(kml::MarkId markId, kml::MarkGroupId curCat, kml::MarkGroupId newCat)
{
  m_work.GetBookmarkManager().GetEditSession().MoveBookmark(markId, curCat, newCat);
}

void Framework::MoveTrack(kml::TrackId trackId, kml::MarkGroupId curCat, kml::MarkGroupId newCat)
{
  m_work.GetBookmarkManager().GetEditSession().MoveTrack(trackId, curCat, newCat);
}

void Framework::ExecuteMapApiRequest()
{
  return m_work.ExecuteMapApiRequest();
}

void Framework::DeactivatePopup()
{
  m_work.DeactivateMapSelection();
}

void Framework::DeactivateMapSelectionCircle(bool restoreViewport)
{
  m_work.DeactivateMapSelectionCircle(restoreViewport);
}

/*
string Framework::GetOutdatedCountriesString()
{
  vector<Country const *> countries;
  class Storage const & storage = GetStorage();
  storage.GetOutdatedCountries(countries);

  string res;
  NodeAttrs attrs;

  for (size_t i = 0; i < countries.size(); ++i)
  {
    storage.GetNodeAttrs(countries[i]->Name(), attrs);

    if (i > 0)
      res += ", ";

    res += attrs.m_nodeLocalName;
  }

  return res;
}
*/

void Framework::SetTrafficStateListener(TrafficManager::TrafficStateChangedFn const & fn)
{
  m_onTrafficStateChangedFn = fn;
}

void Framework::SetTransitSchemeListener(TransitReadManager::TransitStateChangedFn const & function)
{
  m_onTransitStateChangedFn = function;
}

void Framework::SetIsolinesListener(IsolinesManager::IsolinesStateChangedFn const & function)
{
  m_onIsolinesStateChangedFn = function;
}

bool Framework::IsTrafficEnabled()
{
  return NativeFramework()->DrivingMapModeHasTraffic();
}

void Framework::EnableTraffic()
{
  NativeFramework()->DrivingMapModeSetTraffic(true);
}

void Framework::DisableTraffic()
{
  NativeFramework()->DrivingMapModeSetTraffic(false);
}

void Framework::SetMyPositionModeListener(location::TMyPositionModeChanged const & fn)
{
  m_myPositionModeSignal = fn;
}

location::EMyPositionMode Framework::GetMyPositionMode() const
{
  // No need in assertion here, return location::PendingPosition if no engine created.
  // ASSERT(IsDrapeEngineCreated(), ());

  return m_work.GetMyPositionMode();
}

void Framework::SwitchMyPositionNextMode()
{
  ASSERT(IsDrapeEngineCreated(), ());
  m_work.SwitchMyPositionNextMode();
}

void Framework::StartPendingPositionMode()
{
  ASSERT(IsDrapeEngineCreated(), ());
  m_work.StartPendingPositionMode();
}

void Framework::SetupWidget(gui::EWidget widget, float x, float y, dp::Anchor anchor)
{
  m_guiPositions[widget] = gui::Position(m2::PointF(x, y), anchor);
}

void Framework::UpdateMyPositionRoutingOffset(int offsetY)
{
  NativeFramework()->UpdateMyPositionRoutingOffset(false, offsetY);
}

void Framework::SetCarNavigationView (bool enabled)
{
  NativeFramework()->SetCarNavigationView(enabled);
}

void Framework::ApplyWidgets()
{
  gui::TWidgetsLayoutInfo layout;
  for (auto const & widget : m_guiPositions)
    layout[widget.first] = widget.second.m_pixelPivot;

  m_work.SetWidgetLayout(std::move(layout));
}

void Framework::CleanWidgets()
{
  m_guiPositions.clear();
}

void Framework::SetupMeasurementSystem()
{
  m_work.SetupMeasurementSystem();
}

place_page::Info & Framework::GetPlacePageInfo()
{
  return m_work.GetCurrentPlacePageInfo();
}

osm::MapObject Framework::GetMapObjectByID(FeatureID const & featureId) const
{
  return m_work.GetMapObjectByID(featureId);
}

bool Framework::IsAutoRetryDownloadFailed()
{
  return m_work.GetDownloadingPolicy().IsAutoRetryDownloadFailed();
}

bool Framework::IsDownloadOn3gEnabled()
{
  return m_work.GetDownloadingPolicy().IsCellularDownloadEnabled();
}

void Framework::EnableDownloadOn3g()
{
  m_work.GetDownloadingPolicy().EnableCellularDownload(true);
}

/*
int Framework::ToDoAfterUpdate() const
{
  return (int) m_work.ToDoAfterUpdate();
}
*/

void Framework::OnPowerFacilityChanged(power_management::Facility const facility, bool enabled)
{
  // Dummy
  // TODO: provide information for UI Properties.
}

void Framework::OnPowerSchemeChanged(power_management::Scheme const actualScheme)
{
  // Dummy
  // TODO: provide information for UI Properties.
}

FeatureID Framework::BuildFeatureId(JNIEnv * env, jobject featureId)
{
  static FeatureIdBuilder const builder(env);

  return builder.Build(env, featureId);
}
}  // namespace android

//============ GLUE CODE for app.organicmaps.Framework class =============//
/*            ____
 *          _ |||| _
 *          \\    //
 *           \\  //
 *            \\//
 *             \/
 */

// The wire phase/mode/action numbers are explicit, independent of future enum changes.
static std::optional<routing::MixedJourney::Token> CheckedJourneyToken(jlong id, jlong attempt, jint step)
{
  if (id <= 0 || attempt < 0 || step < 0)
    return std::nullopt;
  routing::MixedJourney::Token token{static_cast<uint64_t>(id), static_cast<uint64_t>(attempt),
                                     static_cast<size_t>(step)};
  auto const * journey = frm()->GetRoutingManager().GetMixedJourney();
  if (!journey || !(journey->GetStep().m_token == token))
    return std::nullopt;
  return token;
}

static bool ValidJourneyFix(double lat, double lon, double accuracy)
{
  return std::isfinite(lat) && std::isfinite(lon) && std::isfinite(accuracy) &&
      std::abs(lat) <= mercator::YToLat(mercator::Bounds::kMaxY) && mercator::ValidLon(lon) &&
      accuracy >= 0.0 && accuracy <= 100.0;
}

namespace
{
// Access only from Android's main thread. The actual DEM worker receives
// an immutable ticket via Java and never touches the driver or Drape.
terrain::MapTileDriver g_terrainDriver;
terrain::MapTileDriver g_viewshedDriver;
std::uint64_t g_contourRevision=0;
constexpr int kTerrainPreviewSide=128;
template<class F> void TerrainOwnerCall(JNIEnv * env,F && fn)
{
  try { fn(); }
  catch(...)
  {
    if(!env->ExceptionCheck())
    {
      auto cls=env->FindClass("java/lang/IllegalStateException");
      if(cls) { env->ThrowNew(cls,"Terrain render owner failed");env->DeleteLocalRef(cls); }
    }
  }
}
}

extern "C"
{
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeTerrainUpdate(
    JNIEnv * env,jclass,jlong source,jint layer,jfloat opacity,jlong solarUtcMs)
{
  TerrainOwnerCall(env,[&] {
    if(source<0 || layer<0 || layer>4 || !terrain::IsMapRasterLayer(static_cast<terrain::MapRasterLayer>(layer)))
      throw std::invalid_argument("Terrain owner input");
    auto engine=g_framework?frm()->GetDrapeEngine():ref_ptr<df::DrapeEngine>{};
    terrain::MapTileStyle style{kTerrainPreviewSide,static_cast<terrain::MapRasterLayer>(layer),315,45,solarUtcMs};
    terrain::MapViewportSelection selection;
    if(engine && source!=0) selection=engine->GetTerrainViewport().selection;
    g_terrainDriver.Update(engine?static_cast<std::uint64_t>(source):0,style,opacity,selection);
    if(engine)
    {
      auto frame=g_terrainDriver.TakeFrame();
      if(frame) engine->SetTerrainRasterFrame(std::move(*frame));
    }
  });
}
JNIEXPORT jintArray JNICALL Java_app_organicmaps_sdk_Framework_nativeTerrainViewport(JNIEnv * env,jclass)
{
  jintArray result=nullptr;
  TerrainOwnerCall(env,[&] {
    auto engine=g_framework?frm()->GetDrapeEngine():ref_ptr<df::DrapeEngine>{};
    std::vector<jint> data;
    if(engine)
    {
      auto keys=engine->GetTerrainViewport().selection.keys;
      // Stable set comparison: movement within the same tile set does
      // not invalidate an expensive vector frame merely by reordering.
      std::sort(keys.begin(),keys.end());
      for(auto key:keys) data.insert(data.end(),{key.zoom,key.x,key.y});
    }
    result=env->NewIntArray(static_cast<jsize>(data.size()));
    if(result && !data.empty()) env->SetIntArrayRegion(result,0,static_cast<jsize>(data.size()),data.data());
  });
  return result;
}
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeTerrainContours(
    JNIEnv * env,jclass,jdoubleArray packet,jboolean dark)
{
  TerrainOwnerCall(env,[&] {
    auto engine=g_framework?frm()->GetDrapeEngine():ref_ptr<df::DrapeEngine>{};
    if(!engine) return;
    std::shared_ptr<terrain::MapContourFrame const> frame;
    if(packet)
    {
      auto const length=env->GetArrayLength(packet);
      if(length<6 || static_cast<std::size_t>(length)>terrain::kMaxContourPacket)
        throw std::invalid_argument("Contour packet size");
      std::vector<double> data(static_cast<std::size_t>(length));
      env->GetDoubleArrayRegion(packet,0,length,data.data());
      if(env->ExceptionCheck()) return;
      frame=std::make_shared<terrain::MapContourFrame const>(terrain::DecodeMapContourFrame(data));
    }
    if(g_contourRevision==std::numeric_limits<std::uint64_t>::max())
      throw std::overflow_error("Contour revision");
    engine->SetTerrainContourFrame(++g_contourRevision,std::move(frame),dark==JNI_TRUE);
  });
}
static jlongArray NextTerrainTile(JNIEnv * env,terrain::MapTileDriver & driver)
{
  jlongArray result=nullptr;
  TerrainOwnerCall(env,[&] {
    auto job=driver.Next();
    if(!job) return;
    if(job->ticket>static_cast<std::uint64_t>(std::numeric_limits<jlong>::max()))
    { driver.Complete(job->ticket,{});throw std::overflow_error("Terrain ticket"); }
    jlong const data[]{static_cast<jlong>(job->ticket),job->key.zoom,job->key.x,job->key.y,job->style.side,job->style.solarUtcMs};
    result=env->NewLongArray(6);
    if(result) env->SetLongArrayRegion(result,0,6,data);
    if(!result || env->ExceptionCheck()) driver.Complete(job->ticket,{});
  });
  return result;
}
static void CompleteTerrainTile(JNIEnv * env,terrain::MapTileDriver & driver,jlong ticket,jintArray argb)
{
  TerrainOwnerCall(env,[&] {
    if(ticket<=0) throw std::invalid_argument("Terrain ticket");
    auto const id=static_cast<std::uint64_t>(ticket);
    if(!driver.Wants(id) || !argb)
    { driver.Complete(id,{});return; }
    if(env->GetArrayLength(argb)!=kTerrainPreviewSide*kTerrainPreviewSide)
    { driver.Complete(id,{});throw std::invalid_argument("Terrain texture size"); }
    try
    {
      std::vector<jint> data(kTerrainPreviewSide*kTerrainPreviewSide);
      env->GetIntArrayRegion(argb,0,static_cast<jsize>(data.size()),data.data());
      if(env->ExceptionCheck()) { driver.Complete(id,{});return; }
      terrain::MapTileImage image;
      image.argb.reserve(data.size());
      for(auto value:data) image.argb.push_back(std::bit_cast<std::uint32_t>(value));
      driver.Complete(id,std::move(image));
    }
    catch(...) { driver.Complete(id,{});throw; }
  });
}

JNIEXPORT jlongArray JNICALL Java_app_organicmaps_sdk_Framework_nativeTerrainNext(JNIEnv * env,jclass)
{ return NextTerrainTile(env,g_terrainDriver); }
JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeTerrainWants(JNIEnv *,jclass,jlong ticket)
{ return ticket>0 && g_terrainDriver.Wants(static_cast<std::uint64_t>(ticket))?JNI_TRUE:JNI_FALSE; }
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeTerrainComplete(
    JNIEnv * env,jclass,jlong ticket,jintArray argb)
{ CompleteTerrainTile(env,g_terrainDriver,ticket,argb); }

// Independent generation, tickets and frame revisions; no shared texture
// cache or state with slope/aspect/hillshade. All calls are owner-thread only.
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeViewshedUpdate(
    JNIEnv * env,jclass,jlong generation,jfloat opacity)
{
  TerrainOwnerCall(env,[&] {
    if(generation<0) throw std::invalid_argument("Viewshed generation");
    auto engine=g_framework?frm()->GetDrapeEngine():ref_ptr<df::DrapeEngine>{};
    terrain::MapTileStyle const style{kTerrainPreviewSide,terrain::MapRasterLayer::Hillshade,315,45};
    terrain::MapViewportSelection selection;
    if(engine && generation!=0) selection=engine->GetTerrainViewport().selection;
    g_viewshedDriver.Update(engine?static_cast<std::uint64_t>(generation):0,style,opacity,selection);
    if(engine)
    {
      auto frame=g_viewshedDriver.TakeFrame();
      if(frame) engine->SetTerrainRasterFrame(std::move(*frame),true);
    }
  });
}
JNIEXPORT jlongArray JNICALL Java_app_organicmaps_sdk_Framework_nativeViewshedNext(JNIEnv * env,jclass)
{ return NextTerrainTile(env,g_viewshedDriver); }
JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeViewshedWants(JNIEnv *,jclass,jlong ticket)
{ return ticket>0 && g_viewshedDriver.Wants(static_cast<std::uint64_t>(ticket))?JNI_TRUE:JNI_FALSE; }
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeViewshedComplete(
    JNIEnv * env,jclass,jlong ticket,jintArray argb)
{ CompleteTerrainTile(env,g_viewshedDriver,ticket,argb); }

void CallRoutingListener(shared_ptr<jobject> listener, int errorCode, storage::CountriesSet const & absentMaps)
{
  JNIEnv * env = jni::GetEnv();
  jmethodID const method = jni::GetMethodID(env, *listener, "onRoutingEvent", "(I[Ljava/lang/String;)V");
  ASSERT(method, ());

  env->CallVoidMethod(*listener, method, errorCode,
                      jni::TScopedLocalObjectArrayRef(env, jni::ToJavaStringArray(env, absentMaps)).get());
}

void CallTurnPreviewChangedListener(shared_ptr<jobject> listener, bool isPreviewing, uint32_t segmentIndex)
{
  JNIEnv * env = jni::GetEnv();
  jmethodID const methodId = jni::GetMethodID(env, *listener, "onTurnPreviewChanged", "(ZI)V");
  env->CallVoidMethod(*listener, methodId, static_cast<jboolean>(isPreviewing), static_cast<jint>(segmentIndex));
}

void CallRouteProgressListener(shared_ptr<jobject> listener, float progress)
{
  JNIEnv * env = jni::GetEnv();
  jmethodID const methodId = jni::GetMethodID(env, *listener, "onRouteBuildingProgress", "(F)V");
  env->CallVoidMethod(*listener, methodId, progress);
}

void CallRouteRecommendationListener(shared_ptr<jobject> listener, RoutingManager::Recommendation recommendation)
{
  JNIEnv * env = jni::GetEnv();
  jmethodID const methodId =
      jni::GetMethodID(env, *listener, "onRecommend", "(Lapp/organicmaps/sdk/routing/RouteRecommendationType;)V");
  env->CallVoidMethod(*listener, methodId, GetRouteRecommendationType(env, recommendation));
}

void CallSetRoutingLoadPointsListener(shared_ptr<jobject> listener, bool success)
{
  JNIEnv * env = jni::GetEnv();
  jmethodID const methodId = jni::GetMethodID(env, *listener, "onRoutePointsLoaded", "(Z)V");
  env->CallVoidMethod(*listener, methodId, static_cast<jboolean>(success));
}

RoutingManager::LoadRouteHandler g_loadRouteHandler;

/// @name JNI EXPORTS
JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetAddress(JNIEnv * env, jclass clazz, jdouble lat,
                                                                              jdouble lon)
{
  auto const info = frm()->GetAddressAtPoint(mercator::FromLatLon(lat, lon));
  return jni::ToJavaString(env, info.FormatAddress());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeClearApiPoints(JNIEnv * env, jclass clazz)
{
  frm()->GetBookmarkManager().GetEditSession().ClearGroup(UserMark::Type::API);
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeParseAndSetApiUrl(JNIEnv * env, jclass clazz,
                                                                                  jstring url)
{
  return static_cast<jint>(frm()->ParseAndSetApiURL(jni::ToNativeString(env, url)));
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeGetParsedRoutingData(JNIEnv * env, jclass clazz)
{
  using namespace url_scheme;
  static jclass const pointClazz = jni::GetGlobalClassRef(env, "app/organicmaps/sdk/api/RoutePoint");
  // Java signature : RoutePoint(double lat, double lon, String name)
  static jmethodID const pointConstructor = jni::GetConstructorID(env, pointClazz, "(DDLjava/lang/String;)V");

  static jclass const routeDataClazz = jni::GetGlobalClassRef(env, "app/organicmaps/sdk/api/ParsedRoutingData");
  // Java signature : ParsedRoutingData(RoutePoint[] points, int routerType) {
  static jmethodID const routeDataConstructor =
      jni::GetConstructorID(env, routeDataClazz, "([Lapp/organicmaps/sdk/api/RoutePoint;I)V");

  auto const & routingData = frm()->GetParsedRoutingData();
  jobjectArray points =
      jni::ToJavaArray(env, pointClazz, routingData.m_points, [](JNIEnv * env, RoutePoint const & point)
  {
    jni::TScopedLocalRef const name(env, jni::ToJavaString(env, point.m_name));
    return env->NewObject(pointClazz, pointConstructor, mercator::YToLat(point.m_org.y),
                          mercator::XToLon(point.m_org.x), name.get());
  });

  return env->NewObject(routeDataClazz, routeDataConstructor, points, routingData.m_type);
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeGetParsedSearchRequest(JNIEnv * env, jclass clazz)
{
  using namespace url_scheme;
  static jclass const cl = jni::GetGlobalClassRef(env, "app/organicmaps/sdk/api/ParsedSearchRequest");
  // Java signature : ParsedSearchRequest(String query, String locale, double lat, double lon, boolean isSearchOnMap)
  static jmethodID const ctor = jni::GetConstructorID(env, cl, "(Ljava/lang/String;Ljava/lang/String;DDZ)V");
  auto const & r = frm()->GetParsedSearchRequest();
  ms::LatLon const center = frm()->GetParsedCenterLatLon();
  return env->NewObject(cl, ctor, jni::ToJavaString(env, r.m_query), jni::ToJavaString(env, r.m_locale), center.m_lat,
                        center.m_lon, r.m_isSearchOnMap);
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetParsedAppName(JNIEnv * env, jclass)
{
  std::string const & appName = frm()->GetParsedAppName();
  return (appName.empty()) ? nullptr : jni::ToJavaString(env, appName);
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetParsedOAuth2Code(JNIEnv * env, jclass)
{
  std::string const & code = frm()->GetParsedOAuth2Code();
  return jni::ToJavaString(env, code);
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetParsedBackUrl(JNIEnv * env, jclass)
{
  std::string const & backUrl = frm()->GetParsedBackUrl();
  return (backUrl.empty()) ? nullptr : jni::ToJavaString(env, backUrl);
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetParsedCenterLatLon(JNIEnv * env, jclass)
{
  ms::LatLon const center = frm()->GetParsedCenterLatLon();
  if (!center.IsValid())
    return nullptr;

  double latlon[] = {center.m_lat, center.m_lon};
  jdoubleArray jLatLon = env->NewDoubleArray(2);
  env->SetDoubleArrayRegion(jLatLon, 0, 2, latlon);

  return jLatLon;
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativePlacePageActivationListener(JNIEnv * env, jclass,
                                                                                            jobject jListener)
{
  LOG(LINFO, ("Set global map object listener"));
  g_placePageActivationListener = env->NewGlobalRef(jListener);
  // void onPlacePageActivated(MapObject object);
  jmethodID const activatedId = jni::GetMethodID(env, g_placePageActivationListener, "onPlacePageActivated",
                                                 "(Lapp/organicmaps/sdk/widget/placepage/PlacePageData;)V");
  // void onPlacePageDeactivated();
  jmethodID const deactivateId = jni::GetMethodID(env, g_placePageActivationListener, "onPlacePageDeactivated", "()V");
  // void onPlacePageDeactivated();
  jmethodID const switchFullscreenId =
      jni::GetMethodID(env, g_placePageActivationListener, "onSwitchFullScreenMode", "()V");
  auto const fillPlacePage = [activatedId]()
  {
    JNIEnv * env = jni::GetEnv();
    auto const & info = frm()->GetCurrentPlacePageInfo();
    jni::TScopedLocalRef placePageDataRef(env, nullptr);
    placePageDataRef.reset(usermark_helper::CreateMapObject(env, info));
    env->CallVoidMethod(g_placePageActivationListener, activatedId, placePageDataRef.get());
  };
  auto const closePlacePage = [deactivateId]()
  {
    JNIEnv * env = jni::GetEnv();
    env->CallVoidMethod(g_placePageActivationListener, deactivateId);
  };
  auto const switchFullscreen = [switchFullscreenId]()
  {
    JNIEnv * env = jni::GetEnv();
    env->CallVoidMethod(g_placePageActivationListener, switchFullscreenId);
  };

  frm()->SetPlacePageListeners(fillPlacePage, closePlacePage, fillPlacePage, switchFullscreen);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRemovePlacePageActivationListener(JNIEnv * env, jclass,
                                                                                                  jobject jListener)
{
  if (g_placePageActivationListener == nullptr)
    return;

  if (!env->IsSameObject(g_placePageActivationListener, jListener))
    return;

  frm()->SetPlacePageListeners({} /* onOpen */, {} /* onClose */, {} /* onUpdate */, {} /* onSwitchFullScreen */);
  LOG(LINFO, ("Remove global map object listener"));
  env->DeleteGlobalRef(g_placePageActivationListener);
  g_placePageActivationListener = nullptr;
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetGe0Url(JNIEnv * env, jclass, jdouble lat,
                                                                             jdouble lon, jdouble zoomLevel,
                                                                             jstring name)
{
  ::Framework * fr = frm();
  double const scale = (zoomLevel > 0 ? zoomLevel : fr->GetDrawScale());
  string const url = fr->CodeGe0url(lat, lon, scale, jni::ToNativeString(env, name));
  return jni::ToJavaString(env, url);
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetHttpGe0Url(JNIEnv * env, jclass, jdouble lat,
                                                                                 jdouble lon, jdouble zoomLevel,
                                                                                 jstring name)
{
  ::Framework * fr = frm();
  double const scale = (zoomLevel > 0 ? zoomLevel : fr->GetDrawScale());
  string const url = fr->CodeHttpGe0url(lat, lon, scale, jni::ToNativeString(env, name));
  return jni::ToJavaString(env, url);
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetGeoUri(JNIEnv * env, jclass, jdouble lat,
                                                                             jdouble lon, jdouble zoomLevel,
                                                                             jstring name)
{
  ::Framework * fr = frm();
  double const scale = (zoomLevel > 0 ? zoomLevel : fr->GetDrawScale());
  string const url = ge0::GenerateGeoUri(lat, lon, scale, jni::ToNativeString(env, name));
  return jni::ToJavaString(env, url);
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeGetDistanceAndAzimuth(JNIEnv * env, jclass,
                                                                                         jdouble merX, jdouble merY,
                                                                                         jdouble cLat, jdouble cLon,
                                                                                         jdouble north)
{
  platform::Distance distance;
  double azimut = -1.0;
  frm()->GetDistanceAndAzimut(m2::PointD(merX, merY), cLat, cLon, north, distance, azimut);

  static jclass const daClazz = jni::GetGlobalClassRef(env, "app/organicmaps/sdk/bookmarks/data/DistanceAndAzimut");
  // Java signature : DistanceAndAzimut(Distance distance, double azimuth)
  static jmethodID const methodID = jni::GetConstructorID(env, daClazz, "(Lapp/organicmaps/sdk/util/Distance;D)V");

  return env->NewObject(daClazz, methodID, ToJavaDistance(env, distance), static_cast<jdouble>(azimut));
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeGetDistanceAndAzimuthFromLatLon(
    JNIEnv * env, jclass clazz, jdouble lat, jdouble lon, jdouble cLat, jdouble cLon, jdouble north)
{
  double const merY = mercator::LatToY(lat);
  double const merX = mercator::LonToX(lon);
  return Java_app_organicmaps_sdk_Framework_nativeGetDistanceAndAzimuth(env, clazz, merX, merY, cLat, cLon, north);
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeFormatLatLon(JNIEnv * env, jclass, jdouble lat,
                                                                                jdouble lon, jstring name, int coordsFormat)
{
  switch (static_cast<android::CoordinatesFormat>(coordsFormat))
  {
  default:
  case android::CoordinatesFormat::LatLonDMS:  // DMS, comma separated
    return jni::ToJavaString(env, measurement_utils::FormatLatLonAsDMS(lat, lon, true /*withComma*/, 2));
  case android::CoordinatesFormat::LatLonDecimal:  // Decimal, comma separated
    return jni::ToJavaString(env, measurement_utils::FormatLatLon(lat, lon, true /* withComma */, 6));
  case android::CoordinatesFormat::OLCFull:  // Open location code, long format
    return jni::ToJavaString(env, openlocationcode::Encode({lat, lon}));
  case android::CoordinatesFormat::OSMLink:  // Link to osm.org
    return jni::ToJavaString(env, measurement_utils::FormatOsmLink(lat, lon, 14));
  case android::CoordinatesFormat::UTM:  // Universal Transverse Mercator
  {
    string utmFormat = utm_mgrs_utils::FormatUTM(lat, lon);
    if (!utmFormat.empty())
      return jni::ToJavaString(env, utmFormat);
    else
      return nullptr;
  }
  case android::CoordinatesFormat::MGRS:  // Military Grid Reference System
  {
    string mgrsFormat = utm_mgrs_utils::FormatMGRS(lat, lon, 5);
    if (!mgrsFormat.empty())
      return jni::ToJavaString(env, mgrsFormat);
    else
      return nullptr;
  }
  case android::CoordinatesFormat::CoMapsLink:  // Link to comaps.at
    return jni::ToJavaString(env, frm()->CodeHttpGe0url(lat, lon, frm()->GetDrawScale(), jni::ToNativeString(env, name)));
  }
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeFormatAltitude(JNIEnv * env, jclass, jdouble alt)
{
  return jni::ToJavaString(env, platform::Distance::FormatAltitude(alt));
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeFormatSpeed(JNIEnv * env, jclass, jdouble speed)
{
  auto const units = measurement_utils::GetMeasurementUnits();
  return jni::ToJavaString(
      env, measurement_utils::FormatSpeedNumeric(speed, units) + " " + platform::GetLocalizedSpeedUnits(units));
}

/*
JNIEXPORT jobject JNICALL
Java_app_organicmaps_sdk_Framework_nativeGetOutdatedCountriesString(JNIEnv * env, jclass)
{
  return jni::ToJavaString(env, g_framework->GetOutdatedCountriesString());
}

JNIEXPORT jobjectArray JNICALL
Java_app_organicmaps_sdk_Framework_nativeGetOutdatedCountries(JNIEnv * env, jclass)
{
  vector<Country const *> countries;
  Storage const & storage = g_framework->GetStorage();
  storage.GetOutdatedCountries(countries);

  vector<string> ids;
  for (auto country : countries)
    ids.push_back(country->Name());

  return jni::ToJavaStringArray(env, ids);
}

JNIEXPORT jint JNICALL
Java_app_organicmaps_sdk_Framework_nativeToDoAfterUpdate(JNIEnv * env, jclass)
{
  return g_framework->ToDoAfterUpdate();
}

JNIEXPORT jboolean JNICALL
Java_app_organicmaps_sdk_Framework_nativeIsDataVersionChanged(JNIEnv * env, jclass)
{
  return frm()->IsDataVersionUpdated() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_app_organicmaps_sdk_Framework_nativeUpdateSavedDataVersion(JNIEnv * env, jclass)
{
  frm()->UpdateSavedDataVersion();
}
*/

JNIEXPORT jlong JNICALL Java_app_organicmaps_sdk_Framework_nativeGetDataVersion(JNIEnv * env, jclass)
{
  return frm()->GetCurrentDataVersion();
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeGetDrawScale(JNIEnv * env, jclass)
{
  return static_cast<jint>(frm()->GetDrawScale());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativePokeSearchInViewport(JNIEnv * env, jclass)
{
  frm()->GetSearchAPI().PokeSearchInViewport();
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetScreenRectCenter(JNIEnv * env, jclass)
{
  m2::PointD const center = frm()->GetViewportCenter();

  double latlon[] = {mercator::YToLat(center.y), mercator::XToLon(center.x)};
  jdoubleArray jLatLon = env->NewDoubleArray(2);
  env->SetDoubleArrayRegion(jLatLon, 0, 2, latlon);

  return jLatLon;
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetLatLonAtScreenPixel(
    JNIEnv * env, jclass, jdouble x, jdouble y)
{
  auto const center = frm()->P3dtoG(m2::PointD(x, y));
  jdouble const latlon[] = {mercator::YToLat(center.y), mercator::XToLon(center.x)};
  jdoubleArray result = env->NewDoubleArray(2);
  if (result != nullptr)
    env->SetDoubleArrayRegion(result, 0, 2, latlon);
  return result;
}

JNIEXPORT jlongArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetDownloadedCoverageDiagnostics(
    JNIEnv * env, jclass)
{
  auto const & stats = df::g_downloadedCoverageDiagnostics;
  jlong const values[] = {static_cast<jlong>(stats.m_installedRegions.load()),
    static_cast<jlong>(stats.m_tileRequests.load()), static_cast<jlong>(stats.m_matchingRegions.load()),
    static_cast<jlong>(stats.m_sourceTriangles.load()), static_cast<jlong>(stats.m_clippedTriangles.load()),
    static_cast<jlong>(stats.m_shapesQueued.load()), static_cast<jlong>(stats.m_bucketsUploaded.load()),
    static_cast<jlong>(stats.m_visibleGroups.load()), static_cast<jlong>(stats.m_zoom.load())};
  jlongArray result = env->NewLongArray(9);
  if (result != nullptr)
    env->SetLongArrayRegion(result, 0, 9, values);
  return result;
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetDownloadedAreasEnabled(
    JNIEnv *, jclass, jboolean enabled)
{
  frm()->SetDownloadedAreasEnabled(enabled);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetDownloadedAreasMaxZoom(
    JNIEnv *, jclass, jint zoom)
{
  frm()->SetDownloadedAreasMaxZoom(zoom);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRestoreDownloadQueue(JNIEnv * env, jclass)
{
  frm()->GetStorage().RestoreDownloadQueue();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeShowTrackRect(JNIEnv * env, jclass, jlong track)
{
  frm()->ShowTrack(static_cast<kml::TrackId>(track));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSaveRoute(JNIEnv *, jclass)
{
  frm()->SaveRoute();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetAutoReroute(JNIEnv * env, jclass,
                                                                               jboolean autoReroute)
{
  frm()->GetRoutingManager().SetAutoReroute(static_cast<bool>(autoReroute));
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeAutoReroute(JNIEnv * env, jclass)
{
  return static_cast<jboolean>(frm()->GetRoutingManager().AutoReroute());
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetBookmarkDir(JNIEnv * env, jclass)
{
  return jni::ToJavaString(env, GetPlatform().SettingsDir().c_str());
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetWritableDir(JNIEnv * env, jclass)
{
  return jni::ToJavaString(env, GetPlatform().WritableDir().c_str());
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetSettingsDir(JNIEnv * env, jclass)
{
  return jni::ToJavaString(env, GetPlatform().SettingsDir().c_str());
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetDataFileExt(JNIEnv * env, jclass)
{
  return jni::ToJavaString(env, DATA_FILE_EXTENSION);
}

JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetMovableFilesExts(JNIEnv * env, jclass)
{
  vector<string> exts = {DATA_FILE_EXTENSION, FONT_FILE_EXTENSION};
  platform::CountryIndexes::GetIndexesExts(exts);
  return jni::ToJavaStringArray(env, exts);
}

JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetBookmarksFilesExts(JNIEnv * env, jclass)
{
  static std::array<std::string, 4> const kBookmarkExtensions = {
      std::string{kKmzExtension}, std::string{kKmlExtension}, std::string{kKmbExtension}, std::string{kGpxExtension}};

  return jni::ToJavaStringArray(env, kBookmarkExtensions);
}

JNIEXPORT jlong JNICALL Java_app_organicmaps_sdk_downloader_RegionalMapExports_nativePrepare(
    JNIEnv * env,jclass,jobjectArray regions,jboolean maps,jboolean mixed)
{
  bool acquired=false;
  try
  {
    if(!regions || !g_framework) throw std::invalid_argument("Invalid map export selection");
    auto const count=env->GetArrayLength(regions);
    if(count<=0 || static_cast<std::size_t>(count)>exploresense::api::kMaxPackageRegions)
      throw std::invalid_argument("Invalid map export region count");
    storage::CountriesVec ids;
    ids.reserve(count);
    for(jsize i=0;i<count;++i)
    {
      auto id=static_cast<jstring>(env->GetObjectArrayElement(regions,i));
      if(!id) throw std::invalid_argument("Missing map export region");
      if(env->GetStringLength(id)>512)
      {
        env->DeleteLocalRef(id);
        throw std::invalid_argument("Excessive map export region ID");
      }
      ids.push_back(jni::ToNativeString(env,id));
      env->DeleteLocalRef(id);
      if(env->ExceptionCheck()) return 0;
    }
    std::lock_guard lock(g_mapExportMutex);
    if(g_mapExport || !g_framework->TryBeginMapStorageMove()) return 0;
    acquired=true;
    if(g_mapExportId==std::numeric_limits<jlong>::max())
      throw std::runtime_error("Map export generation exhausted");
    if(!maps && !mixed) throw std::invalid_argument("No resource kind selected");
    if(mixed) ids=storage::ResolveResourceLeaves(g_framework->GetStorage(),ids);
    auto snapshot=storage::ResolveMapArchiveSelection(g_framework->GetStorage(),ids);
    if(!mixed && snapshot.installed.empty()) throw std::runtime_error("No selected current maps installed");
    g_mapExport=std::make_shared<RegionalExportSession>(
        RegionalExportSession{std::move(snapshot),maps==JNI_TRUE,mixed==JNI_TRUE,{}});

    return ++g_mapExportId;
  }
  catch(std::exception const & error)
  {
    if(acquired) g_framework->EndMapStorageMove();
    LOG(LWARNING,("Map export admission failed",error.what()));
    MapExportError(env,"java/io/IOException","Map export admission failed");
    return 0;
  }
}

// Owner-only metadata from the already admitted immutable snapshot.
// No polygon decoding, file hashing, provider I/O or new storage access.
JNIEXPORT jlongArray JNICALL Java_app_organicmaps_sdk_downloader_RegionalMapExports_nativeReviewMaps(
    JNIEnv * env,jclass,jlong id)
{
  try
  {
    std::lock_guard lock(g_mapExportMutex);
    if(!g_mapExport || id!=g_mapExportId || g_mapExportWriting || g_mapExport->mixed || !g_mapExport->maps)
      throw std::runtime_error("Map review capability unavailable");
    auto const & snapshot=g_mapExport->snapshot;
    uint64_t bytes=0;
    for(auto const & map:snapshot.installed)
    {
      if(map.bytes>exploresense::api::kMaxPackagePayload-bytes)
        throw std::runtime_error("Map export payload limit");
      bytes+=map.bytes;
    }
    if(snapshot.installed.size()>snapshot.regions.size())
      throw std::runtime_error("Invalid map export snapshot");
    jlong values[2]{static_cast<jlong>(bytes),
        static_cast<jlong>(snapshot.regions.size()-snapshot.installed.size())};
    auto result=env->NewLongArray(2);
    if(result) env->SetLongArrayRegion(result,0,2,values);
    return result;
  }
  catch(std::exception const & error)
  {
    LOG(LWARNING,("Map export review failed",error.what()));
    MapExportError(env,"java/io/IOException","Map export review failed");
    return nullptr;
  }
}

JNIEXPORT jlongArray JNICALL Java_app_organicmaps_sdk_downloader_RegionalMapExports_nativeReviewDem(
    JNIEnv * env,jclass,jlong id,jobjectArray fine,jobjectArray coarse,jobject stop)
{
  try
  {
    if((!fine && !coarse) || !stop) throw std::invalid_argument("Missing DEM review sources");
    std::shared_ptr<RegionalExportSession> session;
    {
      std::lock_guard lock(g_mapExportMutex);
      if(!g_mapExport || id!=g_mapExportId || g_mapExportWriting || !g_mapExport->mixed)
        throw std::runtime_error("Mixed export capability unavailable");
      session=g_mapExport;
      g_mapExportWriting=true;
    }
    MapExportWriteGuard guard;
    session->reviewed.reset();
    auto cls=env->GetObjectClass(stop);
    if(!cls) return nullptr;
    auto method=env->GetMethodID(cls,"getAsBoolean","()Z");
    env->DeleteLocalRef(cls);
    if(!method) return nullptr;
    auto checkpoint=[&] {
      auto const cancelled=env->CallBooleanMethod(stop,method);
      if(env->ExceptionCheck()) throw std::runtime_error("DEM review checkpoint exception");
      if(cancelled==JNI_TRUE)
      {
        MapExportError(env,"java/io/InterruptedIOException","DEM export review cancelled");
        throw std::runtime_error("DEM export review cancelled");
      }
    };
    storage::CountriesVec leaves;
    for(auto const & region:session->snapshot.regions) leaves.push_back(region.id);
    auto geometry=storage::ResolveResourceGeometry(GetPlatform(),leaves,{},checkpoint);
    ReviewedDemExport review{geometry.boundaryDigest,{},{},{}};
    for(size_t i=0;i<leaves.size();++i)
    {
      checkpoint();
      if(geometry.demRegions[i].id!=leaves[i]) throw std::runtime_error("DEM region mismatch");
      review.regions.push_back({std::move(geometry.demRegions[i]),session->snapshot.regions[i].name});
    }
    // map bytes, missing maps, then each product: records, missing primary,
    // missing halo, logical payload bytes, interrupted imports. -1 = not selected.
    jlong values[12]{0,0,-1,0,0,0,0,-1,0,0,0,0};
    if(session->maps)
    {
      for(auto const & map:session->snapshot.installed)
      {
        if(map.bytes>exploresense::api::kMaxPackagePayload-static_cast<uint64_t>(values[0]))
          throw std::runtime_error("Map export payload limit");
        values[0]+=static_cast<jlong>(map.bytes);
      }
      values[1]=static_cast<jlong>(leaves.size()-session->snapshot.installed.size());
    }
    auto add=[&](jobjectArray source,terrain::CopernicusProduct product,size_t offset,
        std::optional<esexport::DemArchiveSource> & destination) {
      if(!source) return;
      if(env->GetArrayLength(source)!=3) throw std::invalid_argument("Invalid DEM source");
      std::array<std::string,3> fields;
      for(jsize i=0;i<3;++i)
      {
        auto value=static_cast<jstring>(env->GetObjectArrayElement(source,i));
        if(!value) throw std::invalid_argument("Missing DEM source field");
        fields[i]=jni::ToNativeString(env,value);
        env->DeleteLocalRef(value);
        if(env->ExceptionCheck() || fields[i].empty() || fields[i].size()>16384)
          throw std::invalid_argument("Invalid DEM source field");
      }
      auto root=std::filesystem::u8path(fields[0]);
      auto plan=esexport::ReviewRegionalDemArchive(root,product,review.regions,
          terrain::CoveragePurpose::Derivatives,{},checkpoint);
      values[offset]=static_cast<jlong>(plan.records.size());
      values[offset+1]=static_cast<jlong>(plan.missingPrimary.size());
      values[offset+2]=static_cast<jlong>(plan.missingHalo.size());
      values[offset+3]=static_cast<jlong>(plan.PayloadBytes());
      values[offset+4]=static_cast<jlong>(plan.interruptedImports);
      destination=esexport::DemArchiveSource{std::move(root),plan.catalogIdentity,
          std::move(fields[1]),std::move(fields[2])};
    };
    add(fine,terrain::CopernicusProduct::Glo30,2,review.fine);
    add(coarse,terrain::CopernicusProduct::Glo90,7,review.coarse);
    checkpoint();
    if(static_cast<uint64_t>(values[0])+static_cast<uint64_t>(values[5])+
        static_cast<uint64_t>(values[10])>exploresense::api::kMaxPackagePayload)
      throw std::runtime_error("Regional export payload limit");
    auto result=env->NewLongArray(12);
    if(!result) return nullptr;
    env->SetLongArrayRegion(result,0,12,values);
    if(env->ExceptionCheck()) return nullptr;
    if(values[6]==0 && values[11]==0 && (values[0]>0 || values[5]>0 || values[10]>0))
      session->reviewed=std::move(review);
    return result;
  }
  catch(std::exception const & error)
  {
    LOG(LWARNING,("DEM export review failed",error.what()));
    MapExportError(env,"java/io/IOException","DEM export review failed");
    return nullptr;
  }
}

JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_downloader_RegionalMapExports_nativeWrite(
    JNIEnv * env,jclass,jlong id,jint fd,jobject stop)
{
  namespace es=exploresense::platform;
  try
  {
    if(fd<0 || !stop) throw std::invalid_argument("Invalid map export document");
    std::shared_ptr<RegionalExportSession> session;
    {
      std::lock_guard lock(g_mapExportMutex);
      if(!g_mapExport || id!=g_mapExportId || g_mapExportWriting)
        throw std::runtime_error("Map export capability unavailable");
      session=g_mapExport;
      g_mapExportWriting=true;
    }
    MapExportWriteGuard guard;
    auto cls=env->GetObjectClass(stop);
    if(!cls) return nullptr;
    auto method=env->GetMethodID(cls,"getAsBoolean","()Z");
    env->DeleteLocalRef(cls);
    if(!method) return nullptr;
    auto checkpoint=[&] {
      auto const cancelled=env->CallBooleanMethod(stop,method);
      if(env->ExceptionCheck()) throw std::runtime_error("Map export checkpoint exception");
      if(cancelled==JNI_TRUE)
      {
        MapExportError(env,"java/io/InterruptedIOException","Map export cancelled");
        throw std::runtime_error("Map export cancelled");
      }
    };
    auto const & snapshot=session->snapshot;
    std::vector<es::NamedDemArchiveRegion> names;
    terrain::Sha256Digest boundary{};
    std::optional<es::DemArchiveSource> fine,coarse;
    if(session->mixed)
    {
      if(!session->reviewed) throw std::runtime_error("Mixed export requires successful DEM review");
      auto const & review=*session->reviewed;
      names=review.regions;boundary=review.boundary;fine=review.fine;coarse=review.coarse;
    }
    else
    {
      names.reserve(snapshot.regions.size());
      for(auto const & region:snapshot.regions)
      {
        checkpoint();
        names.push_back({{region.id,{}},region.name});
      }
    }
    std::optional<std::span<es::MapArchiveFile const>> maps;
    if(session->maps) maps=std::span<es::MapArchiveFile const>(snapshot.installed);
    auto const result=es::ExportRegionalArchiveDescriptor(maps,fine,coarse,
        fd,names,session->mixed?terrain::CoveragePurpose::Derivatives:terrain::CoveragePurpose::Interior,
        boundary,snapshot.mapVersion,{},checkpoint);
    if(result.publication!=es::TerrainPublication::Published)
      throw std::runtime_error("Map document was not verified");
    // Use the trusted prepared manifest, not a second read of a
    // mutable provider document that could have changed since verification.
    auto const & digest=result.manifestSha256;
    std::string pin;
    pin.reserve(64);
    for(auto byte:digest)
    {
      pin.push_back("0123456789abcdef"[byte>>4]);
      pin.push_back("0123456789abcdef"[byte&15]);
    }
    std::vector<std::string> response{pin,std::to_string(result.payloadBytes)};
    response.insert(response.end(),result.missingMaps.begin(),result.missingMaps.end());
    checkpoint();
    return jni::ToJavaStringArray(env,response);
  }
  catch(std::exception const & error)
  {
    LOG(LWARNING,("Map document export failed",error.what()));
    MapExportError(env,"java/io/IOException","Map document export failed");
    return nullptr;
  }
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_downloader_RegionalMapExports_nativeRelease(
    JNIEnv *,jclass,jlong id)
{
  std::lock_guard lock(g_mapExportMutex);
  if(!g_mapExport || id!=g_mapExportId || g_mapExportWriting || !g_framework) return false;
  g_mapExport.reset();
  g_framework->EndMapStorageMove();
  return true;
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeTryBeginMapStorageMove(JNIEnv *,jclass)
{
  return g_framework && g_framework->TryBeginMapStorageMove();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeEndMapStorageMove(JNIEnv *,jclass)
{
  std::lock_guard lock(g_mapExportMutex);
  if (g_framework && !g_mapExport) g_framework->EndMapStorageMove();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeMapStorageOperationBusy(JNIEnv *,jclass)
{
  return g_framework && (g_framework->MapStorageMoveActive() || g_framework->MapImportBusy());
}

// Worker-only filesystem adapter; never touches Framework/Storage.
// Caller holds the owner-thread move lease until the switch completes.
JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeCopyMapStorage(
    JNIEnv * env,jclass,jstring oldPath,jstring newPath)
{
  try
  {
    if (!oldPath || !newPath) return false;
    (void)exploresense::platform::CopyMapStorage(
        std::filesystem::u8path(jni::ToNativeString(env,oldPath)),
        std::filesystem::u8path(jni::ToNativeString(env,newPath)));
    return true;
  }
  catch (std::exception const & error)
  {
    LOG(LWARNING, ("Map storage copy failed", error.what()));
    return false;
  }
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeChangeWritableDir(JNIEnv * env, jclass,
                                                                                  jstring jNewPath)
{
  if (!g_framework || g_framework->MapImportBusy() || g_mapExport)
  {
    auto cls=env->FindClass("java/lang/IllegalStateException");
    if (cls) { env->ThrowNew(cls,"Map import or export is active"); env->DeleteLocalRef(cls); }
    return;
  }
  string newPath = jni::ToNativeString(env, jNewPath);
  g_framework->RemoveLocalMaps();
  android::Platform::Instance().SetWritableDir(newPath);
  g_framework->AddLocalMaps();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsRoutingActive(JNIEnv * env, jclass)
{
  return frm()->GetRoutingManager().IsRoutingActive();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsRouteBuilding(JNIEnv * env, jclass)
{
  return frm()->GetRoutingManager().IsRouteBuilding();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsRouteBuilt(JNIEnv * env, jclass)
{
  return frm()->GetRoutingManager().IsRouteBuilt();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeCloseRouting(JNIEnv * env, jclass)
{
  frm()->GetRoutingManager().CloseRouting(true /* remove route points */);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeBuildRoute(JNIEnv * env, jclass)
{
  frm()->GetRoutingManager().BuildRoute();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeBuildRoutePreserveViewport(JNIEnv *, jclass)
{
  frm()->GetRoutingManager().BuildRoute(routing::RouterDelegate::kNoTimeout, false);
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeAppendDraftPoint(
    JNIEnv *, jclass, jdouble lat, jdouble lon)
{
  if (!std::isfinite(lat) || !std::isfinite(lon) ||
      std::abs(lat) > mercator::YToLat(mercator::Bounds::kMaxY) || !mercator::ValidLon(lon))
    return false;
  return frm()->GetRoutingManager().AppendDraftPoint(mercator::FromLatLon(lat,lon));
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeInsertDraftPoint(
    JNIEnv *, jclass, jdouble lat, jdouble lon, jint beforeIndex)
{
  if (beforeIndex <= 0 || !std::isfinite(lat) || !std::isfinite(lon) ||
      std::abs(lat) > mercator::YToLat(mercator::Bounds::kMaxY) || !mercator::ValidLon(lon))
    return false;
  return frm()->GetRoutingManager().InsertDraftPoint(mercator::FromLatLon(lat,lon),
                                                     static_cast<size_t>(beforeIndex));
}

JNIEXPORT jlong JNICALL Java_app_organicmaps_sdk_Framework_nativeStartMixedPlanning(
    JNIEnv * env, jclass, jlong revision, jdoubleArray latLonPairs, jintArray modes)
{
  if (revision < 0 || !latLonPairs || !modes)
    return 0;
  auto const count = env->GetArrayLength(modes);
  if (count < 1 || count > static_cast<jsize>(routing::MixedRouteRequest::kMaxLegs) ||
      env->GetArrayLength(latLonPairs) != 2 * (count + 1))
    return 0;
  std::vector<jdouble> pairs(2 * (count + 1));
  std::vector<jint> wireModes(count);
  env->GetDoubleArrayRegion(latLonPairs, 0, static_cast<jsize>(pairs.size()), pairs.data());
  env->GetIntArrayRegion(modes, 0, count, wireModes.data());
  if (env->ExceptionCheck())
    return 0;

  routing::MixedRouteRequest request;
  request.m_revision = static_cast<uint64_t>(revision);
  for (size_t i = 0; i < pairs.size(); i += 2)
  {
    double const lat = pairs[i], lon = pairs[i + 1];
    // Reject coordinates outside the map's Mercator world instead of silently clamping.
    if (!std::isfinite(lat) || !std::isfinite(lon) ||
        std::abs(lat) > mercator::YToLat(mercator::Bounds::kMaxY) || !mercator::ValidLon(lon))
      return 0;
    request.m_points.push_back(mercator::FromLatLon(lat, lon));
  }
  for (auto const mode : wireModes)
  {
    switch (mode)
    {
    case 0: request.m_modes.push_back(routing::RouterType::Vehicle); break;
    case 1: request.m_modes.push_back(routing::RouterType::Pedestrian); break;
    case 2: request.m_modes.push_back(routing::RouterType::Bicycle); break;
    case 3: return 0; // Transit mode disabled until schedule-aware routing is implemented.
    case 4: request.m_modes.push_back(routing::RouterType::Ruler); break;
    default: return 0;
    }
  }
  return static_cast<jlong>(frm()->GetRoutingManager().StartMixedPlanning(std::move(request)));
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeGetMixedPlanningStatus(JNIEnv *, jclass, jlong id)
{
  if (id <= 0)
    return 0;
  auto const snapshot = frm()->GetRoutingManager().GetMixedPlanningSnapshot();
  if (snapshot.m_id != static_cast<uint64_t>(id))
    return 0;
  using State = routing::MixedRouteWorker::State;
  switch (snapshot.m_state)
  {
  case State::Idle: return 0;
  case State::Running: return 1;
  case State::Ready: return snapshot.m_result && snapshot.m_result->m_cancelled ? 4 : 2;
  case State::Failed: return 3;
  }
  return 3;
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetMixedPlanningMetrics(
    JNIEnv * env, jclass, jlong id)
{
  if (id <= 0)
    return nullptr;
  auto const snapshot = frm()->GetRoutingManager().GetMixedPlanningSnapshot();
  if (snapshot.m_id != static_cast<uint64_t>(id) || !snapshot.m_result || snapshot.m_result->m_cancelled)
    return nullptr;
  double const unavailable = std::numeric_limits<double>::quiet_NaN();
  std::vector<jdouble> values;
  values.reserve(snapshot.m_result->m_legs.size() * 4);
  for (auto const & leg : snapshot.m_result->m_legs)
  {
    values.push_back(static_cast<int>(leg.m_code));
    values.push_back(leg.m_distanceM.value_or(unavailable));
    values.push_back(leg.m_timeSec.value_or(unavailable));
    values.push_back(leg.m_hasAltitudes ? 1 : 0);
  }
  auto const count = static_cast<jsize>(values.size());
  auto array = env->NewDoubleArray(count);
  if (array && count > 0)
    env->SetDoubleArrayRegion(array, 0, count, values.data());
  return array;
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetMixedPlanningTransitions(
    JNIEnv * env, jclass, jlong id)
{
  if (id <= 0)
    return nullptr;
  auto const snapshot = frm()->GetRoutingManager().GetMixedPlanningSnapshot();
  if (snapshot.m_id != static_cast<uint64_t>(id) || !snapshot.m_result || snapshot.m_result->m_cancelled)
    return nullptr;
  auto const connections = snapshot.m_result->GetWalkingConnections();
  std::vector<jdouble> values;
  values.reserve(connections.size()*6);
  for (auto const & connection : connections)
  {
    if (connection)
      values.insert(values.end(), {connection->m_distanceM, connection->m_timeSec,
          connection->m_start.x, connection->m_start.y, connection->m_finish.x, connection->m_finish.y});
    else
      values.insert(values.end(), 6, std::numeric_limits<double>::quiet_NaN());
  }
  auto const count = static_cast<jsize>(values.size());
  auto array = env->NewDoubleArray(count);
  if (array && count > 0)
    env->SetDoubleArrayRegion(array, 0, count, values.data());
  return array;
}

JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetMixedPlanningMissingMaps(
    JNIEnv * env, jclass, jlong id, jint legIndex)
{
  if (id <= 0 || legIndex < 0)
    return nullptr;
  auto const snapshot = frm()->GetRoutingManager().GetMixedPlanningSnapshot();
  if (snapshot.m_id != static_cast<uint64_t>(id) || !snapshot.m_result || snapshot.m_result->m_cancelled ||
      static_cast<size_t>(legIndex) >= snapshot.m_result->m_legs.size())
    return nullptr;
  auto const & missing = snapshot.m_result->m_legs[legIndex].m_missingRegions;
  return jni::ToJavaStringArray(env, std::vector<std::string>(missing.begin(), missing.end()));
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetMixedPlanningGeometry(
    JNIEnv * env, jclass, jlong id, jint legIndex)
{
  if (id <= 0 || legIndex < 0)
    return nullptr;
  auto const snapshot = frm()->GetRoutingManager().GetMixedPlanningSnapshot();
  if (snapshot.m_id != static_cast<uint64_t>(id) || !snapshot.m_result || snapshot.m_result->m_cancelled ||
      static_cast<size_t>(legIndex) >= snapshot.m_result->m_legs.size())
    return nullptr;
  auto const & leg = snapshot.m_result->m_legs[legIndex];
  if (!leg.m_route)
    return nullptr;
  auto const & points = leg.m_route->GetPoly().GetPoints();
  // This is a bounded diagnostic transfer. Full geometry remains in native ownership.
  if (points.size() < 2 || points.size() > 200000)
    return nullptr;
  std::vector<jdouble> pairs;
  pairs.reserve(points.size() * 2);
  for (auto const & p : points)
  {
    pairs.push_back(p.x);
    pairs.push_back(p.y);
  }
  auto const count = static_cast<jsize>(pairs.size());
  auto array = env->NewDoubleArray(count);
  if (array)
    env->SetDoubleArrayRegion(array, 0, count, pairs.data());
  return array;
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeShowMixedPlanningPreview(
    JNIEnv *, jclass, jlong id)
{
  return id > 0 && frm()->GetRoutingManager().ShowMixedPlanningPreview(static_cast<uint64_t>(id));
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeBeginMixedJourney(JNIEnv *, jclass, jlong id)
{
  return id > 0 && frm()->GetRoutingManager().BeginMixedJourney(static_cast<uint64_t>(id));
}

JNIEXPORT jlongArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetMixedJourneyState(JNIEnv * env, jclass)
{
  auto & manager = frm()->GetRoutingManager();
  manager.PollMixedJourney();
  auto const * journey = manager.GetMixedJourney();
  if (!journey) return nullptr;
  auto const step = journey->GetStep();
  jint mode, phase;
  switch (step.m_leg.m_mode)
  {
  case routing::RouterType::Vehicle: mode = 0; break;
  case routing::RouterType::Pedestrian: mode = 1; break;
  case routing::RouterType::Bicycle: mode = 2; break;
  case routing::RouterType::Ruler: mode = 4; break;
  default: return nullptr;
  }
  using Phase = routing::MixedJourney::Phase;
  switch (journey->GetPhase())
  {
  case Phase::AwaitingLeg: phase = 0; break;
  case Phase::Preparing: phase = 1; break;
  case Phase::Ready: phase = 2; break;
  case Phase::Following: phase = 3; break;
  case Phase::Manual: phase = 4; break;
  case Phase::AwaitingTransition: phase = 5; break;
  case Phase::Failed: phase = 6; break;
  case Phase::Finished: phase = 7; break;
  case Phase::Cancelled: phase = 8; break;
  default: return nullptr;
  }
  jlong const values[] = {static_cast<jlong>(step.m_token.m_session), static_cast<jlong>(step.m_token.m_attempt),
      static_cast<jlong>(step.m_token.m_leg), static_cast<jlong>(journey->GetStepCount()),
      static_cast<jlong>(step.m_leg.m_sourceLeg), mode, phase,
      (step.m_leg.m_manual ? 1 : 0) | (step.m_leg.m_isConnection ? 2 : 0),
      static_cast<jlong>(journey->GetActiveRouteId())};
  auto array = env->NewLongArray(9);
  if (array) env->SetLongArrayRegion(array, 0, 9, values);
  return array;
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetMixedJourneyStep(
    JNIEnv * env, jclass, jlong id, jlong attempt, jint index)
{
  if (!CheckedJourneyToken(id,attempt,index)) return nullptr;
  auto const step = frm()->GetRoutingManager().GetMixedJourney()->GetStep();
  auto const a = mercator::ToLatLon(step.m_start), b = mercator::ToLatLon(step.m_finish);
  jdouble const values[] = {a.m_lat, a.m_lon, b.m_lat, b.m_lon, step.m_distanceM,
                           step.m_timeSec.value_or(std::numeric_limits<double>::quiet_NaN())};
  auto array = env->NewDoubleArray(6);
  if (array) env->SetDoubleArrayRegion(array, 0, 6, values);
  return array;
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetMixedJourneyRecovery(
    JNIEnv * env, jclass, jlong id, jlong attempt, jint index)
{
  if (!CheckedJourneyToken(id,attempt,index)) return nullptr;
  auto const request = frm()->GetRoutingManager().GetMixedJourney()->GetRemainingRequest();
  if (!request) return nullptr;
  std::vector<jdouble> values;
  auto const start = mercator::ToLatLon(request->m_points.front());
  values.insert(values.end(), {start.m_lat,start.m_lon});
  for (size_t i = 0; i < request->m_modes.size(); ++i)
  {
    int mode;
    switch (request->m_modes[i])
    {
    case routing::RouterType::Vehicle: mode = 0; break;
    case routing::RouterType::Pedestrian: mode = 1; break;
    case routing::RouterType::Bicycle: mode = 2; break;
    case routing::RouterType::Ruler: mode = 4; break;
    default: return nullptr;
    }
    auto const point = mercator::ToLatLon(request->m_points[i+1]);
    values.insert(values.end(), {static_cast<double>(mode),point.m_lat,point.m_lon});
  }
  auto const size = static_cast<jsize>(values.size());
  auto array = env->NewDoubleArray(size);
  if (array) env->SetDoubleArrayRegion(array,0,size,values.data());
  return array;
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeMixedJourneyAction(
    JNIEnv *, jclass, jlong id, jlong attempt, jint index, jint action, jdouble lat, jdouble lon, jdouble accuracy)
{
  auto const token = CheckedJourneyToken(id,attempt,index);
  if (!token) return false;
  auto & manager = frm()->GetRoutingManager();
  switch (action)
  {
  case 0: return manager.PrepareMixedJourneyStep(*token);
  case 1:
    return ValidJourneyFix(lat,lon,accuracy) &&
        manager.StartMixedRoadStep(*token, mercator::FromLatLon(lat,lon),accuracy);
  case 2:
    return ValidJourneyFix(lat,lon,accuracy) &&
        manager.ConfirmMixedDirectStep(*token, mercator::FromLatLon(lat,lon),accuracy);
  case 3: return manager.AdvanceMixedJourney(*token);
  case 4: return manager.CancelMixedJourney(token->m_session);
  case 5:
    return ValidJourneyFix(lat,lon,accuracy) &&
        manager.RetryMixedRoadStep(*token, mercator::FromLatLon(lat,lon),accuracy);
  case 6: return manager.AbortMixedRetry(*token);
  default: return false;
  }
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetMixedDirectInfo(
    JNIEnv * env, jclass, jlong id, jlong attempt, jint index, jdouble lat, jdouble lon, jdouble accuracy)
{
  auto const token = CheckedJourneyToken(id,attempt,index);
  if (!token || !ValidJourneyFix(lat,lon,accuracy)) return nullptr;
  auto const info = frm()->GetRoutingManager().GetMixedJourney()->GetDirectInfo(
      *token, mercator::FromLatLon(lat,lon),accuracy);
  if (!info) return nullptr;
  jdouble const values[] = {info->m_distanceM,
      info->m_trueBearingDeg.value_or(std::numeric_limits<double>::quiet_NaN()), info->m_nearTarget ? 1.0 : 0.0};
  auto array = env->NewDoubleArray(3);
  if (array) env->SetDoubleArrayRegion(array,0,3,values);
  return array;
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeCancelMixedPlanning(JNIEnv *, jclass, jlong id)
{
  if (id > 0)
    frm()->GetRoutingManager().CancelMixedPlanning(static_cast<uint64_t>(id));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRemoveRoute(JNIEnv * env, jclass)
{
  frm()->GetRoutingManager().RemoveRoute(false /* deactivateFollowing */);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeFollowRoute(JNIEnv * env, jclass)
{
  frm()->GetRoutingManager().FollowRoute();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeDisableFollowing(JNIEnv * env, jclass)
{
  frm()->GetRoutingManager().DisableFollowMode();
}

JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGenerateNotifications(JNIEnv * env, jclass,
                                                                                              jboolean announceStreets)
{
  ::Framework * fr = frm();
  if (!fr->GetRoutingManager().IsRoutingActive())
    return nullptr;

  vector<string> notifications;
  fr->GetRoutingManager().GenerateNotifications(notifications, announceStreets);
  if (notifications.empty())
    return nullptr;

  return jni::ToJavaStringArray(env, notifications);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetSpeedCamManagerMode(JNIEnv * env, jclass, jint mode)
{
  frm()->GetRoutingManager().GetSpeedCamManager().SetMode(static_cast<routing::SpeedCameraManagerMode>(mode));
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeGetSpeedCamManagerMode(JNIEnv * env, jclass)
{
  return static_cast<jint>(frm()->GetRoutingManager().GetSpeedCamManager().GetMode());
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRouteFollowingInfo(JNIEnv * env, jclass)
{
  RoutingManager & rm = frm()->GetRoutingManager();
  if (!rm.IsRoutingActive())
    return nullptr;

  routing::FollowingInfo info;
  rm.GetRouteFollowingInfo(info);
  if (!info.IsValid())
    return nullptr;

  return CreateRoutingInfo(env, info, rm);
}

JNIEXPORT jdouble JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRoadSpeedLimit(JNIEnv *, jclass, jdouble lat,
                                                                                    jdouble lon, jdouble bearingDeg)
{
  return frm()->GetRoutingManager().GetRoadSpeedLimitMps(lat, lon, bearingDeg);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeResetRoadSpeedLimit(JNIEnv *, jclass)
{
  frm()->GetRoutingManager().ResetRoadSpeedLimitCache();
}

JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRouteJunctionPoints(JNIEnv * env, jclass,
                                                                                               jdouble maxDistM)
{
  vector<geometry::PointWithAltitude> points;
  if (!frm()->GetRoutingManager().RoutingSession().GetRouteJunctionPoints(points))
  {
    LOG(LWARNING, ("Can't get the route junction points"));
    return nullptr;
  }

  vector<geometry::PointWithAltitude> result;
  result.reserve(points.size());
  result.push_back(points[0]);
  for (size_t i = 1; i < points.size(); ++i)
  {
    double const dist = ms::DistanceOnEarth(points[i - 1].ToLatLon(), points[i].ToLatLon());
    if (dist > maxDistM)
    {
      int const steps = static_cast<int>(dist / maxDistM) + 1;
      for (int s = 1; s < steps; ++s)
        result.push_back(points[i - 1].Interpolate(points[i], static_cast<double>(s) / steps));
    }
    result.push_back(points[i]);
  }

  return CreateJunctionInfoArray(env, result);
}

// Copy bounded horizontal geometry on the GUI thread; no DEM reads here.
JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRouteTerrainGeometry(
    JNIEnv * env, jclass)
{
  auto & session = frm()->GetRoutingManager().RoutingSession();
  if (!session.IsRouteValid())
    return nullptr;
  std::vector<jdouble> pairs;
  session.RouteCall([&pairs](routing::Route const & route)
  {
    auto const & points = route.GetPoly().GetPoints();
    if (points.size() < 2 || points.size() > 20000)
      return;
    pairs.reserve(points.size() * 2);
    for (auto const & p : points)
    {
      auto const ll = mercator::ToLatLon(p);
      pairs.push_back(ll.m_lat);
      pairs.push_back(ll.m_lon);
    }
  });
  if (pairs.empty())
    return nullptr;
  auto const count = static_cast<jsize>(pairs.size());
  auto array = env->NewDoubleArray(count);
  if (array)
    env->SetDoubleArrayRegion(array, 0, count, pairs.data());
  return array;
}

JNIEXPORT jlong JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRouteTerrainId(JNIEnv *, jclass)
{
  auto & session = frm()->GetRoutingManager().RoutingSession();
  if (!session.IsRouteValid())
    return 0;
  uint64_t id = 0;
  session.RouteCall([&id](routing::Route const & route) { id = route.GetRouteId(); });
  return static_cast<jlong>(id);
}

// Route identity and map IDs are captured on the GUI thread. Plain arrays
// own the request, so closing the dialog cannot leak a native snapshot.
JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetMwmRouteSnapshot(JNIEnv * env, jclass)
{
  RoutingManager::MwmProfileSnapshot snapshot;
  if (!frm()->GetRoutingManager().GetMwmProfileSnapshot(snapshot))
    return nullptr;
  auto objectClass = env->FindClass("java/lang/Object");
  auto stringClass = env->FindClass("java/lang/String");
  if (!objectClass || !stringClass)
    return nullptr;
  auto names = env->NewObjectArray(static_cast<jsize>(snapshot.m_countries.size()), stringClass, nullptr);
  if (!names)
    return nullptr;
  auto refs = env->NewLongArray(static_cast<jsize>(snapshot.m_refs.size()));
  if (!refs)
    return nullptr;
  auto edges = env->NewDoubleArray(static_cast<jsize>(snapshot.m_edges.size()));
  if (!edges)
    return nullptr;
  auto result = env->NewObjectArray(3, objectClass, nullptr);
  if (!result)
    return nullptr;
  for (size_t i = 0; i < snapshot.m_countries.size(); ++i)
  {
    auto name = jni::ToJavaString(env, snapshot.m_countries[i]);
    if (!name)
      return nullptr;
    env->SetObjectArrayElement(names, static_cast<jsize>(i), name);
    env->DeleteLocalRef(name);
  }
  std::vector<jlong> wireRefs(snapshot.m_refs.begin(), snapshot.m_refs.end());
  env->SetLongArrayRegion(refs, 0, static_cast<jsize>(wireRefs.size()), wireRefs.data());
  env->SetDoubleArrayRegion(edges, 0, static_cast<jsize>(snapshot.m_edges.size()), snapshot.m_edges.data());
  env->SetObjectArrayElement(result, 0, names);
  env->SetObjectArrayElement(result, 1, refs);
  env->SetObjectArrayElement(result, 2, edges);
  return env->ExceptionCheck() ? nullptr : result;
}

// Worker thread: read original features from the snapshotted map version,
// independently of routing's substituted altitude values. Never touch the
// live route or routing manager here. Return a pair of heights per edge;
// NaN/NaN is an unavailable edge.
JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeReadMwmRouteProfile(
    JNIEnv * env, jclass, jobjectArray names, jlongArray refs, jdoubleArray edges, jobject stop)
{
  if (!names || !refs || !edges || !stop)
    return nullptr;
  jsize const count = env->GetArrayLength(refs);
  jsize const maps = env->GetArrayLength(names);
  if (count < 4 || count % 4 != 0 || count / 4 >= 20000 ||
      maps > count / 4 || env->GetArrayLength(edges) != (count / 4) * 6)
    return nullptr;
  auto stopClass = env->GetObjectClass(stop);
  if (!stopClass)
    return nullptr;
  auto get = env->GetMethodID(stopClass, "get", "()Z");
  if (!get)
    return nullptr;
  std::vector<jlong> metadata(count);
  std::vector<jdouble> wireEdges((count / 4) * 6);
  env->GetLongArrayRegion(refs, 0, count, metadata.data());
  env->GetDoubleArrayRegion(edges, 0, static_cast<jsize>(wireEdges.size()), wireEdges.data());
  if (env->ExceptionCheck())
    return nullptr;

  auto const & dataSource = frm()->GetDataSource();
  double const missing = std::numeric_limits<double>::quiet_NaN();
  std::vector<jdouble> result;
  result.reserve(count);
  // One pinned map handle and one decoded feature at a time: bound memory
  // even on routes crossing several countries. Release dependents first.
  MwmSet::MwmHandle handle;
  std::unique_ptr<FeatureSource> source;
  std::unique_ptr<feature::AltitudeLoaderBase> loader;
  std::unique_ptr<FeatureType> roadFeature;
  geometry::Altitudes heights;
  int64_t activeMap = -2, activeVersion = 0, activeFeature = -1;
  std::string activeName;
  auto stillCurrent = [&]()
  {
    return handle.IsAlive() &&
        dataSource.GetMwmIdByCountryFile(platform::CountryFile(activeName)) == handle.GetId();
  };

  // Invalidate the whole result if a previously used MWM changes mid-read.
  std::map<int64_t, MwmSet::MwmId> used;
  std::map<int64_t, std::string> usedNames;
  // Bound repeated reopening and feature decoding as well as result size.
  size_t mapOpens = 0, decodedPoints = 0;
  size_t constexpr kMaxMapOpens = 128, kMaxDecodedPoints = 2000000;
  for (jsize i = 0; i < count / 4; ++i)
  {
    if (env->CallBooleanMethod(stop, get) || env->ExceptionCheck())
      return nullptr;
    auto const * ref = metadata.data() + i * 4;
    auto const * edge = wireEdges.data() + i * 6;
    if (!mercator::ValidX(edge[0]) || !mercator::ValidY(edge[1]) ||
        !mercator::ValidX(edge[2]) || !mercator::ValidY(edge[3]) ||
        !std::isfinite(edge[4]) || !std::isfinite(edge[5]) || edge[4] < 0 ||
        edge[5] < edge[4] || edge[5] > 100000000 ||
        (i == 0 ? edge[4] != 0 : edge[4] != wireEdges[(i-1)*6+5]))
      return nullptr;
    result.insert(result.end(), {edge[4], edge[5], missing, missing});
    if (ref[0] == -1 || edge[4] == edge[5])
      continue;
    if (ref[0] < 0 || ref[0] >= maps || ref[2] < 0 ||
        ref[2] > std::numeric_limits<uint32_t>::max() || ref[3] == 0 ||
        ref[3] < -4294967296LL || ref[3] > 4294967296LL)
      return nullptr;
    try
    {
      if (ref[0] != activeMap || ref[1] != activeVersion)
      {
        if (++mapOpens > kMaxMapOpens)
          return nullptr;
        roadFeature.reset();
        heights.clear();
        loader.reset();
        source.reset();
        handle = MwmSet::MwmHandle();
        activeFeature = -1;
        activeMap = ref[0];
        activeVersion = ref[1];
        auto name = static_cast<jstring>(env->GetObjectArrayElement(names, static_cast<jsize>(activeMap)));
        if (!name || env->ExceptionCheck())
          return nullptr;
        activeName = jni::ToNativeString(env, name);
        env->DeleteLocalRef(name);
        auto const id = dataSource.GetMwmIdByCountryFile(platform::CountryFile(activeName));
        if (!id.IsAlive() || id.GetInfo()->GetVersion() != activeVersion)
          continue;
        auto const previous = used.find(activeMap);
        if (previous != used.end() && previous->second != id)
          return nullptr;
        handle = dataSource.GetMwmHandleById(id);
        if (!handle.IsAlive())
          continue;
        source = std::make_unique<FeatureSource>(handle);
        loader = std::make_unique<feature::AltitudeLoaderBase>(*handle.GetValue());
        used.emplace(activeMap, id);
        usedNames.emplace(activeMap, activeName);
      }
      if (!source || !loader || !stillCurrent())
        continue;
      if (activeFeature != ref[2])
      {
        activeFeature = ref[2];
        roadFeature.reset();
        heights.clear();
        auto const fid = static_cast<uint32_t>(activeFeature);
        if (fid >= source->GetNumFeatures())
          continue;
        roadFeature = source->GetOriginalFeature(fid);
        if (!roadFeature || roadFeature->GetGeomType() != feature::GeomType::Line ||
            !routing::IsRoad(feature::TypesHolder(*roadFeature)))
          continue;
        roadFeature->ParseGeometry(FeatureType::BEST_GEOMETRY);
        size_t const pointCount = roadFeature->GetPointsCount();
        if (pointCount > kMaxDecodedPoints - decodedPoints)
          return nullptr;
        decodedPoints += pointCount;
        heights = loader->GetStoredAltitudes(fid, pointCount);
      }
      auto const index = static_cast<size_t>((ref[3] > 0 ? ref[3] : -ref[3]) - 1);
      if (!roadFeature || index >= heights.size() || heights.size() - index < 2)
        continue;
      auto const a = roadFeature->GetPoint(index);
      auto const b = roadFeature->GetPoint(index + 1);
      if (!mercator::ValidX(a.x) || !mercator::ValidY(a.y) ||
          !mercator::ValidX(b.x) || !mercator::ValidY(b.y))
        continue;
      bool const forward = ref[3] > 0;
      auto const from = forward ? a : b;
      auto const to = forward ? b : a;
      double const z0 = heights[forward ? index : index+1];
      double const z1 = heights[forward ? index+1 : index];
      double start = 0, end = 0;
      auto const metric = [](double x0, double y0, double x1, double y1)
      { return mercator::DistanceOnEarth({x0,y0}, {x1,y1}); };
      if (stored_route_edge::Interpolate(from.x, from.y, to.x, to.y, z0, z1,
                                        edge[0], edge[1], edge[2], edge[3], metric, start, end))
      {
        result[result.size()-2] = start;
        result[result.size()-1] = end;
      }
    }
    catch (RootException const & e)
    {
      LOG(LWARNING, ("Stored route height unavailable", e.what()));
      roadFeature.reset();
      heights.clear();
      loader.reset();
      source.reset();
      handle = MwmSet::MwmHandle();
    }
  }
  if (env->CallBooleanMethod(stop, get) || env->ExceptionCheck())
    return nullptr;
  for (auto const & [index,id] : used)
    if (dataSource.GetMwmIdByCountryFile(platform::CountryFile(usedNames.at(index))) != id)
      return nullptr;
  auto array = env->NewDoubleArray(static_cast<jsize>(result.size()));
  if (array)
    env->SetDoubleArrayRegion(array, 0, static_cast<jsize>(result.size()), result.data());
  return array;
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRouteElevationSamples(
    JNIEnv * env, jclass)
{
  auto & manager = frm()->GetRoutingManager();
  if (!manager.HasRouteAltitude())
    return nullptr;
  RoutingManager::DistanceAltitude data;
  if (!manager.GetRouteAltitudesAndDistancesM(data) ||
      data.m_distances.size() != data.m_altitudes.size() ||
      data.m_distances.size() < 2 || data.m_distances.size() > 200000)
    return nullptr;
  std::vector<jdouble> pairs;
  pairs.reserve(data.m_distances.size() * 2);
  for (size_t i = 0; i < data.m_distances.size(); ++i)
  {
    if (data.m_altitudes[i] == geometry::kInvalidAltitude)
      return nullptr;
    pairs.push_back(data.m_distances[i]);
    pairs.push_back(data.m_altitudes[i]);
  }
  auto const count = static_cast<jsize>(pairs.size());
  auto result = env->NewDoubleArray(count);
  if (result != nullptr)
    env->SetDoubleArrayRegion(result, 0, count, pairs.data());
  return result;
}

JNIEXPORT jintArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGenerateRouteAltitudeChartBits(
    JNIEnv * env, jclass, jint width, jint height, jobject routeAltitudeLimits)
{
  RoutingManager::DistanceAltitude altitudes;
  if (!frm()->GetRoutingManager().GetRouteAltitudesAndDistancesM(altitudes))
  {
    LOG(LWARNING, ("Can't get distance to route points and altitude."));
    return nullptr;
  }

  altitudes.Simplify();

  vector<uint8_t> imageRGBAData;
  if (!altitudes.GenerateRouteAltitudeChart(width, height, imageRGBAData))
  {
    LOG(LWARNING, ("Can't generate route altitude image."));
    return nullptr;
  }

  uint32_t totalAscent, totalDescent;
  altitudes.CalculateAscentDescent(totalAscent, totalDescent);

  // Android platform code has specific result string formatting, so make conversion here.
  using namespace measurement_utils;
  auto units = Units::Metric;
  if (settings::Get(settings::kMeasurementUnits, units) && units == Units::Imperial)
  {
    totalAscent = measurement_utils::MetersToFeet(totalAscent);
    totalDescent = measurement_utils::MetersToFeet(totalDescent);
  }

  jni::TScopedLocalRef const totalAscentString(env, jni::ToJavaString(env, ToStringPrecision(totalAscent, 0)));

  jni::TScopedLocalRef const totalDescentString(env, jni::ToJavaString(env, ToStringPrecision(totalDescent, 0)));

  // Passing route limits.
  // Do not use jni::GetGlobalClassRef, because this class is used only to init static fieldId vars.
  static jclass const routeAltitudeLimitsClass = env->GetObjectClass(routeAltitudeLimits);
  ASSERT(routeAltitudeLimitsClass, ());

  static jfieldID const totalAscentField = env->GetFieldID(routeAltitudeLimitsClass, "totalAscent", "I");
  ASSERT(totalAscentField, ());
  env->SetIntField(routeAltitudeLimits, totalAscentField, static_cast<jint>(totalAscent));

  static jfieldID const totalDescentField = env->GetFieldID(routeAltitudeLimitsClass, "totalDescent", "I");
  ASSERT(totalDescentField, ());
  env->SetIntField(routeAltitudeLimits, totalDescentField, static_cast<jint>(totalDescent));

  static jfieldID const totalAscentStringField =
      env->GetFieldID(routeAltitudeLimitsClass, "totalAscentString", "Ljava/lang/String;");
  ASSERT(totalAscentStringField, ());
  env->SetObjectField(routeAltitudeLimits, totalAscentStringField, totalAscentString.get());

  static jfieldID const totalDescentStringField =
      env->GetFieldID(routeAltitudeLimitsClass, "totalDescentString", "Ljava/lang/String;");
  ASSERT(totalDescentStringField, ());
  env->SetObjectField(routeAltitudeLimits, totalDescentStringField, totalDescentString.get());

  static jfieldID const isMetricUnitsField = env->GetFieldID(routeAltitudeLimitsClass, "isMetricUnits", "Z");
  ASSERT(isMetricUnitsField, ());
  env->SetBooleanField(routeAltitudeLimits, isMetricUnitsField, units == Units::Metric);

  size_t const imageRGBADataSize = imageRGBAData.size();
  ASSERT_NOT_EQUAL(imageRGBADataSize, 0,
                   ("GenerateRouteAltitudeChart returns true but the vector with altitude image bits is empty."));

  size_t const pxlCount = width * height;
  if (maps::kAltitudeChartBPP * pxlCount != imageRGBADataSize)
  {
    LOG(LWARNING,
        ("Wrong size of vector with altitude image bits. Expected size:", pxlCount, ". Real size:", imageRGBADataSize));
    return nullptr;
  }

  jintArray imageRGBADataArray = env->NewIntArray(static_cast<jsize>(pxlCount));
  ASSERT(imageRGBADataArray, ());
  jint * arrayElements = env->GetIntArrayElements(imageRGBADataArray, 0);
  ASSERT(arrayElements, ());

  for (size_t i = 0; i < pxlCount; ++i)
  {
    size_t const shiftInBytes = i * maps::kAltitudeChartBPP;
    // Type of |imageRGBAData| elements is uint8_t. But uint8_t is promoted to unsinged int in code below before
    // shifting. So there's no data lost in code below.
    arrayElements[i] = (imageRGBAData[shiftInBytes + 3] << 24) /* alpha */
                     | (imageRGBAData[shiftInBytes] << 16)     /* red */
                     | (imageRGBAData[shiftInBytes + 1] << 8)  /* green */
                     | (imageRGBAData[shiftInBytes + 2]);      /* blue */
  }
  env->ReleaseIntArrayElements(imageRGBADataArray, arrayElements, 0);

  return imageRGBADataArray;
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeShowCountry(JNIEnv * env, jclass, jstring countryId,
                                                                            jboolean zoomToDownloadButton)
{
  g_framework->ShowNode(jni::ToNativeString(env, countryId), (bool)zoomToDownloadButton);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetRoutingListener(JNIEnv * env, jclass,
                                                                                   jobject listener)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  auto const rf = jni::make_global_ref(listener);
  auto & rm = frm()->GetRoutingManager();
  rm.SetRouteBuildingListener([rf](routing::RouterResultCode e, storage::CountriesSet const & countries)
  { CallRoutingListener(rf, static_cast<int>(e), countries); });
  rm.SetPreviewedTurnChangedCallback([rf](bool isPreviewing, uint32_t segmentIndex)
  { CallTurnPreviewChangedListener(rf, isPreviewing, segmentIndex); });
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetRouteProgressListener(JNIEnv * env, jclass,
                                                                                         jobject listener)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  frm()->GetRoutingManager().SetRouteProgressListener(
      bind(&CallRouteProgressListener, jni::make_global_ref(listener), _1));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetRoutingRecommendationListener(JNIEnv * env, jclass,
                                                                                                 jobject listener)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  frm()->GetRoutingManager().SetRouteRecommendationListener(
      bind(&CallRouteRecommendationListener, jni::make_global_ref(listener), _1));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetRoutingLoadPointsListener(JNIEnv *, jclass,
                                                                                             jobject listener)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  if (listener != nullptr)
    g_loadRouteHandler = bind(&CallSetRoutingLoadPointsListener, jni::make_global_ref(listener), _1);
  else
    g_loadRouteHandler = nullptr;
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeDeactivatePopup(JNIEnv * env, jclass)
{
  return g_framework->DeactivatePopup();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeDeactivateMapSelectionCircle(JNIEnv * env, jclass,
                                                                                             jboolean restoreViewport)
{
  return g_framework->DeactivateMapSelectionCircle(restoreViewport);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeAddRoutePoint(
    JNIEnv * env, jclass, jstring title, jstring subtitle, jobject markType, jint intermediateIndex,
    jboolean isMyPosition, jdouble lat, jdouble lon, jboolean reorderIntermediatePoints)
{
  RouteMarkData data;
  data.m_title = jni::ToNativeString(env, title);
  data.m_subTitle = jni::ToNativeString(env, subtitle);
  data.m_pointType = GetRouteMarkType(env, markType);
  data.m_intermediateIndex = static_cast<size_t>(intermediateIndex);
  data.m_isMyPosition = static_cast<bool>(isMyPosition);
  data.m_position = m2::PointD(mercator::FromLatLon(lat, lon));

  frm()->GetRoutingManager().AddRoutePoint(std::move(data), reorderIntermediatePoints);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRemoveRoutePoints(JNIEnv * env, jclass)
{
  frm()->GetRoutingManager().RemoveRoutePoints();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRemoveRoutePoint(JNIEnv * env, jclass, jobject markType,
                                                                                 jint intermediateIndex)
{
  frm()->GetRoutingManager().RemoveRoutePoint(GetRouteMarkType(env, markType), static_cast<size_t>(intermediateIndex));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRemoveIntermediateRoutePoints(JNIEnv * env, jclass)
{
  frm()->GetRoutingManager().RemoveIntermediateRoutePoints();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeCouldAddIntermediatePoint(JNIEnv * env, jclass)
{
  return frm()->GetRoutingManager().CouldAddIntermediatePoint();
}

JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRoutePoints(JNIEnv * env, jclass)
{
  return CreateRouteMarkDataArray(env, frm()->GetRoutingManager().GetRoutePoints());
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetIntermediateStopsProgress(JNIEnv * env, jclass)
{
  return CreateIntermediateStopsProgressArray(env, frm()->GetRoutingManager());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeMoveRoutePoint(JNIEnv * env, jclass, jint currentIndex,
                                                                               jint targetIndex)
{
  frm()->GetRoutingManager().MoveRoutePoint(currentIndex, targetIndex);
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRoutePlan(JNIEnv * env, jclass, jstring language)
{
  std::string nativeLanguage = jni::ToNativeString(env, language);
  auto const plan = frm()->GetRoutingManager().GetRoutePlan(nativeLanguage);
  if (!plan)
    return nullptr;

  return ToJavaRoutePlan(env, *plan);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativePreviewTurn(JNIEnv *, jclass, jint segmentIndex)
{
  if (segmentIndex < 0)
    return;

  frm()->PreviewTurn(static_cast<uint32_t>(segmentIndex));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeClearPreviewedTurn(JNIEnv *, jclass)
{
  frm()->GetRoutingManager().ClearPreviewedTurn();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsPreviewingTurn(JNIEnv *, jclass)
{
  return static_cast<jboolean>(frm()->GetRoutingManager().IsPreviewingTurn());
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeGetTransitRouteInfo(JNIEnv * env, jclass)
{
  return CreateTransitRouteInfo(env, frm()->GetRoutingManager().GetTransitRouteInfo());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeReloadWorldMaps(JNIEnv * env, jclass)
{
  g_framework->ReloadWorldMaps();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsDayTime(JNIEnv * env, jclass,
                                                                              jlong utcTimeSeconds, jdouble lat,
                                                                              jdouble lon)
{
  DayTimeType const dt = GetDayTime(static_cast<time_t>(utcTimeSeconds), lat, lon);
  return (dt == DayTimeType::Day || dt == DayTimeType::PolarDay);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSet3dMode(JNIEnv * env, jclass, jboolean allow,
                                                                          jboolean allowBuildings)
{
  bool const allow3d = static_cast<bool>(allow);
  bool const allow3dBuildings = static_cast<bool>(allowBuildings);

  g_framework->Save3dMode(allow3d, allow3dBuildings);
  g_framework->Set3dMode(allow3d, allow3dBuildings);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetCarScreenMode(JNIEnv * env, jclass, jboolean enabled)
{
  if (g_framework)
    frm()->SetCarScreenMode(static_cast<bool>(enabled));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeGet3dMode(JNIEnv * env, jclass, jobject result)
{
  bool enabled;
  bool buildings;
  g_framework->Get3dMode(enabled, buildings);

  static jclass const resultClass = env->GetObjectClass(result);

  static jfieldID const enabledField = env->GetFieldID(resultClass, "enabled", "Z");
  env->SetBooleanField(result, enabledField, enabled);

  static jfieldID const buildingsField = env->GetFieldID(resultClass, "buildings", "Z");
  env->SetBooleanField(result, buildingsField, buildings);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetCustomMapDownloadUrl(JNIEnv * env, jclass,
                                                                                        jstring url)
{
  std::string nativeUrl = jni::ToNativeString(env, url);
  GetPlatform().SetCustomMapServerUrl(nativeUrl);

  if (g_framework)
    frm()->GetStorage().ResetMapDownloadMetaConfig();
  else
    LOG(LINFO, ("nativeSetCustomMapDownloadUrl: framework not created yet, skipping ResetMapDownloadMetaConfig"));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetAutoZoomEnabled(JNIEnv * env, jclass,
                                                                                   jboolean enabled)
{
  bool const autoZoomEnabled = static_cast<bool>(enabled);
  frm()->SaveAutoZoom(autoZoomEnabled);
  frm()->AllowAutoZoom(autoZoomEnabled);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetTransitSchemeEnabled(JNIEnv * env, jclass,
                                                                                        jboolean enabled)
{
  if (enabled)
  {
    frm()->SwitchToMapMode(MapMode::PublicTransport);
    frm()->PublicTransportMapModeSetTransitLines(true);
  }
  else
  {
    frm()->PublicTransportMapModeSetTransitLines(false);
    if (frm()->CurrentMapMode() == MapMode::PublicTransport)
      frm()->SwitchToMapMode(MapMode::Default);
  }
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsTransitSchemeEnabled(JNIEnv * env, jclass)
{
  return static_cast<jboolean>(frm()->PublicTransportMapModeHasTransitLines());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetIsolinesLayerEnabled(JNIEnv * env, jclass,
                                                                                        jboolean enabled)
{
  frm()->SetContourLinesLayer(static_cast<bool>(enabled));
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsIsolinesLayerEnabled(JNIEnv * env, jclass)
{
  return static_cast<jboolean>(frm()->HasContourLinesLayer());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetOutdoorsLayerEnabled(JNIEnv * env, jclass,
                                                                                        jboolean enabled)
{
  frm()->SetOutdoorLayer(static_cast<bool>(enabled));
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsOutdoorsLayerEnabled(JNIEnv * env, jclass)
{
  return static_cast<jboolean>(frm()->HasOutdoorLayer());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSwitchToUsingVehicleStyle(JNIEnv * env, jclass,
                                                                                          jboolean enabled)
{
  frm()->SwitchToUsingVehicleStyle(static_cast<bool>(enabled));
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsUsingVehicleStyle(JNIEnv * env, jclass)
{
  return static_cast<jboolean>(frm()->IsUsingVehicleStyle());
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeGetAutoZoomEnabled(JNIEnv *, jclass)
{
  return frm()->LoadAutoZoom();
}

// static void nativeZoomToPoint(double lat, double lon, int zoom, boolean animate);
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeZoomToPoint(JNIEnv * env, jclass, jdouble lat,
                                                                            jdouble lon, jint zoom, jboolean animate)
{
  g_framework->Scale(m2::PointD(mercator::FromLatLon(lat, lon)), zoom, animate);
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeDeleteBookmarkFromMapObject(JNIEnv * env, jclass)
{
  if (!frm()->HasPlacePageInfo())
    return nullptr;

  place_page::Info const & info = g_framework->GetPlacePageInfo();
  auto const bookmarkId = info.GetBookmarkId();
  frm()->GetBookmarkManager().GetEditSession().DeleteBookmark(bookmarkId);

  auto buildInfo = info.GetBuildInfo();
  buildInfo.m_match = place_page::BuildInfo::Match::FeatureOnly;
  buildInfo.m_userMarkId = kml::kInvalidMarkId;
  buildInfo.m_source = place_page::BuildInfo::Source::Other;
  frm()->UpdatePlacePageInfoForCurrentSelection(buildInfo);

  return usermark_helper::CreateMapObject(env, g_framework->GetPlacePageInfo());
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetPoiContactUrl(JNIEnv * env, jclass, jint id)
{
  auto const metaID = static_cast<osm::MapObject::MetadataID>(id);
  string_view const value = g_framework->GetPlacePageInfo().GetMetadata(metaID);
  if (osm::isSocialContactTag(metaID))
    return jni::ToJavaString(env, osm::socialContactToURL(metaID, value));
  return jni::ToJavaString(env, value);
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsDownloadedMapAtScreenCenter(JNIEnv *, jclass)
{
  ::Framework * fr = frm();
  return storage::IsPointCoveredByDownloadedMaps(fr->GetViewportCenter(), fr->GetStorage(), fr->GetCountryInfoGetter());
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetActiveObjectFormattedCuisine(JNIEnv * env, jclass)
{
  ::Framework * frm = g_framework->NativeFramework();
  if (!frm->HasPlacePageInfo())
    return {};

  return jni::ToJavaString(env, g_framework->GetPlacePageInfo().FormatCuisines());
}

JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetActiveObjectChargeSockets(JNIEnv * env,
                                                                                                     jclass)
{
  auto sockets = g_framework->GetPlacePageInfo().GetChargeSockets();

  jclass descClass = env->FindClass("app/organicmaps/sdk/bookmarks/data/ChargeSocketDescriptor");
  jmethodID ctor = env->GetMethodID(descClass, "<init>", "(Ljava/lang/String;ID)V");

  // Create a Java array
  jobjectArray result = env->NewObjectArray(sockets.size(), descClass, nullptr);

  for (size_t i = 0; i < sockets.size(); ++i)
  {
    auto const & s = sockets[i];

    jstring jType = env->NewStringUTF(s.type.c_str());
    jobject jDesc = env->NewObject(descClass, ctor, jType, (jint)s.count, (jdouble)s.power);

    env->SetObjectArrayElement(result, i, jDesc);

    env->DeleteLocalRef(jType);
    env->DeleteLocalRef(jDesc);
  }

  return result;
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetVisibleRect(JNIEnv * env, jclass, jint left,
                                                                               jint top, jint right, jint bottom)
{
  frm()->SetVisibleViewport(m2::RectD(left, top, right, bottom));
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsRouteFinished(JNIEnv * env, jclass)
{
  return frm()->GetRoutingManager().IsRouteFinished();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRunFirstLaunchAnimation(JNIEnv * env, jclass)
{
  frm()->RunFirstLaunchAnimation();
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeOpenRoutePointsTransaction(JNIEnv * env, jclass)
{
  return frm()->GetRoutingManager().OpenRoutePointsTransaction();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeApplyRoutePointsTransaction(JNIEnv * env, jclass,
                                                                                            jint transactionId)
{
  frm()->GetRoutingManager().ApplyRoutePointsTransaction(transactionId);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeCancelRoutePointsTransaction(JNIEnv * env, jclass,
                                                                                             jint transactionId)
{
  frm()->GetRoutingManager().CancelRoutePointsTransaction(transactionId);
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeInvalidRoutePointsTransactionId(JNIEnv * env, jclass)
{
  return frm()->GetRoutingManager().InvalidRoutePointsTransactionId();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeHasSavedRoutePoints(JNIEnv *, jclass)
{
  return frm()->GetRoutingManager().HasSavedRoutePoints();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeLoadRoutePoints(JNIEnv *, jclass)
{
  frm()->GetRoutingManager().LoadRoutePoints(g_loadRouteHandler);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSaveRoutePoints(JNIEnv *, jclass)
{
  frm()->GetRoutingManager().SaveRoutePoints();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeDeleteSavedRoutePoints(JNIEnv *, jclass)
{
  frm()->GetRoutingManager().DeleteSavedRoutePoints();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeShowFeature(JNIEnv * env, jclass, jobject featureId)
{
  auto const f = g_framework->BuildFeatureId(env, featureId);

  if (f.IsValid())
    frm()->ShowFeature(f);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeMakeCrash(JNIEnv * env, jclass type)
{
  CHECK(false, ("Diagnostic native crash!"));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetPowerManagerFacility(JNIEnv *, jclass,
                                                                                        jint facilityType,
                                                                                        jboolean state)
{
  frm()->GetPowerManager().SetFacility(static_cast<power_management::Facility>(facilityType), static_cast<bool>(state));
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeGetPowerManagerScheme(JNIEnv *, jclass)
{
  return static_cast<jint>(frm()->GetPowerManager().GetScheme());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetPowerManagerScheme(JNIEnv *, jclass, jint schemeType)
{
  frm()->GetPowerManager().SetScheme(static_cast<power_management::Scheme>(schemeType));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetViewportCenter(JNIEnv *, jclass, jdouble lat,
                                                                                  jdouble lon, jint zoom)
{
  // isAnim = true because of previous nativeSetChoosePositionMode animations.
  frm()->SetViewportCenter(mercator::FromLatLon(lat, lon), static_cast<int>(zoom), true /* isAnim */);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeStopLocationFollow(JNIEnv *, jclass)
{
  frm()->StopLocationFollow();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetSearchViewport(JNIEnv *, jclass, jdouble lat,
                                                                                  jdouble lon, jint zoom)
{
  auto const center = mercator::FromLatLon(static_cast<double>(lat), static_cast<double>(lon));
  auto const rect = df::GetRectForDrawScale(static_cast<int>(zoom), center);
  frm()->GetSearchAPI().OnViewportChanged(rect);
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeHasPlacePageInfo(JNIEnv *, jclass)
{
  return static_cast<jboolean>(frm()->HasPlacePageInfo());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeMemoryWarning(JNIEnv *, jclass)
{
  return frm()->MemoryWarning();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetShowBookmarkLabels(JNIEnv *, jclass,
                                                                                       jboolean show)
{
  frm()->SetShowBookmarkLabels(show);
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeGetShowBookmarkLabels(JNIEnv *, jclass)
{
  return Framework::GetShowBookmarkLabels();
}
}  // extern "C"
