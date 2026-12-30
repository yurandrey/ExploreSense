// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/capture_journal.hpp"
#include "portable_hash/sha256.hpp"

#include <algorithm>
#include <stdexcept>
#include <utility>

namespace exploresense::api
{
namespace
{
bool ValidId(std::string const & id)
{
  return !id.empty() && id.size() <= 64 &&
      std::all_of(id.begin(),id.end(),[](char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
               (c >= '0' && c <= '9') || c == '-';
      });
}
bool ValidSegment(CaptureLog const & log)
{
  return !log.events.empty() && log.events.size() <= kMaxSegmentEvents;
}
}
CaptureJournal::CaptureJournal(IRecordStorage & storage,std::string id)
  : m_storage(storage),m_id(std::move(id))
{
  if(!ValidId(m_id)) throw std::invalid_argument("Invalid capture journal ID");
}
std::string CaptureJournal::Key(std::size_t index) const
{
  return "capture-" + m_id + "." + std::to_string(index);
}
CaptureReadResult CaptureJournal::Read(std::size_t index) const
{
  if(index >= kMaxJournalSegments) return {RecordStatus::Invalid,{},{}};
  auto result=m_storage.ReadRecord(Key(index));
  if(result.status != RecordStatus::Ok) return {result.status,{},{}};
  if(!result.record || result.record->version == 0) return {RecordStatus::Invalid,{},{}};
  auto const version=result.record->version;
  if(result.record->bytes.size()>kMaxSegmentBytes) return {RecordStatus::Invalid,version,{}};
  try
  {
    auto log=DecodeCapture(result.record->bytes);
    if(!ValidSegment(log)) return {RecordStatus::Invalid,version,{}};
    return {RecordStatus::Ok,version,std::move(log)};
  }
  catch(std::invalid_argument const &) { return {RecordStatus::Invalid,version,{}}; }
}
RecordStatus CaptureJournal::Append(std::size_t index,CaptureLog const & segment)
{
  if(index>=kMaxJournalSegments || !ValidSegment(segment)) return RecordStatus::Invalid;
  std::vector<std::uint8_t> bytes;
  try { bytes=EncodeCapture(segment); }
  catch(std::invalid_argument const &) { return RecordStatus::Invalid; }
  if(bytes.size()>kMaxSegmentBytes) return RecordStatus::Invalid;
  if(index!=0)
  {
    auto const prior=Read(index-1);
    if(prior.status==RecordStatus::Missing) return RecordStatus::Conflict;
    if(prior.status!=RecordStatus::Ok) return prior.status;
    // Rotation uses the same local epoch. Do not silently concatenate
    // different clock domains; a new recording ID is required after reset.
    if(prior.log->epoch!=segment.epoch || prior.log->events.back().receiptNs>segment.startNs ||
       prior.log->state==CaptureState::ClockReset)
      return RecordStatus::Invalid;
  }
  auto const key=Key(index);
  auto const existing=m_storage.ReadRecord(key);
  if(existing.status==RecordStatus::Ok)
  {
    if(!existing.record || existing.record->version==0) return RecordStatus::Invalid;
    return existing.record->bytes==bytes ? RecordStatus::Ok : RecordStatus::Conflict;
  }
  if(existing.status!=RecordStatus::Missing) return existing.status;
  auto const seal=m_storage.ReadRecord(SealKey());
  if(seal.status==RecordStatus::Ok) return RecordStatus::Conflict;
  if(seal.status!=RecordStatus::Missing) return seal.status;
  // A conflict or unknown outcome never triggers replacement with a new
  // version. The owner retries this exact segment after reconciliation.
  return m_storage.ReplaceRecord(key,0,bytes).status;
}
JournalRecovery CaptureJournal::Recover() const
{
  std::optional<std::uint64_t> epoch;
  std::int64_t last=0;
  bool reset=false;
  for(std::size_t i=0;i<kMaxJournalSegments;++i)
  {
    auto const result=Read(i);
    if(result.status==RecordStatus::Missing) return {RecordStatus::Ok,i};
    if(result.status!=RecordStatus::Ok) return {result.status,i};
    auto const & log=*result.log;
    if(reset || (epoch && (*epoch!=log.epoch || last>log.startNs)))
      return {RecordStatus::Invalid,i};
    epoch=log.epoch;
    last=log.events.back().receiptNs;
    reset=log.state==CaptureState::ClockReset;
  }
  return {RecordStatus::Ok,kMaxJournalSegments};
}
std::string CaptureJournal::SealKey() const
{
  return "capture-" + m_id + ".seal";
}
RecordStatus CaptureJournal::BuildSeal(std::size_t count, bool incomplete,
                                       std::vector<std::uint8_t> & bytes,
                                       std::vector<RecordVersion> * versions) const
{
  if(count>kMaxJournalSegments) return RecordStatus::Invalid;
  std::vector<std::uint8_t> digests;
  digests.reserve(count*32);
  std::optional<std::uint64_t> epoch;
  std::int64_t last=0;
  bool reset=false;
  for(std::size_t i=0;i<count;++i)
  {
    auto result=Read(i);
    if(result.status==RecordStatus::Missing) return RecordStatus::Invalid;
    if(result.status!=RecordStatus::Ok) return result.status;
    auto const & log=*result.log;
    if(reset || (epoch && (*epoch!=log.epoch || last>log.startNs))) return RecordStatus::Invalid;
    epoch=log.epoch;
    last=log.events.back().receiptNs;
    reset=log.state==CaptureState::ClockReset;
    incomplete=incomplete || reset || log.state==CaptureState::Limit;
    if(versions) versions->push_back(*result.version);
    auto const encoded=EncodeCapture(log);
    auto const digest=portable_hash::Sha256(encoded);
    digests.insert(digests.end(),digest.begin(),digest.end());
  }
  if(count<kMaxJournalSegments)
  {
    auto const tail=m_storage.ReadRecord(Key(count));
    if(tail.status==RecordStatus::Ok) return RecordStatus::Conflict;
    if(tail.status!=RecordStatus::Missing) return tail.status;
  }
  bytes={'E','S','J','1'};
  for(int shift=24;shift>=0;shift-=8)
    bytes.push_back(static_cast<std::uint8_t>(count>>shift));
  bytes.push_back(incomplete ? std::uint8_t{1} : std::uint8_t{0});
  auto const digest=portable_hash::Sha256(digests);
  bytes.insert(bytes.end(),digest.begin(),digest.end());
  auto const checksum=portable_hash::Sha256(bytes);
  bytes.insert(bytes.end(),checksum.begin(),checksum.end());
  return RecordStatus::Ok;
}
RecordStatus CaptureJournal::Seal(std::size_t expectedSegments,bool incomplete)
{
  std::vector<std::uint8_t> bytes;
  auto const status=BuildSeal(expectedSegments,incomplete,bytes);
  if(status!=RecordStatus::Ok) return status;
  auto const existing=m_storage.ReadRecord(SealKey());
  if(existing.status==RecordStatus::Ok)
  {
    if(!existing.record || existing.record->version==0) return RecordStatus::Invalid;
    return existing.record->bytes==bytes ? RecordStatus::Ok : RecordStatus::Conflict;
  }
  if(existing.status!=RecordStatus::Missing) return existing.status;
  return m_storage.ReplaceRecord(SealKey(),0,bytes).status;
}
JournalInspection CaptureJournal::Inspect(std::vector<RecordVersion> * versions) const
{
  if(versions) versions->clear();
  auto const seal=m_storage.ReadRecord(SealKey());
  if(seal.status==RecordStatus::Missing)
  {
    auto const prefix=Recover();
    return {prefix.status,prefix.nextIndex,false,false};
  }
  if(seal.status!=RecordStatus::Ok) return {seal.status,0,false,false};
  if(!seal.record || seal.record->version==0) return {RecordStatus::Invalid,0,true,false};
  auto const & bytes=seal.record->bytes;
  if(bytes.size()!=73 || bytes[0]!='E' || bytes[1]!='S' || bytes[2]!='J' ||
     bytes[3]!='1' || bytes[8]>1)
    return {RecordStatus::Invalid,0,true,false};
  auto const hash=portable_hash::Sha256(std::span<std::uint8_t const>(bytes).first(41));
  if(!std::equal(hash.begin(),hash.end(),bytes.begin()+41))
    return {RecordStatus::Invalid,0,true,false};
  std::size_t count=0;
  for(std::size_t i=4;i<8;++i) count=(count<<8)|bytes[i];
  std::vector<std::uint8_t> expected;
  std::vector<RecordVersion> snapshot;
  auto const status=BuildSeal(count,bytes[8]!=0,expected,versions ? &snapshot : nullptr);
  if(status!=RecordStatus::Ok) return {status,0,true,false};
  if(bytes!=expected) return {RecordStatus::Invalid,0,true,false};
  if(versions) *versions=std::move(snapshot);
  return {RecordStatus::Ok,count,true,bytes[8]==0};
}
}  // namespace exploresense::api
