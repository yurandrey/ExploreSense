// SPDX-License-Identifier: GPL-3.0-or-later
#include "instruments/instrument_math.hpp"

#include <jni.h>
#include <array>
#include <limits>
#include <map>
#include <mutex>
#include <stdexcept>

namespace es_altitude_jni
{
std::mutex g_mutex;
std::map<jlong,instruments::AutomaticAltitudeReference> g_sessions;
jlong g_next=1;
constexpr std::size_t kMaxSessions=16;

void Raise(JNIEnv * env,char const * type,char const * message)
{
  if(env->ExceptionCheck()) return;
  auto cls=env->FindClass(type);
  if(cls) { env->ThrowNew(cls,message);env->DeleteLocalRef(cls); }
}
template<class T,class F> T Guard(JNIEnv * env,T fallback,F operation)
{
  try
  {
    std::lock_guard lock(g_mutex);
    return operation();
  }
  catch(std::bad_alloc const &) { Raise(env,"java/lang/OutOfMemoryError","Native reference allocation"); }
  catch(...) { Raise(env,"java/lang/IllegalStateException","Native pressure reference failure"); }
  return fallback;
}
instruments::AutomaticAltitudeReference & Get(jlong handle)
{
  auto it=g_sessions.find(handle);
  if(it==g_sessions.end()) throw std::logic_error("Closed reference");
  return it->second;
}
}  // namespace es_altitude_jni

extern "C"
{
JNIEXPORT jlong JNICALL Java_app_organicmaps_sdk_measurements_NativeAutomaticAltitudeReference_nativeCreate(
    JNIEnv * env,jclass)
{
  return es_altitude_jni::Guard<jlong>(env,0,[] {
    using namespace es_altitude_jni;
    if(g_sessions.size()>=kMaxSessions || g_next==std::numeric_limits<jlong>::max()) return jlong{0};
    auto const id=g_next++;
    g_sessions.try_emplace(id);
    return id;
  });
}
JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_measurements_NativeAutomaticAltitudeReference_nativeOffer(
    JNIEnv * env,jclass,jlong handle,jdouble pressure,jlong pressureNs,jdouble altitude,
    jdouble accuracy,jlong fixNs,jlong now)
{
  return es_altitude_jni::Guard<jboolean>(env,JNI_FALSE,[&] {
    return es_altitude_jni::Get(handle).Offer(pressure,pressureNs,
        {instruments::HeightKind::IndependentEgm2008,altitude,accuracy,fixNs},now)
        ? JNI_TRUE : JNI_FALSE;
  });
}
JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_measurements_NativeAutomaticAltitudeReference_nativeStatus(
    JNIEnv * env,jclass,jlong handle,jlong now)
{
  return es_altitude_jni::Guard<jdoubleArray>(env,nullptr,[&] {
    auto const s=es_altitude_jni::Get(handle).Status(now);
    double quality=0;
    switch(s.quality)
    {
    case instruments::ReferenceQuality::Unavailable: quality=0; break;
    case instruments::ReferenceQuality::Provisional: quality=1; break;
    case instruments::ReferenceQuality::Tracking: quality=2; break;
    case instruments::ReferenceQuality::Held: quality=3; break;
    }
    auto const nan=std::numeric_limits<double>::quiet_NaN();
    // Age is -1 or at most 600e9 ns, exactly representable in binary64.
    std::array<jdouble,5> const data{quality,s.referencePa.value_or(nan),
        static_cast<double>(s.ageNs),static_cast<double>(s.samples),s.medianInputAccuracyM.value_or(nan)};
    auto result=env->NewDoubleArray(static_cast<jsize>(data.size()));
    if(result) env->SetDoubleArrayRegion(result,0,static_cast<jsize>(data.size()),data.data());
    return result;
  });
}
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_measurements_NativeAutomaticAltitudeReference_nativeClose(
    JNIEnv * env,jclass,jlong handle)
{
  (void)es_altitude_jni::Guard<bool>(env,false,[&] { es_altitude_jni::g_sessions.erase(handle);return true; });
}
}
