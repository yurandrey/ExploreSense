#pragma once

#include "map/gps_track.hpp"

#include <atomic>
#include <functional>
#include <utility>
#include <vector>

struct TrackStatistics;

namespace location
{
class GpsInfo;
}  // namespace location

class GpsTracker
{
public:
  static GpsTracker & Instance();

  bool IsEnabled() const;
  void SetEnabled(bool enabled);
  void Clear(bool discardUnreadable = false);
  void Flush();
  bool HasStorageError() const { return m_track.HasStorageError(); }
  double GetLastTimestamp();
  kml::MultiGeometry GetSaveGeometry() const;
  std::string GetRestInfo() const;
  std::string GetMeasurementInfo() const;
  void AddSampleBatch(std::vector<location::GpsInfo> const & points);
  double GetOpenRestStart() const;
  bool AddRestEvent(location::GpsInfo const & event);

  bool IsEmpty() const;
  size_t GetTrackSize() const;
  TrackStatistics GetTrackStatistics() const;
  ElevationInfo GetElevationInfo() const;

  using TGpsTrackDiffCallback =
      std::function<void(std::vector<std::pair<size_t, location::GpsInfo>> && toAdd,
                         std::pair<size_t, size_t> const & toRemove, TrackStatistics const & trackStatistics)>;

  void Connect(TGpsTrackDiffCallback const & fn);
  void Disconnect();

  void OnLocationUpdated(location::GpsInfo const & info);

  using GpsTrackCallback = std::function<bool(location::GpsInfo const &, size_t)>;
  void ForEachTrackPoint(GpsTrackCallback const & callback) const;

private:
  GpsTracker();

  std::atomic<bool> m_enabled;
  GpsTrack m_track;
};
