#include "map/gps_tracker.hpp"

#include "map/gps_track_filter.hpp"
#include "map/track_statistics.hpp"

#include "platform/platform.hpp"
#include "platform/settings.hpp"

#include "base/assert.hpp"
#include "base/file_name_utils.hpp"

#include <string>

#include "defines.hpp"

using namespace std::chrono;

namespace
{

char constexpr kEnabledKey[] = "GpsTrackingEnabled";

inline std::string GetFilePath()
{
  return base::JoinPath(GetPlatform().WritableDir(), GPS_TRACK_FILENAME);
}

inline bool GetSettingsIsEnabled()
{
  bool enabled;
  if (!settings::Get(kEnabledKey, enabled))
    enabled = false;
  return enabled;
}

inline void SetSettingsIsEnabled(bool enabled)
{
  settings::Set(kEnabledKey, enabled);
}

}  // namespace

GpsTracker & GpsTracker::Instance()
{
  static GpsTracker instance;
  return instance;
}

GpsTracker::GpsTracker() : m_enabled(GetSettingsIsEnabled()), m_track(GetFilePath(), std::make_unique<GpsTrackFilter>())
{}

void GpsTracker::SetEnabled(bool enabled)
{
  if (enabled == m_enabled)
    return;

  if (enabled)
  {
    m_track.Clear();
    m_track.Flush();
    if (m_track.HasStorageError())
      return;
    SetSettingsIsEnabled(true);
    m_enabled = true;
  }
  else
  {
    m_enabled = false;
    m_track.Flush();
    SetSettingsIsEnabled(false);
  }
}

void GpsTracker::Clear(bool discardUnreadable)
{
  m_track.Clear(discardUnreadable);
  m_track.Flush();
}

void GpsTracker::Flush()
{
  m_track.Flush();
}

double GpsTracker::GetLastTimestamp()
{
  m_track.Flush();
  return m_track.GetLastTimestamp();
}

kml::MultiGeometry GpsTracker::GetSaveGeometry() const
{
  return m_track.GetSaveGeometry();
}

std::string GpsTracker::GetRestInfo() const
{
  return m_track.GetRestInfo();
}

std::string GpsTracker::GetMeasurementInfo() const
{
  return m_track.GetMeasurementInfo();
}

void GpsTracker::AddSampleBatch(std::vector<location::GpsInfo> const & points)
{
  if (m_enabled && !m_track.HasStorageError())
    m_track.AddPoints(points);
}

double GpsTracker::GetOpenRestStart() const
{
  return m_track.GetOpenRestStart();
}

bool GpsTracker::AddRestEvent(location::GpsInfo const & event)
{
  m_track.Flush();
  if (!m_enabled || m_track.HasStorageError() || !event.IsTrackRestEvent())
    return false;
  bool const beginning=event.m_source==location::EAndroidTrackRestStart;
  if (beginning==(m_track.GetOpenRestStart()>0))
    return false;
  m_track.AddPoint(event);
  m_track.Flush();
  return !m_track.HasStorageError() && beginning==(m_track.GetOpenRestStart()>0);
}

bool GpsTracker::IsEnabled() const
{
  return m_enabled;
}

bool GpsTracker::IsEmpty() const
{
  return m_track.IsEmpty();
}

size_t GpsTracker::GetTrackSize() const
{
  return m_track.GetSize();
}

TrackStatistics GpsTracker::GetTrackStatistics() const
{
  return m_track.GetTrackStatistics();
}

ElevationInfo GpsTracker::GetElevationInfo() const
{
  return m_track.GetElevationInfo();
}

void GpsTracker::Connect(TGpsTrackDiffCallback const & fn)
{
  m_track.SetCallback(fn);
}

void GpsTracker::Disconnect()
{
  m_track.SetCallback(nullptr);
}

void GpsTracker::OnLocationUpdated(location::GpsInfo const & info)
{
  if (!m_enabled || m_track.HasStorageError())
    return;
  m_track.AddPoint(info);
}

void GpsTracker::ForEachTrackPoint(GpsTrackCallback const & callback) const
{
  CHECK(callback != nullptr, ("Callback should be provided"));
  m_track.ForEachPoint(callback);
}
