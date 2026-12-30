#include "map/gps_track_collection.hpp"
#include "kml/exploresense_measurements.hpp"

#include "base/assert.hpp"
#include "geometry/mercator.hpp"

#include <algorithm>
#include <cmath>
#include <iomanip>
#include <locale>
#include <sstream>

namespace
{

// Simple rollbacker which restores deque state
template <typename T>
class Rollbacker
{
public:
  Rollbacker(std::deque<T> & cont) : m_cont(&cont), m_size(cont.size()) {}
  ~Rollbacker()
  {
    if (m_cont && m_cont->size() > m_size)
      m_cont->erase(m_cont->begin() + m_size, m_cont->end());
  }
  void Reset() { m_cont = nullptr; }

private:
  std::deque<T> * m_cont;
  size_t const m_size;
};

}  // namespace

size_t const GpsTrackCollection::kInvalidId = std::numeric_limits<size_t>::max();

GpsTrackCollection::GpsTrackCollection() : m_lastId(0), m_elevationInfoDirty(true) {}

std::pair<size_t, size_t> GpsTrackCollection::Add(std::vector<TItem> const & items)
{
  size_t startId = m_lastId;
  size_t added = 0;

  // Rollbacker ensure strong guarantee if exception happens while adding items
  Rollbacker<TItem> rollbacker(m_items);

  for (auto item : items)
  {
    if (item.IsTrackMeasurement())
    {
      AddMeasurement(item);
      continue;
    }
    if (item.IsTrackRestEvent())
    {
      AddRestEvent(item);
      continue;
    }
    // A replayed rest is a hard boundary even if an older caller forgot to tag
    // the first sample after it. No samples belong inside an open rest.
    if (GetOpenRestStart()>0)
      continue;
    if (!m_items.empty() && m_items.back().m_timestamp > item.m_timestamp)
      continue;

    if (m_breakAfterRest)
    {
      item.m_source=location::EAndroidTrackSegmentStart;
      m_breakAfterRest=false;
    }
    m_statistics.AddGpsInfoPoint(item);

    if (!m_items.empty() && !item.StartsTrackSegment())
      m_hasDrawableSegment = true;
    m_items.emplace_back(item);
    m_hasMissingAltitude |= item.m_altitude == geometry::kInvalidAltitude;
    ++added;
  }

  m_elevationInfoDirty = true;

  rollbacker.Reset();

  if (0 == added)
  {
    // Invalid timestamp order
    return std::make_pair(kInvalidId, kInvalidId);  // Nothing was added
  }

  m_lastId += added;

  return std::make_pair(startId, startId + added - 1);
}

std::pair<size_t, size_t> GpsTrackCollection::Clear(bool resetIds)
{
  m_measurements.clear();
  m_rests.clear();
  m_breakAfterRest=false;
  if (m_items.empty())
  {
    if (resetIds)
      m_lastId = 0;

    return std::make_pair(kInvalidId, kInvalidId);
  }

  ASSERT_GREATER_OR_EQUAL(m_lastId, m_items.size(), ());

  // Range of evicted items
  auto const res = std::make_pair(m_lastId - m_items.size(), m_lastId - 1);

  m_items.clear();
  m_items.shrink_to_fit();
  m_statistics = {};
  m_elevationInfo = {};
  m_hasMissingAltitude = false;
  m_hasDrawableSegment = false;

  if (resetIds)
    m_lastId = 0;

  return res;
}

size_t GpsTrackCollection::GetSize() const
{
  return m_items.size();
}

ElevationInfo const & GpsTrackCollection::UpdateAndGetElevationInfo()
{
  if (m_hasMissingAltitude)
  {
    // The inherited profile is continuous and cannot represent absent samples safely.
    m_elevationInfo = {};
    m_elevationInfoDirty = false;
    return m_elevationInfo;
  }
  if (!m_elevationInfoDirty)
    return m_elevationInfo;

  auto const elevationInfoSize = m_elevationInfo.GetSize();
  if (elevationInfoSize < m_items.size())
  {
    std::vector<TItem> const missedPoints(m_items.begin() + elevationInfoSize, m_items.end());
    m_elevationInfo.AddGpsPoints(missedPoints);
  }
  m_elevationInfoDirty = false;
  return m_elevationInfo;
}

bool GpsTrackCollection::IsEmpty() const
{
  return !m_hasDrawableSegment;
}

kml::MultiGeometry GpsTrackCollection::GetSaveGeometry() const
{
  kml::MultiGeometry geometry;
  kml::MultiGeometry::LineT line;
  kml::MultiGeometry::TimeT times;
  auto finish = [&]()
  {
    // KML and GPX readers discard single-point track segments. Never manufacture
    // another coordinate or connect two unrelated singletons to make a line.
    if (line.size() >= 2)
    {
      geometry.m_lines.emplace_back(std::move(line));
      geometry.m_timestamps.emplace_back(std::move(times));
    }
    line.clear();
    times.clear();
  };
  for (auto const & item : m_items)
  {
    if (item.StartsTrackSegment())
      finish();
    line.emplace_back(mercator::FromLatLon(item.m_latitude,item.m_longitude),item.m_altitude);
    times.emplace_back(item.m_timestamp);
  }
  finish();
  return geometry;
}

