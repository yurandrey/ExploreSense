#include "app/organicmaps/sdk/Framework.hpp"

#include "app/organicmaps/sdk/platform/AndroidPlatform.hpp"

#include "app/organicmaps/sdk/core/jni_helper.hpp"
#include "exploresense_api/map_storage_journal.hpp"
#include "exploresense_platform/file_record_storage.hpp"

#include <cerrno>
#include <filesystem>
#include <limits>
#include <stdexcept>
#include <fcntl.h>
#include <unistd.h>

namespace
{
namespace es = exploresense;
namespace fs = std::filesystem;

// Private internal directory, independent of the selected map volume.
// Sync the parent even on reopen: a previous mkdir acknowledgement
// may have been lost. The record store syncs its own directory.
std::unique_ptr<es::platform::FileRecordStorage> OpenMapAuthority(JNIEnv * env,jstring directory)
{
  if(!directory) throw std::invalid_argument("Missing map authority directory");
  auto const path=fs::u8path(jni::ToNativeString(env,directory));
  if(!path.is_absolute() || !fs::is_directory(fs::symlink_status(path.parent_path())))
    throw std::runtime_error("Invalid map authority parent");
  fs::create_directory(path);
  if(!fs::is_directory(fs::symlink_status(path)))
    throw std::runtime_error("Invalid map authority directory");
  int const fd=open(path.parent_path().c_str(),O_RDONLY|O_DIRECTORY|O_CLOEXEC|O_NOFOLLOW);
  if(fd<0) throw std::runtime_error("Cannot open map authority parent");
  int result;
  do {result=fsync(fd);} while(result<0 && errno==EINTR);
  if(close(fd)!=0 || result!=0) throw std::runtime_error("Cannot sync map authority parent");
  auto store=std::make_unique<es::platform::FileRecordStorage>(path);
  if(store->OpenStatus()!=es::api::RecordStatus::Ok)
    throw std::runtime_error("Cannot open map authority record store");
  return store;
}

void MapAuthorityError(JNIEnv * env,char const * message)
{
  if(env->ExceptionCheck()) return;
  auto cls=env->FindClass("java/io/IOException");
  if(cls) {env->ThrowNew(cls,message);env->DeleteLocalRef(cls);}
}
}

extern "C"
{
// No Framework dependency: the authoritative root is resolved before
// native platform initialization. Each call reopens the private store.
JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_settings_MapStorageAuthority_nativeRead(
    JNIEnv * env,jclass,jstring directory)
{
  try
  {
    auto store=OpenMapAuthority(env,directory);
    es::api::MapStorageJournal journal(*store);
    auto const result=journal.Read();
    if(result.status==es::api::RecordStatus::Missing)
      return jni::ToJavaStringArray(env,std::vector<std::string>{});
    if(result.status!=es::api::RecordStatus::Ok || !result.selection)
      throw std::runtime_error("Invalid map authority record");
    auto const & s=*result.selection;
    return jni::ToJavaStringArray(env,std::vector<std::string>{
        std::to_string(s.version),s.active,s.pending});
  }
  catch(std::exception const & error) {MapAuthorityError(env,error.what());return nullptr;}
}

JNIEXPORT jlong JNICALL Java_app_organicmaps_sdk_settings_MapStorageAuthority_nativeWrite(
    JNIEnv * env,jclass,jstring directory,jint operation,jlong expected,jstring source,jstring destination)
{
  try
  {
    if(!source || !destination || expected<0)
      throw std::invalid_argument("Invalid map authority arguments");
    auto store=OpenMapAuthority(env,directory);
    es::api::MapStorageJournal journal(*store);
    auto const a=jni::ToNativeString(env,source),b=jni::ToNativeString(env,destination);
    auto const version=static_cast<es::api::RecordVersion>(expected);
    es::api::WriteRecordResult result{es::api::RecordStatus::Invalid,{}};
    switch(operation)
    {
    case 0: if(version==0) result=journal.Initialize(a);break;
    case 1: result=journal.Begin(version,b);break;
    case 2: result=journal.Abort(version);break;
    case 3: result=journal.CommitVerified(version,a,b);break;
    default: break;
    }
    if(result.status!=es::api::RecordStatus::Ok || !result.version ||
       *result.version>static_cast<es::api::RecordVersion>(std::numeric_limits<jlong>::max()))
      throw std::runtime_error("Map authority write not acknowledged; reconcile record");
    return static_cast<jlong>(*result.version);
  }
  catch(std::exception const & error) {MapAuthorityError(env,error.what());return 0;}
}

// static void nativeSetSettingsDir(String settingsPath);
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_OrganicMaps_nativeSetSettingsDir(JNIEnv * env, jclass clazz,
                                                                                 jstring settingsPath)
{
  android::Platform::Instance().SetSettingsDir(jni::ToNativeString(env, settingsPath));
}

// static void nativeInitPlatform(Context context, String apkPath, String storagePath, String privatePath, String
// tmpPath, String flavorName, String buildType, boolean isTablet);
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_OrganicMaps_nativeInitPlatform(
    JNIEnv * env, jclass clazz, jobject context, jstring apkPath, jstring writablePath, jstring privatePath,
    jstring tmpPath, jstring flavorName, jstring buildType, jboolean isTablet)
{
  android::Platform::Instance().Initialize(env, context, apkPath, writablePath, privatePath, tmpPath, flavorName,
                                           buildType, isTablet);
}

// static void nativeInitFramework(@NonNull Runnable onComplete);
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_OrganicMaps_nativeInitFramework(JNIEnv * env, jclass clazz,
                                                                                jobject onComplete)
{
  if (!g_framework)
  {
    g_framework = std::make_unique<android::Framework>([onComplete = jni::make_global_ref_safe(onComplete)]()
    {
      JNIEnv * env = jni::GetEnv();
      jmethodID const methodId = jni::GetMethodID(env, *onComplete, "run", "()V");
      env->CallVoidMethod(*onComplete, methodId);
    });
  }
}

// static void nativeSetContext(Context context);
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_OrganicMaps_nativeSetContext(JNIEnv * env, jclass clazz,
                                                                             jobject context)
{
  android::Platform::Instance().SetContext(env, context);
}

// static void nativeAddLocalization(String name, String value);
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_OrganicMaps_nativeAddLocalization(JNIEnv * env, jclass clazz,
                                                                                  jstring name, jstring value)
{
  g_framework->AddString(jni::ToNativeString(env, name), jni::ToNativeString(env, value));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_OrganicMaps_nativeOnTransit(JNIEnv *, jclass, jboolean foreground)
{
  if (static_cast<bool>(foreground))
    g_framework->NativeFramework()->EnterForeground();
  else
    g_framework->NativeFramework()->EnterBackground();
}
}
