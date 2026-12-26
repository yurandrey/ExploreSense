#include "Framework.hpp"

#include "map/gps_tracker.hpp"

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

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_location_TrackRecorder_nativeRecordSample(
    JNIEnv *, jclass, jlong time, jdouble lat, jdouble lon, jfloat accuracy, jdouble altitude,
    jfloat speed, jfloat bearing, jfloat verticalAccuracy, jboolean segmentStart)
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
  GpsTracker::Instance().OnLocationUpdated(info);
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
