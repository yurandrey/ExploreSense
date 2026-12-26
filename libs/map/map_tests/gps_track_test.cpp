#include "testing/testing.hpp"

#include "map/gps_track.hpp"

#include "platform/platform.hpp"

#include "coding/file_writer.hpp"
#include "coding/reader.hpp"
#include "coding/writer.hpp"
#include "kml/serdes.hpp"
#include "kml/serdes_common.hpp"
#include "kml/serdes_gpx.hpp"

#include "geometry/latlon.hpp"

#include "base/file_name_utils.hpp"
#include "base/logging.hpp"
#include "base/scope_guard.hpp"

#include <chrono>
#include <functional>
#include <future>
#include <utility>
#include <vector>

namespace gps_track_test
{
using namespace std;
using namespace std::chrono;

inline location::GpsInfo Make(double timestamp, ms::LatLon const & ll, double speed)
{
  location::GpsInfo info;
  info.m_timestamp = timestamp;
  info.m_speed = speed;
  info.m_latitude = ll.m_lat;
  info.m_longitude = ll.m_lon;
  info.m_horizontalAccuracy = 15;
  info.m_source = location::EAndroidNative;
  return info;
}

inline string GetGpsTrackFilePath()
{
  return base::JoinPath(GetPlatform().WritableDir(), "gpstrack_test.bin");
}

class GpsTrackCallback
{
public:
  GpsTrackCallback() : m_toRemove(make_pair(GpsTrack::kInvalidId, GpsTrack::kInvalidId)), m_gotCallback(false) {}
  void OnUpdate(vector<pair<size_t, location::GpsInfo>> && toAdd, pair<size_t, size_t> const & toRemove)
  {
    m_toAdd = std::move(toAdd);
    m_toRemove = toRemove;

    lock_guard<mutex> lg(m_mutex);
    m_gotCallback = true;
    m_cv.notify_one();
  }
  void Reset()
  {
    m_toAdd.clear();
    m_toRemove = make_pair(GpsTrack::kInvalidId, GpsTrack::kInvalidId);

    lock_guard<mutex> lg(m_mutex);
    m_gotCallback = false;
  }
  bool WaitForCallback(seconds t)
  {
    unique_lock<mutex> ul(m_mutex);
    return m_cv.wait_for(ul, t, [this]() -> bool { return m_gotCallback; });
  }

