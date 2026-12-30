#include "Framework.hpp"

#include "map/gps_tracker.hpp"
#include "map/bookmark_manager.hpp"
#include "map/track.hpp"
#include "kml/exploresense_measurements.hpp"
#include "kml/exploresense_height_provenance.hpp"
#include "kml/exploresense_measurement_graph.hpp"
#include "kml/exploresense_track_analysis.hpp"

#include <limits>

#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "geometry/point_with_altitude.hpp"

#include <chrono>
#include <cmath>

extern "C"
{
JNIEXPORT jlong JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeLastRecordedUtcMs(
    JNIEnv *, jclass)
{
  double const seconds = GpsTracker::Instance().GetLastTimestamp();
  return std::isfinite(seconds) && seconds > 0 && seconds < 253402300800.0
      ? static_cast<jlong>(std::llround(seconds * 1000)) : 0;
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeBeginRest(
    JNIEnv *, jclass, jlong utc)
{
  if (utc<=0 || utc>=253402300800000LL) return false;
  location::GpsInfo event;
  event.m_source=location::EAndroidTrackRestStart;
  event.m_timestamp=static_cast<double>(utc)/1000.0;
  return GpsTracker::Instance().AddRestEvent(event);
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeEndRest(
    JNIEnv *, jclass, jlong utc,jlong duration,jboolean estimated)
{
  if (utc<=0 || utc>=253402300800000LL || duration< -1 || duration>=253402300800000LL)
    return false;
  location::GpsInfo event;
  event.m_source=location::EAndroidTrackRestEnd;
  event.m_timestamp=static_cast<double>(utc)/1000.0;
  event.m_speed=duration<0 ? -1 : static_cast<double>(duration)/1000.0;
  event.m_bearing=estimated ? 1 : 0;
  return GpsTracker::Instance().AddRestEvent(event);
}

JNIEXPORT jlong JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeOpenRestStartMs(JNIEnv *,jclass)
{
  auto & tracker=GpsTracker::Instance();
  if (!tracker.IsEnabled()) return 0;
  tracker.Flush();
  return static_cast<jlong>(std::llround(tracker.GetOpenRestStart()*1000));
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeRestInfo(JNIEnv * env,jclass)
{
  auto & tracker=GpsTracker::Instance();
  if (!tracker.IsEnabled()) return jni::ToJavaString(env,std::string());
  tracker.Flush();
  return jni::ToJavaString(env,tracker.GetRestInfo());
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeSavedRestInfo(
    JNIEnv * env,jclass,jlong id)
{
  auto const * track=frm()->GetBookmarkManager().GetTrack(static_cast<kml::TrackId>(id));
  if (!track) return jni::ToJavaString(env,std::string());
  auto const & properties=track->GetData().m_properties;
  auto const it=properties.find("exploresense_rest_stops_v1");
  return jni::ToJavaString(env,it==properties.end()?std::string():it->second);
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeHasSavedMeasurements(
    JNIEnv *, jclass, jlong id)
{
  auto const * track = frm()->GetBookmarkManager().GetTrack(static_cast<kml::TrackId>(id));
  if (!track) return false;
  auto const & properties = track->GetData().m_properties;
  return properties.find(kml::kExploreSenseMeasurementsProperty) != properties.end();
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeSavedMeasurementSummary(
    JNIEnv * env, jclass, jlong id)
{
  auto const * track = frm()->GetBookmarkManager().GetTrack(static_cast<kml::TrackId>(id));
  if (!track) return nullptr;
  auto const & data = track->GetData();
  auto const it = data.m_properties.find(kml::kExploreSenseMeasurementsProperty);
  if (it == data.m_properties.end()) return env->NewDoubleArray(0);
  auto const summary = kml::SummarizeExploreSenseMeasurements(it->second, data.m_geometry);
  if (!summary) return nullptr;
  // Seven values per stable field id, in order; no full history copied via JNI.
  std::array<jdouble, kml::kExploreSenseMeasurementFields * 7> values{};
  for (size_t i = 0; i < summary->size(); ++i)
  {
    auto const & field = (*summary)[i];
    size_t const offset = i * 7;
    values[offset] = static_cast<double>(field.m_count);
    values[offset + 1] = field.m_min;
    values[offset + 2] = field.m_max;
    values[offset + 3] = field.m_mean;
    values[offset + 4] = static_cast<double>(field.m_derived);
    values[offset + 5] = static_cast<double>(field.m_withUncertainty);
    values[offset + 6] = field.m_sources;
  }
  auto const result = env->NewDoubleArray(static_cast<jsize>(values.size()));
  if (result)
    env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
  return result;
}

namespace
{
jdoubleArray EncodeGraph(JNIEnv * env, std::vector<kml::ExploreSenseGraphPoint> const & points)
{
  if (points.size() > static_cast<size_t>(std::numeric_limits<jsize>::max()) / 9)
    return nullptr;
  std::vector<jdouble> values;
  values.reserve(points.size() * 9);
  for (auto const & p : points)
    values.insert(values.end(), {static_cast<double>(p.m_segment), static_cast<double>(p.m_point),
        static_cast<double>(p.m_utc), p.m_distance, p.m_lat, p.m_lon, p.m_value,
        static_cast<double>(p.m_source), p.m_derived ? 1.0 : 0.0});
  auto const result = env->NewDoubleArray(static_cast<jsize>(values.size()));
  if (result && !values.empty())
    env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
  return result;
}
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeSavedTrackAnalysis(
    JNIEnv * env, jclass, jlong id)
{
  auto const * track = frm()->GetBookmarkManager().GetTrack(static_cast<kml::TrackId>(id));
  if (!track) return nullptr;
  auto const a = kml::AnalyzeExploreSenseTrack(track->GetData().m_geometry);
  std::array<jdouble, 12> const data = {static_cast<double>(a.m_segments), static_cast<double>(a.m_points),
      static_cast<double>(a.m_edges), static_cast<double>(a.m_timedEdges), a.m_length, a.m_timedDistance,
      a.m_recordedSeconds, a.m_movingSeconds, a.m_movingDistance, a.m_maxEdgeSpeed,
      a.m_spanSeconds, a.m_betweenSegmentsSeconds};
  auto const result = env->NewDoubleArray(static_cast<jsize>(data.size()));
  if (result) env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(data.size()), data.data());
  return result;
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeSavedElevationGraph(
    JNIEnv * env, jclass, jlong id)
{
  auto const * track = frm()->GetBookmarkManager().GetTrack(static_cast<kml::TrackId>(id));
  if (!track) return nullptr;
  auto const & data = track->GetData();
  return EncodeGraph(env, kml::ExploreSenseGeometryProfile(data.m_geometry,
      kml::HasExploreSenseExplicitZeroAltitude(data)));
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeSavedElevationDatum(
    JNIEnv *, jclass, jlong id)
{
  auto const * track = frm()->GetBookmarkManager().GetTrack(static_cast<kml::TrackId>(id));
  if (!track) return static_cast<jint>(kml::ExploreSenseHeightReference::Unknown);
  auto const & properties=track->GetData().m_properties;
  auto const it=properties.find(kml::kExploreSenseGeometryHeightReferenceProperty);
  if(it==properties.end()) return static_cast<jint>(kml::ExploreSenseHeightReference::Unknown);
  return static_cast<jint>(kml::ParseExploreSenseGeometryHeightReference(it->second));
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeSavedMeasurementGraph(
    JNIEnv * env, jclass, jlong id, jint field)
{
  auto const * track = frm()->GetBookmarkManager().GetTrack(static_cast<kml::TrackId>(id));
  if (!track) return nullptr;
  auto const & data = track->GetData();
  auto const it = data.m_properties.find(kml::kExploreSenseMeasurementsProperty);
  if (it == data.m_properties.end()) return env->NewDoubleArray(0);
  auto const points = kml::ExploreSenseGraph(it->second, data.m_geometry, field);
  return points ? EncodeGraph(env, *points) : nullptr;
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeRecordSample(
    JNIEnv * env, jclass, jlong time, jdouble lat, jdouble lon, jfloat accuracy, jdouble altitude,
    jfloat speed, jfloat bearing, jfloat verticalAccuracy, jboolean segmentStart,jdoubleArray measurements)
{
  if (time <= 0 || !(lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180) ||
      !(accuracy > 0 && accuracy <= 250))
    return;
  location::GpsInfo info;
  info.m_source = segmentStart ? location::EAndroidTrackSegmentStart : location::EAndroidTrackSample;
  info.m_timestamp = static_cast<double>(time) / 1000.0;
  info.m_latitude = lat;
  info.m_longitude = lon;
  info.m_horizontalAccuracy = accuracy;
  // Preserve actual zero altitude and distinguish unavailable data from zero.
  info.m_altitude = std::isfinite(altitude) && altitude >= -32767 && altitude <= 32767 ?
      altitude : geometry::kInvalidAltitude;
  if (info.m_altitude != geometry::kInvalidAltitude && std::isfinite(verticalAccuracy) && verticalAccuracy >= 0)
    info.m_verticalAccuracy = verticalAccuracy;
  if (std::isfinite(speed) && speed >= 0)
    info.m_speed = speed;
  if (bearing >= 0 && bearing < 360)
    info.m_bearing = bearing;
  std::vector<location::GpsInfo> batch{info};
  if (measurements)
  {
    auto const count=env->GetArrayLength(measurements);
    constexpr jsize kMaxFields = static_cast<jsize>(kml::kExploreSenseMeasurementFields * 6);
    if (count>0 && count<=kMaxFields && count%6==0)
    {
      jdouble fields[kMaxFields];
      env->GetDoubleArrayRegion(measurements,0,count,fields);
      if (env->ExceptionCheck()) return;
      for (jsize i=0;i<count;i+=6)
      {
        location::GpsInfo m;
        m.m_source=location::EAndroidTrackMeasurement;
        m.m_timestamp=info.m_timestamp;
        m.m_latitude=fields[i]; m.m_altitude=fields[i+1]; m.m_speed=fields[i+2];
        m.m_bearing=fields[i+3]; m.m_longitude=fields[i+4]; m.m_horizontalAccuracy=fields[i+5];
        batch.emplace_back(m);
      }
    }
  }
  GpsTracker::Instance().AddSampleBatch(batch);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeSetEnabled(JNIEnv * env, jclass clazz,
                                                                                        jboolean enable)
{
  GpsTracker::Instance().SetEnabled(enable);
  Framework * const f = frm();
  if (f == nullptr)
    return;
  if (enable)
    f->ConnectToGpsTracker();
  else
    f->DisconnectFromGpsTracker();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeIsEnabled(JNIEnv * env, jclass clazz)
{
  return GpsTracker::Instance().IsEnabled();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeStartTrackRecording(JNIEnv * env,
                                                                                                 jclass clazz)
{
  frm()->StartTrackRecording();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeStopTrackRecording(JNIEnv * env,
                                                                                                jclass clazz)
{
  frm()->StopTrackRecording();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeHasStorageError(JNIEnv *, jclass)
{
  return GpsTracker::Instance().HasStorageError();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeDiscardTrackRecording(JNIEnv *, jclass)
{
  auto & tracker=GpsTracker::Instance();
  tracker.Clear(true /* discardUnreadable */);
  if (tracker.HasStorageError())
    return false;
  frm()->StopTrackRecording();
  return true;
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeSaveTrackRecordingWithName(JNIEnv * env,
                                                                                                        jclass clazz,
                                                                                                        jstring name)
{
  return frm()->SaveTrackRecordingWithName(jni::ToNativeString(env, name));
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeIsTrackRecordingEmpty(JNIEnv * env,
                                                                                                       jclass clazz)
{
  return frm()->IsTrackRecordingEmpty();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeIsTrackRecordingEnabled(JNIEnv * env,
                                                                                                         jclass clazz)
{
  return frm()->IsTrackRecordingEnabled();
}
}
