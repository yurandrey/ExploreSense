// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_platform/file_terrain.hpp"
#include "exploresense_platform/file_resource_package.hpp"
#include "exploresense_platform/file_terrain_cache.hpp"
#include "terrain/terrain_copernicus_surface.hpp"
#include "terrain/terrain_raster.hpp"
#include "terrain/terrain_map_tiles.hpp"
#include "terrain/terrain_map_contours.hpp"
#include "terrain/terrain_profile.hpp"
#include <algorithm>
#include <cmath>

#include <bit>

#include <jni.h>
#include <array>
#include <limits>
#include <map>
#include <mutex>
#include <stdexcept>
#include <variant>

namespace
{
using namespace terrain;
using namespace exploresense::platform;
struct DemSession
{
  std::shared_ptr<CopernicusCatalog> catalog;
  CopernicusSurface surface;
  DemSession(std::filesystem::path const & root,std::size_t cache)
    : catalog(std::make_shared<CopernicusCatalog>(std::make_shared<FileTerrainDirectory>(root),cache)),
      surface(catalog) {}
};
using GeoidSnapshot=std::shared_ptr<Egm2008Grid const>;
using Session=std::variant<std::unique_ptr<DemSession>,GeoidSnapshot>;
std::mutex g_mutex;
std::mutex g_importMutex;
std::mutex g_contourMutex;
std::mutex g_profileMutex;
std::mutex g_rasterCacheMutex;
// Only accessed by the cached raster worker or explicit cache reset.
struct RasterCacheOwner
{
  std::filesystem::path root;
  FileTerrainCache::Digest generation;
  std::unique_ptr<FileTerrainCache> cache;
};
std::optional<RasterCacheOwner> g_rasterCache;

std::map<jlong,Session> g_sessions;
jlong g_next=1;
// Bound aggregate caches and geoid memory, not just individual allocations.
constexpr std::size_t kMaxSessions=4;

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
  catch(std::bad_alloc const &) { Raise(env,"java/lang/OutOfMemoryError","Native terrain allocation"); }
  catch(std::invalid_argument const &) { Raise(env,"java/lang/IllegalArgumentException","Invalid terrain argument"); }
  catch(std::logic_error const &) { Raise(env,"java/lang/IllegalStateException","Invalid native terrain session"); }
  catch(...) { Raise(env,"java/io/IOException","Native terrain resource unavailable or damaged"); }
  return fallback;
}
std::filesystem::path Path(JNIEnv * env,jstring path)
{
  if(!path) throw std::invalid_argument("Null path");
  auto const length=env->GetStringLength(path);
  if(length<=0 || length>16384) throw std::invalid_argument("Path length");
  std::vector<jchar> units(static_cast<std::size_t>(length));
  env->GetStringRegion(path,0,length,units.data());
  if(env->ExceptionCheck()) throw std::runtime_error("JNI path read");
  std::u16string result;
  result.reserve(units.size());
  for(auto c:units)
  {
    if(c==0) throw std::invalid_argument("Embedded null path");
    result.push_back(static_cast<char16_t>(c));
  }
  auto native=std::filesystem::path(result);
  if(!native.is_absolute()) throw std::invalid_argument("Absolute path required");
  return native;
}
jstring String(JNIEnv * env,std::u16string const & value)
{
  std::vector<jchar> chars(value.begin(),value.end());
  return env->NewString(chars.data(),static_cast<jsize>(chars.size()));
}
jdoubleArray Pair(JNIEnv * env,double a,double b)
{
  auto result=env->NewDoubleArray(2);
  if(result)
  {
    std::array<jdouble,2> const values{a,b};
    env->SetDoubleArrayRegion(result,0,2,values.data());
  }
  return result;
}
void CheckCapacity()
{
  if(g_sessions.size()>=kMaxSessions || g_next==std::numeric_limits<jlong>::max())
    throw std::runtime_error("Native terrain session limit");
}
jlong Add(Session session)
{
  auto const handle=g_next++;
  g_sessions.emplace(handle,std::move(session));
  return handle;
}
template<class T> T & Get(jlong handle)
{
  auto it=g_sessions.find(handle);
  if(it==g_sessions.end()) throw std::logic_error("Closed session");
  auto * value=std::get_if<std::unique_ptr<T>>(&it->second);
  if(!value) throw std::logic_error("Wrong session type");
  return **value;
}
GeoidSnapshot GetGeoid(jlong handle)
{
  auto it=g_sessions.find(handle);
  if(it==g_sessions.end()) throw std::logic_error("Closed session");
  auto const * value=std::get_if<GeoidSnapshot>(&it->second);
  if(!value) throw std::logic_error("Wrong session type");
  return *value;
}
// Canonical numeric key, not platform byte order or textual floats.
// Bump the generation domain on ANY change to raster math, palette,
// sampling, selection or encoding. Opacity is intentionally excluded.
FileTerrainCache::Digest RasterGeneration(DemSession const & primary,DemSession const * secondary)
{
  portable_hash::Sha256Stream hash;
  std::array<std::uint8_t,5> const domain{'E','S','R','1',static_cast<std::uint8_t>(secondary?2:1)};
  hash.Update(domain);
  hash.Update(primary.catalog->ContentIdentity());
  if(secondary) hash.Update(secondary->catalog->ContentIdentity());
  return hash.Digest();
}
FileTerrainCache::Digest RasterKey(MapRasterRequest const & req,MapRasterLayer layer)
{
  std::array<std::uint64_t,8> const fields{static_cast<std::uint64_t>(req.zoom),
      static_cast<std::uint64_t>(req.x),static_cast<std::uint64_t>(req.y),
      static_cast<std::uint64_t>(req.side),static_cast<std::uint64_t>(layer),
      std::bit_cast<std::uint64_t>(req.azimuthDegrees),std::bit_cast<std::uint64_t>(req.elevationDegrees),
      static_cast<std::uint64_t>(req.solarUtcMs)};
  std::array<std::uint8_t,64> bytes{};
  for(std::size_t i=0;i<fields.size();++i)
    for(std::size_t j=0;j<8;++j)
      bytes[8*i+j]=static_cast<std::uint8_t>(fields[i]>>(56-8*j));
  return portable_hash::Sha256(bytes);
}
FileTerrainCache * OpenRasterCache(std::filesystem::path const & root,
    FileTerrainCache::Digest const & generation,std::uint64_t limit)
{
  try
  {
    if(!g_rasterCache || g_rasterCache->root!=root || g_rasterCache->generation!=generation ||
       !g_rasterCache->cache->Ready())
    {
      g_rasterCache.reset();
      g_rasterCache.emplace(RasterCacheOwner{root,generation,
          std::make_unique<FileTerrainCache>(root,generation,limit)});
    }
    auto & cache=*g_rasterCache->cache;
    if(!cache.Ready() || !cache.SetLimit(limit)) return nullptr;
    return &cache;
  }
  catch(std::exception const &) { g_rasterCache.reset();return nullptr; }
}
}  // namespace