// Rest events share the durable recording stream, but never enter the point
// collection, point IDs, distance, elevation profile or route geometry.
void GpsTrackCollection::AddRestEvent(TItem const & item)
{
  if (!std::isfinite(item.m_timestamp) || item.m_timestamp<=0 || item.m_timestamp>=253402300800.0)
    return;
  if (item.m_source==location::EAndroidTrackRestStart)
  {
    if (GetOpenRestStart()>0)
      return;
    RestStop stop;
    stop.start=item.m_timestamp;
    if (!m_items.empty())
    {
      auto const & anchor=m_items.back();
      stop.anchorTime=anchor.m_timestamp;
      stop.lat=anchor.m_latitude;
      stop.lon=anchor.m_longitude;
    }
    m_rests.emplace_back(stop);
    m_breakAfterRest=true;
    return;
  }
  if (GetOpenRestStart()<=0)
    return;
  auto & stop=m_rests.back();
  stop.end=item.m_timestamp;
  stop.duration=std::isfinite(item.m_speed) && item.m_speed>=0 &&
      item.m_speed<253402300800.0 ? item.m_speed : -1;
  stop.estimated=item.m_bearing==1;
  m_breakAfterRest=true;
}

double GpsTrackCollection::GetOpenRestStart() const
{
  return m_rests.empty() || m_rests.back().end!=0 ? 0 : m_rests.back().start;
}

std::string GpsTrackCollection::GetRestInfo() const
{
  if (m_rests.empty()) return {};
  std::ostringstream out;
  out.imbue(std::locale::classic());
  out << "1" << std::setprecision(17);
  for (auto const & stop : m_rests)
  {
    out << ';' << std::llround(stop.start*1000) << ',' << std::llround(stop.end*1000)
        << ',' << (stop.duration<0 ? -1 : std::llround(stop.duration*1000))
        << ',' << (stop.estimated ? 1 : 0) << ',' << std::llround(stop.anchorTime*1000)
        << ',' << stop.lat << ',' << stop.lon;
  }
  return out.str();
}

void GpsTrackCollection::AddMeasurement(TItem const & item)
{
  // Metadata is accepted only immediately after its recorded point, never
  // during a rest or against an orphaned timestamp.
  if (m_items.empty() || GetOpenRestStart()>0 || m_breakAfterRest ||
      item.m_timestamp!=m_items.back().m_timestamp ||
      !(item.m_latitude>=1 && item.m_latitude<=kml::kExploreSenseMeasurementFields && std::floor(item.m_latitude)==item.m_latitude) ||
      !(item.m_longitude>=1 && item.m_longitude<=5 && std::floor(item.m_longitude)==item.m_longitude) ||
      !std::isfinite(item.m_altitude) ||
      !(item.m_speed==-1 || (std::isfinite(item.m_speed) && item.m_speed>=0)) ||
      !(std::abs(item.m_bearing)<=60000) ||
      !(item.m_horizontalAccuracy==0 || item.m_horizontalAccuracy==1) ||
      !kml::ValidExploreSenseHeightProvenance(static_cast<int>(item.m_latitude), item.m_altitude,
          item.m_speed, item.m_bearing, static_cast<int>(item.m_longitude), item.m_horizontalAccuracy==1))
    return;
  for (auto it=m_measurements.rbegin();it!=m_measurements.rend() && it->m_timestamp==item.m_timestamp;++it)
    if (it->m_latitude==item.m_latitude) return;
  m_measurements.emplace_back(item);
}

std::string GpsTrackCollection::GetMeasurementInfo() const
{
  if (m_measurements.empty()) return {};
  std::ostringstream out;
  out.imbue(std::locale::classic());
  out << "1" << std::setprecision(17);
  size_t segment=0, measurement=0, emitted=0;
  // Indices refer to the exact geometry written by GetSaveGeometry, excluding
  // singleton segments. No second coordinate track is stored.
  for (size_t first=0; first<m_items.size();)
  {
    size_t end=first+1;
    while (end<m_items.size() && !m_items[end].StartsTrackSegment()) ++end;
    bool const retained=end-first>=2;
    for (size_t i=first;i<end;++i)
    {
      auto const time=m_items[i].m_timestamp;
      while (measurement<m_measurements.size() && m_measurements[measurement].m_timestamp<time)
        ++measurement;
      while (measurement<m_measurements.size() && m_measurements[measurement].m_timestamp==time)
      {
        auto const & m=m_measurements[measurement++];
        if (!retained) continue;
        out << ';' << std::llround(time*1000) << ',' << segment << ',' << i-first
            << ',' << static_cast<int>(m.m_latitude) << ',' << m.m_altitude
            << ',' << m.m_speed << ',' << m.m_bearing << ','
            << static_cast<int>(m.m_longitude) << ',' << static_cast<int>(m.m_horizontalAccuracy);
        ++emitted;
      }
    }
    if (retained) ++segment;
    first=end;
  }
  return emitted?out.str():std::string();
}