  vector<pair<size_t, location::GpsInfo>> m_toAdd;
  pair<size_t, size_t> m_toRemove;

private:
  mutex m_mutex;
  condition_variable m_cv;
  bool m_gotCallback;
};

seconds const kWaitForCallbackTimeout = seconds(5);

UNIT_TEST(GpsTrack_ReadBeforeInitialization)
{
  GpsTrack track(GetGpsTrackFilePath());
  TEST_EQUAL(track.GetElevationInfo().GetSize(), 0, ());
  TEST_EQUAL(track.GetTrackStatistics().m_length, 0.0, ());
  TEST_EQUAL(track.GetSize(), 0, ());
  TEST(track.IsEmpty(), ());
  track.ForEachPoint([](location::GpsInfo const &, size_t)
  {
    TEST(false, ("An uninitialized track must be empty"));
    return true;
  });
}

UNIT_TEST(GpsTrack_ElevationSnapshot)
{
  string const filePath = GetGpsTrackFilePath();
  FileWriter::DeleteFileX(filePath);
  SCOPE_GUARD(gpsTestFileDeleter, bind(FileWriter::DeleteFileX, filePath));

  // Keep callback state alive until the track's worker has joined.
  promise<size_t> recorded;
  promise<size_t> cleared;
  auto recordedResult = recorded.get_future();
  auto clearedResult = cleared.get_future();
  GpsTrack track(filePath);
  track.SetCallback([&](auto && toAdd, auto const &, TrackStatistics const &)
  {
    // Callbacks must be able to read snapshots without deadlocking.
    auto const size = track.GetElevationInfo().GetSize();
    if (toAdd.empty())
      cleared.set_value(size);
    else
      recorded.set_value(size);
  });

  auto first = Make(1, ms::LatLon(0, 0), 1);
  first.m_altitude = 10;
  auto second = Make(2, ms::LatLon(0, 0.001), 1);
  second.m_altitude = 20;
  track.AddPoints({first, second});
  TEST(recordedResult.wait_for(kWaitForCallbackTimeout) == future_status::ready, ());
  TEST_EQUAL(recordedResult.get(), 2, ());

  auto const & snapshot = track.GetElevationInfo();
  TEST_EQUAL(snapshot.GetSize(), 2, ());
  size_t visited = 0;
  track.ForEachPoint([&](location::GpsInfo const & point, size_t id)
  {
    TEST_EQUAL(track.GetSize(), 2, ("Point callbacks must run without holding the collection lock"));
    TEST_EQUAL(id, 0, ());
    TEST_EQUAL(point.m_altitude, 10, ());
    ++visited;
    return false;
  });
  TEST_EQUAL(visited, 1, ());
  track.Clear();
  TEST(clearedResult.wait_for(kWaitForCallbackTimeout) == future_status::ready, ());
  TEST_EQUAL(clearedResult.get(), 0, ());
  TEST_EQUAL(track.GetElevationInfo().GetSize(), 0, ());
  TEST_EQUAL(snapshot.GetSize(), 2, ("Clearing the worker collection must not change an existing snapshot"));
  TEST_EQUAL(snapshot.GetPoints()[1].m_point.GetAltitude(), 20, ());
}

UNIT_TEST(GpsTrack_PreselectedSamplesFlushAndRecoverWithoutRenderer)
{
  string const filePath = GetGpsTrackFilePath();
  FileWriter::DeleteFileX(filePath);
  SCOPE_GUARD(gpsTestFileDeleter, bind(FileWriter::DeleteFileX, filePath));
  auto a = Make(10, ms::LatLon(0, 0), -1);
  auto b = Make(15, ms::LatLon(0, 0), -1);
  a.m_source = b.m_source = location::EAndroidTrackSample;
  {
    GpsTrack track(filePath, make_unique<GpsTrackFilter>());
    track.AddPoints({a,b});
    track.Flush();
    TEST_EQUAL(track.GetSize(), 2, ());
    TEST_EQUAL(track.GetLastTimestamp(), 15.0, ());
  }
  {
    GpsTrack track(filePath, make_unique<GpsTrackFilter>());
    track.Flush();
    TEST_EQUAL(track.GetSize(), 2, ());
    TEST_EQUAL(track.GetLastTimestamp(), 15.0, ());
    track.Clear();
    track.Flush();
    TEST(track.IsEmpty(), ());
    track.AddPoint(a);
    track.Flush();
    TEST_EQUAL(track.GetSize(), 1, ());
  }
}

UNIT_TEST(GpsTrack_SegmentsSurviveStorageAndExcludeGaps)
{
  string const filePath = GetGpsTrackFilePath();
  FileWriter::DeleteFileX(filePath);
  SCOPE_GUARD(gpsTestFileDeleter, bind(FileWriter::DeleteFileX, filePath));
  auto a=Make(10,ms::LatLon(0,0),-1);
  auto b=Make(15,ms::LatLon(0,0.001),-1);
  auto c=Make(1000,ms::LatLon(20,20),-1);
  auto d=Make(1005,ms::LatLon(20,20.001),-1);
  auto e=Make(2000,ms::LatLon(40,40),-1);
  a.m_source=c.m_source=e.m_source=location::EAndroidTrackSegmentStart;
  b.m_source=d.m_source=location::EAndroidTrackSample;
  a.m_altitude=10; b.m_altitude=20; c.m_altitude=1000; d.m_altitude=990; e.m_altitude=5;
  {
    GpsTrack track(filePath,make_unique<GpsTrackFilter>());
    track.AddPoints({a,b,c});
    track.Flush();
    track.AddPoints({d,e});
    track.Flush();
  }
  {
    GpsTrack track(filePath,make_unique<GpsTrackFilter>());
    track.Flush();
    TEST_EQUAL(track.GetSize(),5,());
    TEST(!track.IsEmpty(),());
    auto const stats=track.GetTrackStatistics();
    TEST_EQUAL(stats.m_duration,10,());
    TEST_EQUAL(stats.m_ascent,10,());
    TEST_EQUAL(stats.m_descent,10,());
    TEST(stats.m_length > 200 && stats.m_length < 230,());
    auto const geometry=track.GetSaveGeometry();
    TEST_EQUAL(geometry.m_lines.size(),2,());
    TEST_EQUAL(geometry.m_lines[0].size(),2,());
    TEST_EQUAL(geometry.m_timestamps[1][0],1000,());
    auto const elevation=track.GetElevationInfo();
    TEST_EQUAL(elevation.GetSegmentsDistances().size(),2,());
    TEST_EQUAL(elevation.GetPoints()[1].m_distance,elevation.GetPoints()[2].m_distance,());
    track.Clear();
    track.Flush();
    track.AddPoints({a,c,e});
    track.Flush();
    TEST(track.IsEmpty(),());
    TEST(track.GetSaveGeometry().m_lines.empty(),());
  }
}

UNIT_TEST(GpsTrack_StorageFailureIsReportedAndMemoryRetained)
{
  // A file in a missing parent directory cannot be opened for writing.
  string const path=base::JoinPath(GetGpsTrackFilePath(),"missing","track.bin");
  GpsTrack track(path);
  auto a=Make(10,ms::LatLon(0,0),1);
  auto b=Make(15,ms::LatLon(0,0.001),1);
  track.AddPoints({a,b});
  track.Flush();
  TEST(track.HasStorageError(),());
  TEST_EQUAL(track.GetSize(),2,());
  track.Clear();
  track.Flush();
  TEST(track.HasStorageError(),());
  TEST_EQUAL(track.GetSize(),2,());
}

UNIT_TEST(GpsTrack_SegmentsAndMissingHeightSurviveKmlAndGpx)
{
  GpsTrackCollection collection;
  auto a=Make(1000,ms::LatLon(10,10),1);
  auto b=Make(1005,ms::LatLon(10,10.001),1);
  auto c=Make(2000,ms::LatLon(20,20),1);
  auto d=Make(2005,ms::LatLon(20,20.001),1);
  a.m_source=c.m_source=location::EAndroidTrackSegmentStart;
  b.m_source=d.m_source=location::EAndroidTrackSample;
  a.m_altitude=geometry::kInvalidAltitude; b.m_altitude=0;
  c.m_altitude=123; d.m_altitude=geometry::kInvalidAltitude;
  collection.Add({a,b,c,d});
  kml::FileData data;
  kml::TrackData track;
  kml::SetDefaultStr(track.m_name,"Segments");
  track.m_layers={{kml::kDefaultTrackWidth,{kml::PredefinedColor::None,kml::kDefaultTrackColor}}};
  track.m_geometry=collection.GetSaveGeometry();
  std::string const rests="1;1010000,1040000,30000,0,1005000,10,10.001";
  track.m_properties["exploresense_rest_stops_v1"]=rests;
  data.m_tracksData.emplace_back(std::move(track));
  for (bool gpx : {false,true})
  {
    string serialized;
    MemWriter<string> writer(serialized);
    if (gpx)
      kml::gpx::SerializerGpx(data).Serialize(writer);
    else
      kml::SerializerKml(data).Serialize(writer);
    kml::FileData restored;
    if (gpx)
      kml::DeserializerGpx(restored).Deserialize(MemReader(serialized));
    else
      kml::DeserializerKml(restored).Deserialize(MemReader(serialized));
    TEST_EQUAL(restored.m_tracksData.size(),1,());
    TEST_EQUAL(restored.m_tracksData[0].m_properties.at("exploresense_rest_stops_v1"),rests,());
    auto const & restoredGeometry=restored.m_tracksData[0].m_geometry;
    TEST_EQUAL(restoredGeometry.m_lines.size(),2,());
    TEST_EQUAL(restoredGeometry.m_lines[0].size(),2,());
    TEST_EQUAL(restoredGeometry.m_lines[1].size(),2,());
    TEST_EQUAL(restoredGeometry.m_timestamps[0],(kml::MultiGeometry::TimeT{1000,1005}),());
    TEST_EQUAL(restoredGeometry.m_timestamps[1],(kml::MultiGeometry::TimeT{2000,2005}),());
    TEST_EQUAL(restoredGeometry.m_lines[0][0].GetAltitude(),geometry::kInvalidAltitude,());
    TEST_EQUAL(restoredGeometry.m_lines[0][1].GetAltitude(),0,());
    TEST_EQUAL(restoredGeometry.m_lines[1][0].GetAltitude(),123,());
    TEST_EQUAL(restoredGeometry.m_lines[1][1].GetAltitude(),geometry::kInvalidAltitude,());
  }
}

UNIT_TEST(GpsTrack_RestEventsPersistOutsideGeometry)
{
  string const path=GetGpsTrackFilePath();
  FileWriter::DeleteFileX(path);
  SCOPE_GUARD(remove,bind(FileWriter::DeleteFileX,path));
  auto a=Make(1000,ms::LatLon(10,10),1);
  auto b=Make(1005,ms::LatLon(10,10.001),1);
  auto begin=Make(1010,ms::LatLon(0,0),-1);
  auto end=Make(1040,ms::LatLon(0,0),30);
  auto c=Make(1045,ms::LatLon(20,20),1);
  auto d=Make(1050,ms::LatLon(20,20.001),1);
  a.m_source=location::EAndroidTrackSegmentStart;
  b.m_source=c.m_source=d.m_source=location::EAndroidTrackSample;
  begin.m_source=location::EAndroidTrackRestStart;
  end.m_source=location::EAndroidTrackRestEnd;
  {
    GpsTrack track(path,make_unique<GpsTrackFilter>());
    track.AddPoints({a,b,begin});
    track.Flush();
    TEST_EQUAL(track.GetSize(),2,());
    TEST_EQUAL(track.GetOpenRestStart(),1010,());
  }
  {
    GpsTrack track(path,make_unique<GpsTrackFilter>());
    track.Flush();
    TEST_EQUAL(track.GetOpenRestStart(),1010,());
    track.AddPoints({end,c,d});
    track.Flush();
    TEST_EQUAL(track.GetOpenRestStart(),0,());
    TEST_EQUAL(track.GetSize(),4,());
    TEST_EQUAL(track.GetTrackStatistics().m_duration,10,());
    TEST_EQUAL(track.GetSaveGeometry().m_lines.size(),2,());
    TEST(track.GetRestInfo().find("1;1010000,1040000,30000,0,1005000,10,")==0,());
    track.Clear();
    track.Flush();
    TEST(track.GetRestInfo().empty(),());
  }
}

UNIT_TEST(GpsTrack_MeasurementsAreNotGeometry)
{
  string const path=GetGpsTrackFilePath();
  FileWriter::DeleteFileX(path);
  SCOPE_GUARD(remove,bind(FileWriter::DeleteFileX,path));
  auto a=Make(1000,ms::LatLon(10,10),1);
  auto b=Make(1005,ms::LatLon(10,10.001),1);
  auto c=Make(2000,ms::LatLon(20,20),1);
  a.m_source=c.m_source=location::EAndroidTrackSegmentStart;
  b.m_source=location::EAndroidTrackSample;
  auto m=a;
  m.m_source=location::EAndroidTrackMeasurement;
  m.m_latitude=1; m.m_longitude=1; m.m_altitude=101325;
  m.m_speed=-1; m.m_bearing=-100; m.m_horizontalAccuracy=0;
  auto orphan=m; orphan.m_timestamp=999;
  auto single=m; single.m_timestamp=2000;
  {
    GpsTrack track(path,make_unique<GpsTrackFilter>());
    track.AddPoints({orphan,a,m,m,b,c,single});
    track.Flush();
  }
  {
    GpsTrack track(path,make_unique<GpsTrackFilter>());
    track.Flush();
    TEST_EQUAL(track.GetSize(),3,());
    TEST_EQUAL(track.GetSaveGeometry().m_lines.size(),1,());
    TEST_EQUAL(track.GetMeasurementInfo(),"1;1000000,0,0,1,101325,-1,-100,1,0",());
    TEST_EQUAL(track.GetTrackStatistics().m_duration,5,());
    track.Clear();
    track.Flush();
    TEST(track.GetMeasurementInfo().empty(),());
  }
}

UNIT_TEST(GpsTrack_Simple)
{
  string const filePath = GetGpsTrackFilePath();
  SCOPE_GUARD(gpsTestFileDeleter, bind(FileWriter::DeleteFileX, filePath));
  FileWriter::DeleteFileX(filePath);

  time_t const t = system_clock::to_time_t(system_clock::now());
  double const timestamp = t;
  LOG(LINFO, ("Timestamp", ctime(&t), timestamp));

  size_t const writeItemCount = 50000;

  vector<location::GpsInfo> points;
  points.reserve(writeItemCount);
  for (size_t i = 0; i < writeItemCount; ++i)
    points.emplace_back(Make(timestamp + i, ms::LatLon(-90.0 + i, -180.0 + i), 10 + i));

  // Store points
  {
    GpsTrack track(filePath);

    track.AddPoints(points);

    GpsTrackCallback callback;

    track.SetCallback(bind(&GpsTrackCallback::OnUpdate, &callback, placeholders::_1, placeholders::_2));

    TEST(callback.WaitForCallback(kWaitForCallbackTimeout), ());

    TEST_EQUAL(callback.m_toRemove.first, GpsTrack::kInvalidId, ());
    TEST_EQUAL(callback.m_toRemove.second, GpsTrack::kInvalidId, ());
    TEST_EQUAL(callback.m_toAdd.size(), writeItemCount, ());
    for (size_t i = 0; i < writeItemCount; ++i)
    {
      TEST_EQUAL(i, callback.m_toAdd[i].first, ());
      TEST_EQUAL(points[i].m_timestamp, callback.m_toAdd[i].second.m_timestamp, ());
      TEST_EQUAL(points[i].m_speed, callback.m_toAdd[i].second.m_speed, ());
      TEST_EQUAL(points[i].m_latitude, callback.m_toAdd[i].second.m_latitude, ());
      TEST_EQUAL(points[i].m_longitude, callback.m_toAdd[i].second.m_longitude, ());
    }
  }

  // Restore points
  {
    GpsTrack track(filePath);

    GpsTrackCallback callback;

    track.SetCallback(bind(&GpsTrackCallback::OnUpdate, &callback, placeholders::_1, placeholders::_2));

    TEST(callback.WaitForCallback(kWaitForCallbackTimeout), ());

    TEST_EQUAL(callback.m_toRemove.first, GpsTrack::kInvalidId, ());
    TEST_EQUAL(callback.m_toRemove.second, GpsTrack::kInvalidId, ());
    TEST_EQUAL(callback.m_toAdd.size(), writeItemCount, ());
    for (size_t i = 0; i < writeItemCount; ++i)
    {
      TEST_EQUAL(i, callback.m_toAdd[i].first, ());
      TEST_EQUAL(points[i].m_timestamp, callback.m_toAdd[i].second.m_timestamp, ());
      TEST_EQUAL(points[i].m_speed, callback.m_toAdd[i].second.m_speed, ());
      TEST_EQUAL(points[i].m_latitude, callback.m_toAdd[i].second.m_latitude, ());
      TEST_EQUAL(points[i].m_longitude, callback.m_toAdd[i].second.m_longitude, ());
    }
  }
}
}  // namespace gps_track_test