extern "C"
{
// Pure projection: no session, source lease, file or registry lock.
JNIEXPORT jintArray JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeViewshedTile(
    JNIEnv * env,jclass,jdouble lat,jdouble lon,jdouble radius,jint bearings,jint rings,
    jboolean observerAvailable,jbyteArray cells,jint zoom,jint x,jint y,jint side,jobject stop)
{
  try
  {
    if(!cells || !stop || bearings<4 || bearings>720 || rings<1 || rings>512)
      throw std::invalid_argument("Invalid viewshed tile input");
    ViewshedSettings const settings(radius,static_cast<std::size_t>(bearings),
        static_cast<std::size_t>(rings),1.0); // Curvature already evaluated by the producer.
    auto const size=bearings*rings;
    if(env->GetArrayLength(cells)!=size) throw std::invalid_argument("Viewshed grid size");
    MapRasterRequest{zoom,x,y,side,315,45}.Validate();
    auto cls=env->GetObjectClass(stop);
    if(!cls) return nullptr;
    auto method=env->GetMethodID(cls,"getAsBoolean","()Z");
    env->DeleteLocalRef(cls);
    if(!method) return nullptr;
    auto checkpoint=[&] {
      auto const cancelled=env->CallBooleanMethod(stop,method);
      if(env->ExceptionCheck()) throw std::runtime_error("Viewshed checkpoint");
      if(cancelled==JNI_TRUE)
      {
        Raise(env,"java/io/InterruptedIOException","Viewshed tile cancelled");
        throw OperationCancelled();
      }
    };
    checkpoint();
    std::vector<jbyte> wire(static_cast<std::size_t>(size));
    env->GetByteArrayRegion(cells,0,size,wire.data());
    if(env->ExceptionCheck()) return nullptr;
    std::vector<std::uint8_t> grid(wire.begin(),wire.end());
    ViewshedMapSampler const sampler(Point(lat,lon),settings,observerAvailable==JNI_TRUE,std::move(grid));
    auto const image=sampler.RenderTile({zoom,x,y},side,{},checkpoint);
    std::vector<jint> pixels;
    pixels.reserve(image.argb.size());
    for(auto color:image.argb) pixels.push_back(std::bit_cast<jint>(color));
    checkpoint();
    auto result=env->NewIntArray(static_cast<jsize>(pixels.size()));
    if(result) env->SetIntArrayRegion(result,0,static_cast<jsize>(pixels.size()),pixels.data());
    return result;
  }
  catch(std::bad_alloc const &) { Raise(env,"java/lang/OutOfMemoryError","Viewshed tile allocation"); }
  catch(std::invalid_argument const &) { Raise(env,"java/lang/IllegalArgumentException","Invalid viewshed tile"); }
  catch(...) { Raise(env,"java/io/IOException","Viewshed tile failed"); }
  return nullptr;
}
JNIEXPORT jlongArray JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeInspectResourceArchive(
    JNIEnv * env,jclass,jint fd,jboolean verify,jobject stop)
{
#ifndef _WIN32
  // Synchronous worker call; no session registry, no retained JNI
  // references or callback after the descriptor-backed reader dies.
  try
  {
    if(fd<0 || !stop) throw std::invalid_argument("Invalid archive document");
    auto cls=env->GetObjectClass(stop);
    if(!cls) return nullptr;
    auto method=env->GetMethodID(cls,"getAsBoolean","()Z");
    env->DeleteLocalRef(cls);
    if(!method) return nullptr;
    auto checkpoint=[&] {
      auto const cancelled=env->CallBooleanMethod(stop,method);
      if(env->ExceptionCheck()) throw std::runtime_error("Archive checkpoint exception");
      if(cancelled==JNI_TRUE)
      {
        Raise(env,"java/io/InterruptedIOException","Archive inspection cancelled");
        throw std::runtime_error("Archive inspection cancelled");
      }
    };
    auto const archive=OpenResourceArchiveDescriptor(fd,{},checkpoint);
    auto const & manifest=archive.Manifest();
    if(manifest.mapVersion>static_cast<std::uint64_t>(std::numeric_limits<jlong>::max()))
      throw std::invalid_argument("Archive catalog version out of range");
    if(verify==JNI_TRUE) archive.VerifyAll();
    checkpoint();
    std::array<jlong,36> values{static_cast<jlong>(manifest.mapVersion),
        static_cast<jlong>(manifest.regions.size()),static_cast<jlong>(manifest.resources.size()),
        static_cast<jlong>(exploresense::api::ValidateResourcePackage(manifest))};
    auto const digest=portable_hash::Sha256(exploresense::api::EncodeResourcePackage(manifest));
    for(std::size_t i=0;i<digest.size();++i) values[4+i]=digest[i];
    auto result=env->NewLongArray(static_cast<jsize>(values.size()));
    if(result) env->SetLongArrayRegion(result,0,static_cast<jsize>(values.size()),values.data());
    return result;
  }
  catch(std::bad_alloc const &) { Raise(env,"java/lang/OutOfMemoryError","Archive metadata allocation"); }
  catch(std::invalid_argument const &) { Raise(env,"java/io/IOException","Unsupported or malformed archive document"); }
  catch(...) { Raise(env,"java/io/IOException","Archive inspection failed"); }
#else
  (void)fd;(void)verify;(void)stop;
  Raise(env,"java/io/IOException","Document descriptor unavailable on this platform");
#endif
  return nullptr;
}

JNIEXPORT jbyteArray JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeArchiveRegions(
    JNIEnv * env,jclass,jint fd,jbyteArray pin,jobject stop)
{
#ifndef _WIN32
  try
  {
    if(fd<0 || !stop || !pin || env->GetArrayLength(pin)!=32)
      throw std::invalid_argument("Invalid archive region request");
    std::array<jbyte,32> expected{};
    env->GetByteArrayRegion(pin,0,static_cast<jsize>(expected.size()),expected.data());
    if(env->ExceptionCheck()) return nullptr;
    auto cls=env->GetObjectClass(stop);
    if(!cls) return nullptr;
    auto method=env->GetMethodID(cls,"getAsBoolean","()Z");
    env->DeleteLocalRef(cls);
    if(!method) return nullptr;
    auto checkpoint=[&] {
      auto const cancelled=env->CallBooleanMethod(stop,method);
      if(env->ExceptionCheck()) throw std::runtime_error("Archive checkpoint exception");
      if(cancelled==JNI_TRUE)
      {
        Raise(env,"java/io/InterruptedIOException","Archive region review cancelled");
        throw std::runtime_error("Archive region review cancelled");
      }
    };
    auto const archive=OpenResourceArchiveDescriptor(fd,{},checkpoint);
    auto const & manifest=archive.Manifest();
    auto const digest=portable_hash::Sha256(exploresense::api::EncodeResourcePackage(manifest));
    if(!std::equal(digest.begin(),digest.end(),expected.begin(),
        [](std::uint8_t a,jbyte b){return a==static_cast<std::uint8_t>(b);}))
      throw std::runtime_error("Reviewed archive manifest changed");
    // Bounded by the already validated manifest size. Big-endian count
    // followed by length-prefixed UTF-8 ID and name pairs.
    std::vector<std::uint8_t> bytes;
    auto number=[&](std::uint32_t n){
      for(int shift=24;shift>=0;shift-=8) bytes.push_back(static_cast<std::uint8_t>(n>>shift));
    };
    auto string=[&](std::string const & s){
      number(static_cast<std::uint32_t>(s.size()));
      bytes.insert(bytes.end(),s.begin(),s.end());
    };
    number(static_cast<std::uint32_t>(manifest.regions.size()));
    for(auto const & region:manifest.regions)
    {
      checkpoint();
      string(region.id);string(region.name);
    }
    checkpoint();
    auto output=env->NewByteArray(static_cast<jsize>(bytes.size()));
    if(output) env->SetByteArrayRegion(output,0,static_cast<jsize>(bytes.size()),
        reinterpret_cast<jbyte const *>(bytes.data()));
    return output;
  }
  catch(std::bad_alloc const &) { Raise(env,"java/lang/OutOfMemoryError","Archive region allocation"); }
  catch(...) { Raise(env,"java/io/IOException","Archive region review failed or manifest changed"); }
#else
  (void)fd;(void)pin;(void)stop;
  Raise(env,"java/io/IOException","Document descriptor unavailable on this platform");
#endif
  return nullptr;
}

JNIEXPORT jlongArray JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeSelectArchiveRegions(
    JNIEnv * env,jclass,jint fd,jbyteArray pin,jintArray selected,jboolean maps,jboolean fine,
    jboolean coarse,jobject stop)
{
#ifndef _WIN32
  try
  {
    using namespace exploresense::api;
    if(fd<0 || !stop || !pin || env->GetArrayLength(pin)!=32 || !selected)
      throw std::invalid_argument("Invalid archive selection");
    auto const count=env->GetArrayLength(selected);
    if(count<=0 || static_cast<std::size_t>(count)>kMaxPackageRegions)
      throw std::invalid_argument("Invalid archive region count");
    std::array<jbyte,32> expected{};
    env->GetByteArrayRegion(pin,0,static_cast<jsize>(expected.size()),expected.data());
    if(env->ExceptionCheck()) return nullptr;
    std::vector<jint> input(static_cast<std::size_t>(count));
    env->GetIntArrayRegion(selected,0,count,input.data());
    if(env->ExceptionCheck()) return nullptr;
    std::vector<std::uint32_t> regions;
    regions.reserve(input.size());
    for(auto index:input)
    {
      if(index<0) throw std::invalid_argument("Invalid archive region index");
      regions.push_back(static_cast<std::uint32_t>(index));
    }
    auto cls=env->GetObjectClass(stop);
    if(!cls) return nullptr;
    auto method=env->GetMethodID(cls,"getAsBoolean","()Z");
    env->DeleteLocalRef(cls);
    if(!method) return nullptr;
    auto checkpoint=[&] {
      auto const cancelled=env->CallBooleanMethod(stop,method);
      if(env->ExceptionCheck()) throw std::runtime_error("Archive checkpoint exception");
      if(cancelled==JNI_TRUE)
      {
        Raise(env,"java/io/InterruptedIOException","Archive selection cancelled");
        throw std::runtime_error("Archive selection cancelled");
      }
    };
    auto const archive=OpenResourceArchiveDescriptor(fd,{},checkpoint);
    auto const & manifest=archive.Manifest();
    auto const digest=portable_hash::Sha256(EncodeResourcePackage(manifest));
    if(!std::equal(digest.begin(),digest.end(),expected.begin(),
        [](std::uint8_t a,jbyte b){return a==static_cast<std::uint8_t>(b);}))
      throw std::runtime_error("Reviewed archive manifest changed");
    checkpoint();
    auto const plan=SelectRegionalPackageResources(manifest,regions,maps==JNI_TRUE,
        fine==JNI_TRUE,coarse==JNI_TRUE);
    checkpoint();
    auto index=[](std::optional<std::size_t> value)->jlong {
      return value?static_cast<jlong>(*value):-1;
    };
    std::vector<jlong> values{static_cast<jlong>(plan.payloadBytes),
        static_cast<jlong>(plan.maps.size()),static_cast<jlong>(plan.dem30.size()),
        static_cast<jlong>(plan.dem90.size()),index(plan.dem30Metadata),index(plan.dem90Metadata),
        static_cast<jlong>(plan.missing.size())};
    for(auto const * list:{&plan.maps,&plan.dem30,&plan.dem90})
      for(auto item:*list) values.push_back(static_cast<jlong>(item));
    for(auto const & item:plan.missing)
    {
      values.push_back(static_cast<jlong>(item.region));
      values.push_back(static_cast<jlong>(item.kind));
    }
    checkpoint();
    auto output=env->NewLongArray(static_cast<jsize>(values.size()));
    if(output) env->SetLongArrayRegion(output,0,static_cast<jsize>(values.size()),values.data());
    return output;
  }
  catch(std::bad_alloc const &) { Raise(env,"java/lang/OutOfMemoryError","Archive selection allocation"); }
  catch(...) { Raise(env,"java/io/IOException","Archive selection failed or manifest changed"); }
#else
  (void)fd;(void)pin;(void)selected;(void)maps;(void)fine;(void)coarse;(void)stop;
  Raise(env,"java/io/IOException","Document descriptor unavailable on this platform");
#endif
  return nullptr;
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeImportArchiveTile(
    JNIEnv * env,jclass,jstring root,jint fd,jint south,jint west,jboolean fine,jbyteArray pin,jobject stop)
{
#ifndef _WIN32
  try
  {
    std::unique_lock lock(g_importMutex,std::try_to_lock);
    if(!lock.owns_lock()) throw std::runtime_error("DEM importer busy");
    if(fd<0 || !stop || !pin || env->GetArrayLength(pin)!=32)
      throw std::invalid_argument("Invalid archive tile request");
    auto const directory=Path(env,root);
    std::array<jbyte,32> expected{};
    env->GetByteArrayRegion(pin,0,static_cast<jsize>(expected.size()),expected.data());
    if(env->ExceptionCheck()) return -1;
    auto cls=env->GetObjectClass(stop);
    if(!cls) return -1;
    auto method=env->GetMethodID(cls,"getAsBoolean","()Z");
    env->DeleteLocalRef(cls);
    if(!method) return -1;
    auto checkpoint=[&] {
      auto const cancelled=env->CallBooleanMethod(stop,method);
      if(env->ExceptionCheck()) throw std::runtime_error("Archive import checkpoint exception");
      if(cancelled==JNI_TRUE)
      {
        Raise(env,"java/io/InterruptedIOException","Archive tile import cancelled");
        throw std::runtime_error("Archive tile import cancelled");
      }
    };
    auto const archive=OpenResourceArchiveDescriptor(fd,{},checkpoint);
    auto const & manifest=archive.Manifest();
    auto const digest=portable_hash::Sha256(exploresense::api::EncodeResourcePackage(manifest));
    if(!std::equal(digest.begin(),digest.end(),expected.begin(),
        [](std::uint8_t a,jbyte b){return a==static_cast<std::uint8_t>(b);}))
      throw std::runtime_error("Reviewed archive manifest changed");
    using exploresense::api::PackageKind;
    auto const kind=fine==JNI_TRUE?PackageKind::Dem30:PackageKind::Dem90;
    auto const name=TileKey(south,west).RecordName();
    auto const it=std::find_if(manifest.resources.begin(),manifest.resources.end(),[&](auto const & r){
      return r.kind==kind && r.provider=="Copernicus" && r.key==name;
    });
    if(it==manifest.resources.end()) throw std::invalid_argument("Selected DEM tile absent");
    auto const result=ImportTerrainArchiveRecord(directory,archive,
        static_cast<std::size_t>(it-manifest.resources.begin()),{},checkpoint);
    // Do not call cancellation again: final publication may have happened.
    switch(result)
    {
    case TerrainPublication::Published: return 0;
    case TerrainPublication::AlreadyExists: return 1;
    case TerrainPublication::UnknownOutcome: return 2;
    }
  }
  catch(std::bad_alloc const &) { Raise(env,"java/lang/OutOfMemoryError","Archive DEM allocation"); }
  catch(std::invalid_argument const &) { Raise(env,"java/io/IOException","Invalid archive DEM selection"); }
  catch(...) { Raise(env,"java/io/IOException","Archive DEM import failed or review changed"); }
#else
  (void)root;(void)fd;(void)south;(void)west;(void)fine;(void)pin;(void)stop;
  Raise(env,"java/io/IOException","Document descriptor unavailable on this platform");
#endif
  return -1;
}

JNIEXPORT jintArray JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeImportArchiveBatch(
    JNIEnv * env,jclass,jstring root,jint fd,jintArray selected,jbyteArray pin,jobject stop)
{
#ifndef _WIN32
  std::stop_source cancellation;
  try
  {
    std::unique_lock lock(g_importMutex,std::try_to_lock);
    if(!lock.owns_lock()) throw std::runtime_error("DEM importer busy");
    if(fd<0 || !stop || !pin || env->GetArrayLength(pin)!=32 || !selected)
      throw std::invalid_argument("Invalid archive batch request");
    auto const count=env->GetArrayLength(selected);
    if(count<=0 || static_cast<std::size_t>(count)>CopernicusCatalog::kMaxTiles)
      throw std::invalid_argument("Invalid archive batch size");
    auto const directory=Path(env,root);
    std::array<jbyte,32> expected{};
    env->GetByteArrayRegion(pin,0,static_cast<jsize>(expected.size()),expected.data());
    if(env->ExceptionCheck()) return nullptr;
    std::vector<jint> input(static_cast<std::size_t>(count));
    env->GetIntArrayRegion(selected,0,count,input.data());
    if(env->ExceptionCheck()) return nullptr;
    std::vector<std::size_t> indices;
    indices.reserve(input.size());
    for(auto index:input)
    {
      if(index<0 || (!indices.empty() && indices.back()>=static_cast<std::size_t>(index)))
        throw std::invalid_argument("Invalid archive batch index");
      indices.push_back(static_cast<std::size_t>(index));
    }
    auto cls=env->GetObjectClass(stop);
    if(!cls) return nullptr;
    auto method=env->GetMethodID(cls,"getAsBoolean","()Z");
    env->DeleteLocalRef(cls);
    if(!method) return nullptr;
    auto checkpoint=[&] {
      auto const cancelled=env->CallBooleanMethod(stop,method);
      if(env->ExceptionCheck())
      {
        // Preserve the native partial result if a callback violates its
        // nonthrowing contract. Before publication this is an IOException.
        env->ExceptionClear();
        throw std::runtime_error("Archive batch cancellation callback failed");
      }
      if(cancelled==JNI_TRUE)
      {
        cancellation.request_stop();
        throw std::runtime_error("Archive batch cancelled");
      }
    };
    auto const archive=OpenResourceArchiveDescriptor(fd,cancellation.get_token(),checkpoint);
    auto const digest=portable_hash::Sha256(exploresense::api::EncodeResourcePackage(archive.Manifest()));
    if(!std::equal(digest.begin(),digest.end(),expected.begin(),
        [](std::uint8_t a,jbyte b){return a==static_cast<std::uint8_t>(b);}))
      throw std::runtime_error("Reviewed archive manifest changed");
    // Reserve result transport before any irreversible publication.
    std::vector<jint> values(input.size()+4,-1);
    auto output=env->NewIntArray(static_cast<jsize>(values.size()));
    if(!output) return nullptr;
    auto const result=ImportSelectedDemArchive(directory,archive,indices,cancellation.get_token(),checkpoint);
    switch(result.state)
    {
    case DemBatchState::Complete: values[0]=0;break;
    case DemBatchState::Cancelled: values[0]=1;break;
    case DemBatchState::Failed: values[0]=2;break;
    case DemBatchState::UnknownOutcome: values[0]=3;break;
    }
    if(result.stoppedAt) values[1]=static_cast<jint>(*result.stoppedAt);
    values[2]=static_cast<jint>(result.published.size());
    values[3]=static_cast<jint>(result.verifiedExisting.size());
    std::size_t pos=4;
    for(auto index:result.published) values[pos++]=static_cast<jint>(index);
    for(auto index:result.verifiedExisting) values[pos++]=static_cast<jint>(index);
    // No cancellation check after publication, even for the last tile.
    env->SetIntArrayRegion(output,0,static_cast<jsize>(values.size()),values.data());
    return output;
  }
  catch(std::bad_alloc const &) { Raise(env,"java/lang/OutOfMemoryError","Archive batch allocation"); }
  catch(...)
  {
    if(cancellation.stop_requested())
      Raise(env,"java/io/InterruptedIOException","Archive batch cancelled before publication");
    else Raise(env,"java/io/IOException","Archive batch preflight failed or review changed");
  }
#else
  (void)root;(void)fd;(void)selected;(void)pin;(void)stop;
  Raise(env,"java/io/IOException","Document descriptor unavailable on this platform");
#endif
  return nullptr;
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeImportDownloadedTile(
    JNIEnv * env,jclass,jstring root,jint south,jint west,jstring input,jobject stop)
{
  // Independent of the surface/geoid registry; one importer at a time.
  // Never call a Java callback while holding the registry mutex.
  try
  {
    std::unique_lock lock(g_importMutex,std::try_to_lock);
    if(!lock.owns_lock()) throw std::runtime_error("DEM importer busy");
    if(!stop) throw std::invalid_argument("Missing cancellation");
    auto const directory=Path(env,root),file=Path(env,input);
    auto cls=env->GetObjectClass(stop);
    if(!cls) return -1;
    auto method=env->GetMethodID(cls,"getAsBoolean","()Z");
    env->DeleteLocalRef(cls);
    if(!method) return -1;
    auto checkpoint=[&] {
      auto const cancelled=env->CallBooleanMethod(stop,method);
      if(env->ExceptionCheck()) throw std::runtime_error("DEM checkpoint exception");
      if(cancelled==JNI_TRUE)
      {
        Raise(env,"java/io/InterruptedIOException","DEM import cancelled");
        throw std::runtime_error("DEM import cancelled");
      }
    };
    auto const result=ImportTerrainTile(directory,TileKey(south,west),file,{},checkpoint);
    switch(result)
    {
    case TerrainPublication::Published: return 0;
    case TerrainPublication::AlreadyExists: return 1;
    case TerrainPublication::UnknownOutcome: return 2;
    }
    throw std::runtime_error("Unknown publication");
  }
  catch(std::bad_alloc const &) { Raise(env,"java/lang/OutOfMemoryError","Native DEM allocation"); }
  catch(std::invalid_argument const &) { Raise(env,"java/lang/IllegalArgumentException","Invalid DEM import argument"); }
  catch(...) { Raise(env,"java/io/IOException","Native DEM import failed"); }
  return -1;
}

// Rendering-only ARGB cache. Analytical callers continue using MapRaster
// with full coverage and provenance, and never trust cached colors as heights.
JNIEXPORT jintArray JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeCachedRaster(
    JNIEnv * env,jclass,jstring root,jstring fallback,jstring cacheRoot,jlong limit,
    jint zoom,jint x,jint y,jint side,jdouble azimuth,jdouble elevation,jlong utc,jint layer,jobject stop)
{
  try
  {
    std::unique_lock lock(g_rasterCacheMutex,std::try_to_lock);
    if(!lock.owns_lock()) throw std::runtime_error("Raster worker busy");
    if(!stop || limit<0 || static_cast<std::uint64_t>(limit)>FileTerrainCache::kMaxLimit)
      throw std::invalid_argument("Raster cache request");
    MapRasterRequest const req{zoom,x,y,side,azimuth,elevation,utc};
    req.Validate();
    auto const mode=static_cast<MapRasterLayer>(layer);
    if(!IsMapRasterLayer(mode)) throw std::invalid_argument("Raster layer");
    auto cls=env->GetObjectClass(stop);
    if(!cls) return nullptr;
    auto method=env->GetMethodID(cls,"getAsBoolean","()Z");
    env->DeleteLocalRef(cls);
    if(!method) return nullptr;
    auto checkpoint=[&] {
      auto const cancelled=env->CallBooleanMethod(stop,method);
      if(env->ExceptionCheck()) throw std::runtime_error("Raster checkpoint");
      if(cancelled==JNI_TRUE)
      {
        Raise(env,"java/io/InterruptedIOException","Raster cancelled");
        throw std::runtime_error("Raster cancelled");
      }
    };
    checkpoint();
    DemSession primary(Path(env,root),fallback?16*1024*1024:32*1024*1024);
    std::unique_ptr<DemSession> secondary;
    if(fallback)
    {
      secondary=std::make_unique<DemSession>(Path(env,fallback),16*1024*1024);
      if(primary.catalog->Manifest().Product()!=CopernicusProduct::Glo30 ||
         secondary->catalog->Manifest().Product()!=CopernicusProduct::Glo90)
        throw std::invalid_argument("Raster product order");
    }
    checkpoint();
    // Source leases cover both cache hit and miss, including publication.
    FileTerrainCache * cache=nullptr;
    auto const key=RasterKey(req,mode);
    if(cacheRoot)
      cache=OpenRasterCache(Path(env,cacheRoot),RasterGeneration(primary,secondary.get()),
          static_cast<std::uint64_t>(limit));
    auto const count=static_cast<std::size_t>(side*side);
    std::vector<jint> packet(1+count);
    bool hit=false;
    if(cache)
    {
      auto bytes=cache->Get(key);
      if(bytes && bytes->size()==4*count)
      {
        hit=true;
        for(std::size_t i=0;i<count;++i)
        {
          std::uint32_t color=0;
          for(std::size_t j=0;j<4;++j) color=(color<<8)|(*bytes)[4*i+j];
          packet[i+1]=std::bit_cast<jint>(color);
        }
      }
    }
    if(!hit)
    {
      std::size_t i=1;
      bool available=false;
      auto add=[&](RasterPixel const & px) {
        available=available || px.status==DerivativeStatus::Available;
        packet.at(i++)=std::bit_cast<jint>(MapRasterArgb(mode,px));
      };
      for(int row=0;row<side;row+=8)
      {
        checkpoint();
        auto const rows=std::min(8,side-row);
        if(secondary)
          for(auto const & px:CalculatePreferredMapRasterRows(primary.surface,secondary->surface,req,row,rows))
            add(px.pixel);
        else
          for(auto const & px:CalculateMapRasterRows(primary.surface,req,row,rows))
            add(px);
      }
      checkpoint();
      // Entirely missing tiles do not occupy persistent cache space.
      if(cache && limit>0 && available)
      {
        try
        {
          FileTerrainCache::Bytes bytes;
          bytes.reserve(4*count);
          for(std::size_t p=1;p<packet.size();++p)
          {
            auto const color=std::bit_cast<std::uint32_t>(packet[p]);
            for(int shift=24;shift>=0;shift-=8)
              bytes.push_back(static_cast<std::uint8_t>(color>>shift));
          }
          (void)cache->Put(key,bytes);
        }
        catch(std::exception const &) {}  // Derived storage is optional.
      }
    }
    checkpoint();
    packet[0]=hit?1:0;
    auto result=env->NewIntArray(static_cast<jsize>(packet.size()));
    if(result) env->SetIntArrayRegion(result,0,static_cast<jsize>(packet.size()),packet.data());
    return result;
  }
  catch(std::bad_alloc const &) { Raise(env,"java/lang/OutOfMemoryError","Raster allocation"); }
  catch(std::invalid_argument const &) { Raise(env,"java/lang/IllegalArgumentException","Invalid cached raster request"); }
  catch(...) { Raise(env,"java/io/IOException","Raster unavailable"); }
  return nullptr;
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeResizeRasterCache(
    JNIEnv * env,jclass,jstring root,jlong limit,jboolean reduced)
{
  try
  {
    std::unique_lock lock(g_rasterCacheMutex,std::try_to_lock);
    if(!lock.owns_lock() || limit<0 || static_cast<std::uint64_t>(limit)>FileTerrainCache::kMaxLimit)
      return JNI_FALSE;
    auto const directory=Path(env,root);
    if(g_rasterCache && g_rasterCache->root==directory && g_rasterCache->cache->Ready())
      return g_rasterCache->cache->SetLimit(static_cast<std::uint64_t>(limit))?JNI_TRUE:JNI_FALSE;
    // Without an open inventory do not guess the last DEM generation.
    // A reduced limit clears the disposable directory immediately;
    // increasing the limit does not discard existing records.
    if(limit!=0 && reduced!=JNI_TRUE) return JNI_TRUE;
    g_rasterCache.reset();
    FileTerrainCache cache(directory,{},0);
    return cache.Ready()?JNI_TRUE:JNI_FALSE;
  }
  catch(std::exception const &) { return JNI_FALSE; }
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeClearRasterCache(
    JNIEnv * env,jclass,jstring root)
{
  try
  {
    std::unique_lock lock(g_rasterCacheMutex,std::try_to_lock);
    if(!lock.owns_lock()) return JNI_FALSE;
    g_rasterCache.reset();
    FileTerrainCache cache(Path(env,root),{},0);
    return cache.Ready()?JNI_TRUE:JNI_FALSE;
  }
  catch(std::exception const &) { return JNI_FALSE; }
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativePreferredProfile(
    JNIEnv * env,jclass,jstring root,jstring fallback,jdoubleArray geometry,jdouble step,jlong cache,jobject stop)
{
  try
  {
    std::unique_lock lock(g_profileMutex,std::try_to_lock);
    if(!lock.owns_lock()) throw std::runtime_error("Profile worker busy");
    if(!geometry || !stop || cache<0 || cache>16*1024*1024)
      throw std::invalid_argument("Invalid profile request");
    auto const length=env->GetArrayLength(geometry);
    if(length<4 || length%2!=0 || static_cast<std::size_t>(length)>2*kMaxProfileSamples)
      throw std::invalid_argument("Profile geometry limit");
    std::vector<double> pairs(static_cast<std::size_t>(length));
    env->GetDoubleArrayRegion(geometry,0,length,pairs.data());
    if(env->ExceptionCheck()) return nullptr;
    std::vector<Point> points;
    points.reserve(pairs.size()/2);
    for(std::size_t i=0;i<pairs.size();i+=2)
      points.emplace_back(pairs[i],pairs[i+1]);
    auto cls=env->GetObjectClass(stop);
    if(!cls) return nullptr;
    auto method=env->GetMethodID(cls,"getAsBoolean","()Z");
    env->DeleteLocalRef(cls);
    if(!method) return nullptr;
    auto checkpoint=[&] {
      auto const cancelled=env->CallBooleanMethod(stop,method);
      if(env->ExceptionCheck()) throw std::runtime_error("Profile checkpoint");
      if(cancelled==JNI_TRUE)
      {
        Raise(env,"java/io/InterruptedIOException","Profile cancelled");
        throw std::runtime_error("Profile cancelled");
      }
    };
    checkpoint();
    DemSession fine(Path(env,root),static_cast<std::size_t>(cache));
    DemSession coarse(Path(env,fallback),static_cast<std::size_t>(cache));
    if(fine.catalog->Manifest().Product()!=CopernicusProduct::Glo30 ||
       coarse.catalog->Manifest().Product()!=CopernicusProduct::Glo90)
      throw std::invalid_argument("Preferred profile product order");
    auto const profile=CalculatePreferredProfile(fine.surface,coarse.surface,points,step,kMaxProfileSamples,{},checkpoint);
    auto const & s=profile.statistics;
    // The existing conservative sampled absence rule, over BOTH immutable
    // inventories. Hold both leases until the proof and packet finish.
    bool absent=std::all_of(profile.samples.begin(),profile.samples.end(),
        [](auto const & p){return p.reading.status==ReadingStatus::NoTile;});
    if(absent)
    {
      std::array<bool,180> bands{};
      for(auto const * catalog:{fine.catalog.get(),coarse.catalog.get()})
        for(auto key:catalog->Coverage().tiles)
          bands.at(static_cast<std::size_t>(key.South()+90))=true;
      for(auto const & sample:profile.samples)
      {
        checkpoint();
        auto const & p=sample.point;
        int const south=std::min(89,static_cast<int>(std::floor(p.latitude())));
        int const west=static_cast<int>(std::floor(p.longitude()));
        for(int lat=std::max(-90,south-1);lat<=std::min(89,south+1);++lat)
        {
          if(std::abs(p.latitude())>=89)
            absent=absent && !bands.at(static_cast<std::size_t>(lat+90));
          else
            for(int dx=-1;dx<=1;++dx)
            {
              TileKey const key(lat,(west+dx+540)%360-180);
              absent=absent && !fine.catalog->Contains(key) && !coarse.catalog->Contains(key);
            }
        }
        if(!absent) break;
      }
    }
    std::vector<double> packet{1.0,static_cast<double>(profile.samples.size()),s.distanceMeters,
        s.sampledKnownDistanceMeters,static_cast<double>(s.availableSamples),s.minimumMeters,
        s.maximumMeters,s.knownAscentMeters,s.knownDescentMeters,static_cast<double>(s.fallbackSamples),
        static_cast<double>(s.sourceTransitions),s.transitionDistanceMeters,absent?1.0:0.0};
    packet.reserve(13+6*profile.samples.size());
    for(auto const & p:profile.samples)
      packet.insert(packet.end(),{p.point.latitude(),p.point.longitude(),p.distanceMeters,
          static_cast<double>(p.reading.status),p.reading.heightMeters,static_cast<double>(p.source)});
    checkpoint();
    auto result=env->NewDoubleArray(static_cast<jsize>(packet.size()));
    if(result) env->SetDoubleArrayRegion(result,0,static_cast<jsize>(packet.size()),packet.data());
    return result;
  }
  catch(std::bad_alloc const &) { Raise(env,"java/lang/OutOfMemoryError","Profile allocation"); }
  catch(std::invalid_argument const &) { Raise(env,"java/lang/IllegalArgumentException","Invalid profile request"); }
  catch(...) { Raise(env,"java/io/IOException","Preferred profile unavailable"); }
  return nullptr;
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeContourFrame(
    JNIEnv * env,jclass,jstring root,jstring fallback,jintArray keys,jint interval,jboolean hachures,jobject stop)
{
  // Independent bounded lease. Callback never runs under registry mutex.
  try
  {
    std::unique_lock lock(g_contourMutex,std::try_to_lock);
    if(!lock.owns_lock()) throw std::runtime_error("Contour worker busy");
    if(!keys || !stop) throw std::invalid_argument("Missing contour request");
    auto const length=env->GetArrayLength(keys);
    if(length<3 || length>96 || length%3!=0) throw std::invalid_argument("Contour keys");
    std::array<jint,96> values{};
    env->GetIntArrayRegion(keys,0,length,values.data());
    if(env->ExceptionCheck()) return nullptr;
    std::vector<MapTileKey> tiles;
    for(int i=0;i<length;i+=3)
      tiles.push_back({values[i],values[i+1],values[i+2]});
    auto cls=env->GetObjectClass(stop);
    if(!cls) return nullptr;
    auto method=env->GetMethodID(cls,"getAsBoolean","()Z");
    env->DeleteLocalRef(cls);
    if(!method) return nullptr;
    auto checkpoint=[&] {
      auto const cancelled=env->CallBooleanMethod(stop,method);
      if(env->ExceptionCheck()) throw std::runtime_error("Contour checkpoint");
      if(cancelled==JNI_TRUE)
      {
        Raise(env,"java/io/InterruptedIOException","Contour cancelled");
        throw std::runtime_error("Contour cancelled");
      }
    };
    checkpoint();
    DemSession session(Path(env,root),16*1024*1024);
    auto const frame=[&] {
      if(!fallback)
        return CalculateMapContourViewport(session.surface,tiles,64,interval,hachures==JNI_TRUE,checkpoint);
      DemSession secondary(Path(env,fallback),16*1024*1024);
      if(session.catalog->Manifest().Product()!=CopernicusProduct::Glo30 ||
         secondary.catalog->Manifest().Product()!=CopernicusProduct::Glo90)
        throw std::invalid_argument("Preferred contour product order");
      return CalculatePreferredMapContourViewport(session.surface,secondary.surface,tiles,64,
          interval,hachures==JNI_TRUE,checkpoint);
    }();
    auto const packet=EncodeMapContourFrame(frame);
    checkpoint();
    auto result=env->NewDoubleArray(static_cast<jsize>(packet.size()));
    if(result) env->SetDoubleArrayRegion(result,0,static_cast<jsize>(packet.size()),packet.data());
    return result;
  }
  catch(std::bad_alloc const &) { Raise(env,"java/lang/OutOfMemoryError","Contour allocation"); }
  catch(std::invalid_argument const &) { Raise(env,"java/lang/IllegalArgumentException","Invalid contour viewport"); }
  catch(...) { Raise(env,"java/io/IOException","Contour viewport unavailable"); }
  return nullptr;
}

JNIEXPORT jlong JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeOpenSurface(
    JNIEnv * env,jclass,jstring path,jlong cache)
{
  return Guard<jlong>(env,0,[&] {
    if(cache<0 || cache>32LL*1024*1024) throw std::invalid_argument("Cache");
    CheckCapacity();
    return Add(std::make_unique<DemSession>(Path(env,path),static_cast<std::size_t>(cache)));
  });
}
JNIEXPORT jlong JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeOpenGeoid(
    JNIEnv * env,jclass,jstring path)
{
  return Guard<jlong>(env,0,[&] {
    CheckCapacity();
    return Add(std::make_shared<Egm2008Grid const>(OpenInstalledGeoid(Path(env,path))));
  });
}
JNIEXPORT jlong JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeOpenBundledGeoid(
    JNIEnv * env,jclass,jstring path,jlong offset,jlong length)
{
  return Guard<jlong>(env,0,[&] {
    CheckCapacity();
    if(offset<0 || length!=18671480)
      throw std::invalid_argument("Unexpected bundled geoid range");
    // Qualified GeographicLib egm2008-5.pgm, unchanged original bytes.
    Sha256Digest const pin{0x96,0xd5,0x5e,0x88,0xdb,0x18,0x6d,0xda,
      0xe8,0x92,0xb0,0x0c,0x5f,0x8c,0xc4,0x2a,0x37,0xcd,0xac,0x8d,
      0xdb,0x69,0xb6,0xde,0x00,0xaf,0x8c,0x75,0xdf,0xfb,0x34,0xa3};
    return Add(std::make_shared<Egm2008Grid const>(OpenGeoidRange(Path(env,path),
        static_cast<std::uint64_t>(offset),static_cast<std::uint64_t>(length),pin)));
  });
}
JNIEXPORT jlong JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeShareGeoid(
    JNIEnv * env,jclass,jlong handle)
{
  return Guard<jlong>(env,0,[&] {
    CheckCapacity();
    return Add(GetGeoid(handle));
  });
}
JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeInfo(
    JNIEnv * env,jclass,jlong handle)
{
  return Guard<jobjectArray>(env,nullptr,[&]() -> jobjectArray {
    auto const & session=Get<DemSession>(handle);
    auto const info=session.surface.GetInfo();
    auto const & manifest=session.catalog->Manifest();
    std::array<std::u16string,3> const values{
      std::u16string(info.dataset.begin(),info.dataset.end()),manifest.Release(),manifest.Attribution()};
    auto cls=env->FindClass("java/lang/String");
    if(!cls) return nullptr;
    auto result=env->NewObjectArray(3,cls,nullptr);
    env->DeleteLocalRef(cls);
    if(!result) return nullptr;
    for(jsize i=0;i<3;++i)
    {
      auto str=String(env,values[static_cast<std::size_t>(i)]);
      if(!str) return nullptr;
      env->SetObjectArrayElement(result,i,str);
      env->DeleteLocalRef(str);
      if(env->ExceptionCheck()) return nullptr;
    }
    return result;
  });
}
JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeElevation(
    JNIEnv * env,jclass,jlong handle,jdouble lat,jdouble lon)
{
  return Guard<jdoubleArray>(env,nullptr,[&] {
    auto const reading=Get<DemSession>(handle).surface.GetElevation(Point(lat,lon));
    double status=0;
    switch(reading.status)
    {
    case ReadingStatus::Available: status=0; break;
    case ReadingStatus::NoData: status=1; break;
    case ReadingStatus::NoTile: status=2; break;
    }
    return Pair(env,status,reading.heightMeters);
  });
}
// Pure arithmetic: deliberately does not acquire the terrain I/O mutex.
JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeDirectionalSlope(
    JNIEnv * env,jclass,jdouble percent,jdouble uphill,jdouble travel)
{
  try
  {
    auto const slope=CalculateDirectionalSlope(percent,uphill,travel);
    jdouble const values[]{slope.degrees,slope.percent};
    auto result=env->NewDoubleArray(2);
    if(result) env->SetDoubleArrayRegion(result,0,2,values);
    return result;
  }
  catch(std::invalid_argument const &)
  {
    Raise(env,"java/lang/IllegalArgumentException","Invalid directional slope");
  }
  catch(...)
  {
    Raise(env,"java/lang/IllegalStateException","Directional slope calculation failed");
  }
  return nullptr;
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativePreferredPointSlope(
    JNIEnv * env,jclass,jstring fineRoot,jstring coarseRoot,jdouble lat,jdouble lon)
{
  return Guard<jdoubleArray>(env,nullptr,[&] {
    // Two temporary immutable leases, 4 MiB each, under the same registry
    // serialization as single-point queries. No Java callback here.
    DemSession fine(Path(env,fineRoot),4*1024*1024);
    DemSession coarse(Path(env,coarseRoot),4*1024*1024);
    if(fine.catalog->Manifest().Product()!=CopernicusProduct::Glo30 ||
       coarse.catalog->Manifest().Product()!=CopernicusProduct::Glo90)
      throw std::invalid_argument("Preferred Copernicus product order");
    auto const chosen=CalculatePreferredDerivatives(fine.surface,coarse.surface,Point(lat,lon));
    auto const & slope=chosen.result;
    auto code=[](DerivativeStatus status)->double {
      switch(status)
      {
      case DerivativeStatus::Available: return 0;
      case DerivativeStatus::NoData: return 1;
      case DerivativeStatus::NoTile: return 2;
      case DerivativeStatus::UnsupportedGeometry: return 3;
      }
      throw std::invalid_argument("Unknown derivative status");
    };
    jdouble const values[]{code(slope.status),slope.slopeDegrees,slope.SlopePercent(),
        slope.aspectDegrees,slope.UphillAzimuthDegrees(),chosen.coarse?90.0:30.0,
        chosen.fineMissing?code(*chosen.fineMissing):0.0};
    auto result=env->NewDoubleArray(7);
    if(result) env->SetDoubleArrayRegion(result,0,7,values);
    return result;
  });
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativePointSlope(
    JNIEnv * env,jclass,jlong handle,jdouble lat,jdouble lon)
{
  return Guard<jdoubleArray>(env,nullptr,[&] {
    auto const slope=CalculateDerivatives(Get<DemSession>(handle).surface,Point(lat,lon));
    double status=0;
    switch(slope.status)
    {
    case DerivativeStatus::Available: status=0;break;
    case DerivativeStatus::NoData: status=1;break;
    case DerivativeStatus::NoTile: status=2;break;
    case DerivativeStatus::UnsupportedGeometry: status=3;break;
    }
    jdouble const values[]{status,slope.slopeDegrees,slope.SlopePercent(),
                           slope.aspectDegrees,slope.UphillAzimuthDegrees()};
    auto result=env->NewDoubleArray(5);
    if(result) env->SetDoubleArrayRegion(result,0,5,values);
    return result;
  });
}
JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeSpacing(
    JNIEnv * env,jclass,jlong handle,jdouble lat,jdouble lon)
{
  return Guard<jdoubleArray>(env,nullptr,[&] {
    auto const s=Get<DemSession>(handle).surface.GetSpacingAt(Point(lat,lon));
    return Pair(env,s.latitudeDegrees,s.longitudeDegrees);
  });
}
JNIEXPORT jdouble JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeOrthometric(
    JNIEnv * env,jclass,jlong handle,jdouble lat,jdouble lon,jdouble height)
{
  try
  {
    GeoidSnapshot grid;
    {
      std::lock_guard lock(g_mutex);
      grid=GetGeoid(handle);
    }
    // Immutable grid remains alive independently of registry operations.
    return grid->OrthometricHeight(Point(lat,lon),height);
  }
  catch(std::invalid_argument const &) { Raise(env,"java/lang/IllegalArgumentException","Invalid geoid argument"); }
  catch(std::logic_error const &) { Raise(env,"java/lang/IllegalStateException","Invalid native geoid session"); }
  catch(...) { Raise(env,"java/io/IOException","Native geoid unavailable"); }
  return std::numeric_limits<double>::quiet_NaN();
}
JNIEXPORT jintArray JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeRasterLegend(
    JNIEnv * env,jclass,jint layer)
{
  // Pure palette calculation. Deliberately do not use Guard, whose
  // registry mutex can be held by a worker performing DEM reads.
  try
  {
    auto const entries=MapRasterLegend(static_cast<MapRasterLayer>(layer));
    std::array<jint,27> values{};
    std::size_t i=0;
    for(auto const & entry:entries)
    {
      values.at(i++)=entry.value;
      values.at(i++)=std::bit_cast<jint>(entry.litArgb);
      values.at(i++)=std::bit_cast<jint>(entry.shadowArgb);
    }
    auto result=env->NewIntArray(static_cast<jsize>(i));
    if(result) env->SetIntArrayRegion(result,0,static_cast<jsize>(i),values.data());
    return result;
  }
  catch(std::bad_alloc const &) { Raise(env,"java/lang/OutOfMemoryError","Terrain legend allocation"); }
  catch(std::invalid_argument const &) { Raise(env,"java/lang/IllegalArgumentException","Invalid terrain legend"); }
  catch(...) { Raise(env,"java/lang/IllegalStateException","Terrain legend unavailable"); }
  return nullptr;
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeMapRasterRows(
    JNIEnv * env,jclass,jlong handle,jlong fallback,jint zoom,jint x,jint y,jint side,jint firstRow,
    jint rowCount,jdouble azimuth,jdouble elevation,jlong solarUtcMs,jint layer,jintArray argb,jbyteArray status,
    jbyteArray sources)
{
  (void)Guard<bool>(env,false,[&] {
    MapRasterRequest const request{zoom,x,y,side,azimuth,elevation,solarUtcMs};
    request.Validate();
    if(!argb || !status || !sources || env->GetArrayLength(argb)!=side*side ||
        env->GetArrayLength(status)!=side*side || env->GetArrayLength(sources)!=side*side ||
        rowCount<1 || rowCount>8)
      throw std::invalid_argument("Invalid map raster output");
    MapRasterLayer selected;
    switch(layer)
    {
    case 0: selected=MapRasterLayer::Slope; break;
    case 1: selected=MapRasterLayer::Aspect; break;
    case 2: selected=MapRasterLayer::Hillshade; break;
    case 3: selected=MapRasterLayer::ShadedSlope; break;
    case 4: selected=MapRasterLayer::ShadedAspect; break;
    default: throw std::invalid_argument("Invalid raster layer");
    }
    auto & primary=Get<DemSession>(handle);
    std::vector<SourcedRasterPixel> pixels;
    if(fallback!=0)
    {
      auto & secondary=Get<DemSession>(fallback);
      if(primary.catalog->Manifest().Product()!=CopernicusProduct::Glo30 ||
          secondary.catalog->Manifest().Product()!=CopernicusProduct::Glo90)
        throw std::invalid_argument("Preferred raster product order");
      pixels=CalculatePreferredMapRasterRows(primary.surface,secondary.surface,request,firstRow,rowCount);
    }
    else
    {
      auto plain=CalculateMapRasterRows(primary.surface,request,firstRow,rowCount);
      pixels.reserve(plain.size());
      for(auto const & pixel:plain)
        pixels.push_back({pixel,pixel.status==DerivativeStatus::Available?
            RasterSource::Primary:RasterSource::Unavailable});
    }
    std::vector<jint> colors;
    std::vector<jbyte> states,provenance;
    colors.reserve(pixels.size());states.reserve(pixels.size());provenance.reserve(pixels.size());
    for(auto const & sourced:pixels)
    {
      auto const & pixel=sourced.pixel;
      provenance.push_back(static_cast<jbyte>(sourced.source));
      colors.push_back(std::bit_cast<jint>(MapRasterArgb(selected,pixel)));
      switch(pixel.status)
      {
      case DerivativeStatus::Available: states.push_back(0);break;
      case DerivativeStatus::NoData: states.push_back(1);break;
      case DerivativeStatus::NoTile: states.push_back(2);break;
      case DerivativeStatus::UnsupportedGeometry: states.push_back(3);break;
      }
    }
    auto const offset=firstRow*side;
    env->SetIntArrayRegion(argb,offset,static_cast<jsize>(colors.size()),colors.data());
    if(env->ExceptionCheck()) return false;
    env->SetByteArrayRegion(status,offset,static_cast<jsize>(states.size()),states.data());
    if(env->ExceptionCheck()) return false;
    env->SetByteArrayRegion(sources,offset,static_cast<jsize>(provenance.size()),provenance.data());
    return !env->ExceptionCheck();
  });
}
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeVerify(
    JNIEnv * env,jclass,jlong handle)
{
  (void)Guard<bool>(env,false,[&] { Get<DemSession>(handle).catalog->VerifyAll();return true; });
}
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_terrain_NativeTerrain_nativeClose(
    JNIEnv * env,jclass,jlong handle)
{
  (void)Guard<bool>(env,false,[&] { g_sessions.erase(handle);return true; });
}
}
