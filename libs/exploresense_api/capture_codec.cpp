// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/capture_codec.hpp"
#include "portable_hash/sha256.hpp"

#include <algorithm>
#include <bit>
#include <limits>
#include <map>
#include <stdexcept>
#include <type_traits>

namespace exploresense::api
{
namespace
{
static_assert(sizeof(double)==8 && std::numeric_limits<double>::is_iec559);
[[noreturn]] void Invalid() { throw std::invalid_argument("Invalid ESC1 capture"); }
using Bytes=std::vector<std::uint8_t>;
struct Writer
{
  Bytes data;
  void U8(std::uint8_t v) { data.push_back(v); }
  void U64(std::uint64_t v)
  {
    for (int i=56;i>=0;i-=8) U8(static_cast<std::uint8_t>(v>>i));
  }
  void U32(std::uint32_t v)
  {
    for (int i=24;i>=0;i-=8) U8(static_cast<std::uint8_t>(v>>i));
  }
  void I64(std::int64_t v) { U64(std::bit_cast<std::uint64_t>(v)); }
  void F64(double v) { U64(std::bit_cast<std::uint64_t>(v)); }
  void Bool(bool v) { U8(v ? std::uint8_t{1} : std::uint8_t{0}); }
  template<class E> void Enum(E v) { U8(static_cast<std::uint8_t>(v)); }
  void Optional(std::optional<double> v) { Bool(v.has_value()); if(v) F64(*v); }
  void String(std::string const & s)
  {
    U8(static_cast<std::uint8_t>(s.size()));
    for(char c:s) U8(static_cast<std::uint8_t>(c));
  }
};
struct Reader
{
  std::span<std::uint8_t const> data;
  std::size_t pos=0;
  std::uint8_t U8() { if(pos>=data.size()) Invalid(); return data[pos++]; }
  std::uint64_t U64()
  {
    std::uint64_t v=0;
    for(int i=0;i<8;++i) v=(v<<8)|U8();
    return v;
  }
  std::uint32_t U32()
  {
    std::uint32_t v=0;
    for(int i=0;i<4;++i) v=(v<<8)|U8();
    return v;
  }
  std::int64_t I64() { return std::bit_cast<std::int64_t>(U64()); }
  double F64() { return std::bit_cast<double>(U64()); }
  bool Bool() { auto v=U8(); if(v>1) Invalid(); return v!=0; }
  template<class E> E Enum() { return static_cast<E>(U8()); }
  std::optional<double> Optional() { if(!Bool()) return {}; return F64(); }
  std::string String()
  {
    auto n=U8();
    if(n>128 || n>data.size()-pos) Invalid();
    std::string s;
    s.reserve(n);
    for(unsigned i=0;i<n;++i) s.push_back(static_cast<char>(U8()));
    return s;
  }
};
bool SameSource(SourceInfo const & a,SourceInfo const & b)
{
  return a.id==b.id && a.kind==b.kind && a.streams==b.streams;
}
void Validate(CaptureLog const & log)
{
  if(log.epoch==0 || log.startNs<=0 || log.events.size()>kMaxCaptureEvents ||
     (log.state!=CaptureState::Stopped && log.state!=CaptureState::Limit &&
      log.state!=CaptureState::ClockReset)) Invalid();
  struct Session
  {
    SourceInfo source;
    bool closed=false;
    std::map<MeasurementKind,std::int64_t> last;
  };
  std::map<std::uint64_t,Session> sessions;
  std::map<std::string,std::uint64_t> active;
  auto previous=log.startNs;
  for(auto const & e:log.events)
  {
    if(e.session.value==0 || !ValidSourceInfo(e.source) || e.receiptNs<previous) Invalid();
    previous=e.receiptNs;
    auto [it,inserted]=sessions.try_emplace(e.session.value,Session{e.source,false,{}});
    auto & session=it->second;
    if(session.closed || !SameSource(session.source,e.source)) Invalid();
    if(inserted)
    {
      if(active.size()>=64 || !active.emplace(e.source.id,e.session.value).second) Invalid();
    }
    if(!e.sample)
    {
      session.closed=true;
      active.erase(e.source.id);
      continue;
    }
    auto const & s=*e.sample;
    auto const kind=KindOf(s.value);
    if(!ValidMeasurement(s) || s.epoch!=log.epoch || s.monotonicNs>e.receiptNs ||
       e.receiptNs-s.monotonicNs>MeasurementFreshnessNs(kind) ||
       std::find(e.source.streams.begin(),e.source.streams.end(),kind)==e.source.streams.end()) Invalid();
    auto old=session.last.find(kind);
    if(old!=session.last.end() && s.monotonicNs<=old->second) Invalid();
    session.last.insert_or_assign(kind,s.monotonicNs);
  }
}
void WriteAltitude(Writer & w,Altitude const & a)
{
  w.F64(a.meters); w.Enum(a.datum); w.Optional(a.uncertaintyM); w.U64(a.relativeReference);
}
Altitude ReadAltitude(Reader & r)
{
  return {r.F64(),r.Enum<HeightDatum>(),r.Optional(),r.U64()};
}
void WriteValue(Writer & w,MeasurementValue const & value)
{
  w.Enum(KindOf(value));
  w.Bool(!std::holds_alternative<Unavailable>(value));
  std::visit([&](auto const & v) {
    using T=std::decay_t<decltype(v)>;
    if constexpr(std::is_same_v<T,Unavailable>) {}
    else if constexpr(std::is_same_v<T,Altitude>) WriteAltitude(w,v);
    else if constexpr(std::is_same_v<T,Position>)
    {
      w.F64(v.latitudeRad); w.F64(v.longitudeRad); w.Optional(v.horizontalAccuracyM);
      w.Bool(v.altitude.has_value()); if(v.altitude) WriteAltitude(w,*v.altitude);
    }
    else if constexpr(std::is_same_v<T,Orientation>)
    {
      w.F64(v.w); w.F64(v.x); w.F64(v.y); w.F64(v.z);
      w.Enum(v.frame); w.Optional(v.angularUncertaintyRad);
    }
    else if constexpr(std::is_same_v<T,StepCount>) { w.U64(v.count); w.U64(v.counterEpoch); }
    else if constexpr(requires { v.frame; })
    {
      w.F64(v.x); w.F64(v.y); w.F64(v.z); w.Enum(v.frame); w.Optional(v.uncertainty);
    }
    else { w.F64(v.value); w.Optional(v.uncertainty); }
  },value);
}
template<class T> T Scalar(Reader & r) { return {r.F64(),r.Optional()}; }
template<class T> T Vector(Reader & r)
{ return {r.F64(),r.F64(),r.F64(),r.Enum<VectorFrame>(),r.Optional()}; }
MeasurementValue ReadValue(Reader & r)
{
  auto const kind=r.Enum<MeasurementKind>();
  if(!ValidMeasurementKind(kind)) Invalid();
  if(!r.Bool()) return Unavailable{kind};
  switch(kind)
  {
  case MeasurementKind::Pressure: return Scalar<Pressure>(r);
  case MeasurementKind::Temperature: return Scalar<Temperature>(r);
  case MeasurementKind::Humidity: return Scalar<Humidity>(r);
  case MeasurementKind::Illuminance: return Scalar<Illuminance>(r);
  case MeasurementKind::MagneticHeading: return Scalar<MagneticHeading>(r);
  case MeasurementKind::TrueHeading: return Scalar<TrueHeading>(r);
  case MeasurementKind::Speed: return Scalar<Speed>(r);
  case MeasurementKind::VerticalSpeed: return Scalar<VerticalSpeed>(r);
  case MeasurementKind::Altitude: return ReadAltitude(r);
  case MeasurementKind::Position:
  {
    Position p{r.F64(),r.F64(),r.Optional(),{}};
    if(r.Bool()) p.altitude=ReadAltitude(r);
    return p;
  }
  case MeasurementKind::Gravity: return Vector<Gravity>(r);
  case MeasurementKind::Acceleration: return Vector<Acceleration>(r);
  case MeasurementKind::AngularVelocity: return Vector<AngularVelocity>(r);
  case MeasurementKind::MagneticField: return Vector<MagneticField>(r);
  case MeasurementKind::Orientation:
    return Orientation{r.F64(),r.F64(),r.F64(),r.F64(),r.Enum<OrientationFrame>(),r.Optional()};
  case MeasurementKind::StepCount: return StepCount{r.U64(),r.U64()};
  case MeasurementKind::Count: break;
  }
  Invalid();
}
}
std::vector<std::uint8_t> EncodeCapture(CaptureLog const & log)
{
  Validate(log);
  Writer w;
  w.data={'E','S','C','1'};
  w.U64(log.epoch); w.I64(log.startNs); w.I64(log.startUtcMs);
  w.Enum(log.state); w.U32(static_cast<std::uint32_t>(log.events.size()));
  for(auto const & e:log.events)
  {
    w.U64(e.session.value); w.String(e.source.id); w.Enum(e.source.kind);
    w.U8(static_cast<std::uint8_t>(e.source.streams.size()));
    for(auto kind:e.source.streams) w.Enum(kind);
    w.I64(e.receiptNs); w.I64(e.receiptUtcMs); w.Bool(e.sample.has_value());
    if(e.sample)
    {
      auto const & s=*e.sample;
      // Epoch is common to the entire log and validated above.
      w.I64(s.monotonicNs); w.Enum(s.quality); w.Enum(s.calibration); w.Bool(s.derived);
      WriteValue(w,s.value);
    }
  }
  if(w.data.size()>kMaxCaptureBytes-32) Invalid();
  auto const digest=portable_hash::Sha256(w.data);
  w.data.insert(w.data.end(),digest.begin(),digest.end());
  return std::move(w.data);
}
CaptureLog DecodeCapture(std::span<std::uint8_t const> bytes)
{
  if(bytes.size()<65 || bytes.size()>kMaxCaptureBytes) Invalid();
  auto const body=bytes.first(bytes.size()-32);
  auto const digest=portable_hash::Sha256(body);
  if(!std::equal(digest.begin(),digest.end(),bytes.last(32).begin())) Invalid();
  Reader r{body};
  if(r.U8()!='E' || r.U8()!='S' || r.U8()!='C' || r.U8()!='1') Invalid();
  CaptureLog log{r.U64(),r.I64(),r.I64(),r.Enum<CaptureState>(),{}};
  auto const count=r.U32();
  if(count>kMaxCaptureEvents) Invalid();
  log.events.reserve(count);
  for(std::uint32_t i=0;i<count;++i)
  {
    SourceToken token{r.U64()};
    SourceInfo info{r.String(),r.Enum<SourceKind>(),{}};
    auto const streams=r.U8();
    if(streams>static_cast<unsigned>(MeasurementKind::Count)) Invalid();
    for(unsigned j=0;j<streams;++j) info.streams.push_back(r.Enum<MeasurementKind>());
    CapturedEvent e{token,std::move(info),r.I64(),r.I64(),{}};
    if(r.Bool())
    {
      auto const stamp=r.I64();
      auto const quality=r.Enum<SampleQuality>();
      auto const calibration=r.Enum<CalibrationState>();
      auto const derived=r.Bool();
      e.sample=MeasurementSample{log.epoch,stamp,ReadValue(r),quality,calibration,derived};
    }
    log.events.push_back(std::move(e));
  }
  if(r.pos!=body.size()) Invalid();
  Validate(log);
  return log;
}
WriteRecordResult SaveCapture(IRecordStorage & storage,std::string_view key,
                              RecordVersion expected,CaptureLog const & log)
{
  Bytes bytes;
  try { bytes=EncodeCapture(log); }
  catch(std::invalid_argument const &) { return {RecordStatus::Invalid,{}}; }
  return storage.ReplaceRecord(key,expected,bytes);
}
CaptureReadResult LoadCapture(IRecordStorage const & storage,std::string_view key)
{
  auto result=storage.ReadRecord(key);
  if(result.status!=RecordStatus::Ok) return {result.status,{},{}};
  if(!result.record || result.record->version==0) return {RecordStatus::Invalid,{},{}};
  try { return {RecordStatus::Ok,result.record->version,DecodeCapture(result.record->bytes)}; }
  catch(std::invalid_argument const &) { return {RecordStatus::Invalid,result.record->version,{}}; }
}
}  // namespace exploresense::api
